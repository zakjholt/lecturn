package com.zakjholt.lecturn.opds

import android.util.Xml
import com.zakjholt.lecturn.data.BookFormat
import com.zakjholt.lecturn.data.Server
import com.zakjholt.lecturn.net.Http
import com.zakjholt.lecturn.net.authFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URLEncoder

data class OpdsLink(val href: String, val type: String?, val rel: String?, val title: String?)

data class OpdsAcquisition(val url: String, val type: String?, val format: BookFormat?) {
    val label: String
        get() = format?.name ?: type?.substringAfterLast('/')?.uppercase() ?: "File"
}

data class OpdsEntry(
    val id: String,
    val title: String,
    val authors: List<String> = emptyList(),
    val summary: String? = null,
    val coverUrl: String? = null,
    val thumbnailUrl: String? = null,
    val navigationUrl: String? = null,
    val acquisitions: List<OpdsAcquisition> = emptyList(),
) {
    val isPublication: Boolean get() = acquisitions.isNotEmpty()
}

data class OpdsFeed(
    val url: String,
    val title: String,
    val navigation: List<OpdsEntry>,
    val publications: List<OpdsEntry>,
    val nextUrl: String?,
    val searchLink: OpdsLink?,
)

object OpdsParser {
    private const val ACQ = "http://opds-spec.org/acquisition"

    fun parse(body: String, url: String, contentType: String?): OpdsFeed {
        val trimmed = body.trimStart()
        return if (contentType?.contains("json") == true || trimmed.startsWith("{")) {
            parseJson(JSONObject(trimmed), url)
        } else {
            parseAtom(trimmed, url)
        }
    }

    fun formatFor(type: String?, href: String): BookFormat? {
        val t = type?.lowercase().orEmpty()
        return when {
            t.contains("epub") -> BookFormat.EPUB
            t.contains("pdf") -> BookFormat.PDF
            t.contains("cbz") || t.contains("comicbook+zip") -> BookFormat.CBZ
            else -> BookFormat.fromName(href.substringBefore('?'))
        }
    }

    private fun acquisition(link: OpdsLink): OpdsAcquisition =
        OpdsAcquisition(link.href, link.type, formatFor(link.type, link.href))

    // ---- OPDS 1.x (Atom) ----

    private class EntryBuilder {
        var id: String? = null
        var title: String = ""
        val authors = mutableListOf<String>()
        var summary: String? = null
        var content: String? = null
        val links = mutableListOf<OpdsLink>()
    }

    private fun readAllText(p: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(p.text)
                XmlPullParser.END_DOCUMENT -> return sb.toString().trim()
            }
        }
        return sb.toString().trim()
    }

    fun parseAtom(xml: String, url: String): OpdsFeed {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(StringReader(xml))

        var feedTitle: String? = null
        val feedLinks = mutableListOf<OpdsLink>()
        val entries = mutableListOf<EntryBuilder>()
        var current: EntryBuilder? = null
        var inAuthor = false

        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (p.name) {
                    "entry" -> current = EntryBuilder()
                    "author" -> inAuthor = true
                    "link" -> {
                        val href = p.getAttributeValue(null, "href")
                        if (!href.isNullOrBlank()) {
                            val link = OpdsLink(
                                href = Http.resolve(url, href),
                                type = p.getAttributeValue(null, "type"),
                                rel = p.getAttributeValue(null, "rel"),
                                title = p.getAttributeValue(null, "title"),
                            )
                            (current?.links ?: feedLinks).add(link)
                        }
                    }
                    "title" -> {
                        val text = readAllText(p)
                        if (current != null) current.title = text
                        else if (feedTitle == null) feedTitle = text
                        event = p.next(); continue
                    }
                    "name" -> if (inAuthor && current != null) {
                        current.authors += readAllText(p)
                        event = p.next(); continue
                    }
                    "id" -> if (current != null) {
                        current.id = readAllText(p)
                        event = p.next(); continue
                    }
                    "summary" -> if (current != null) {
                        current.summary = readAllText(p)
                        event = p.next(); continue
                    }
                    "content" -> if (current != null) {
                        current.content = readAllText(p)
                        event = p.next(); continue
                    }
                }
            } else if (event == XmlPullParser.END_TAG) {
                when (p.name) {
                    "entry" -> {
                        current?.let { entries += it }
                        current = null
                    }
                    "author" -> inAuthor = false
                }
            }
            event = p.next()
        }

        val navigation = mutableListOf<OpdsEntry>()
        val publications = mutableListOf<OpdsEntry>()
        for (e in entries) {
            val acquisitions = e.links.filter { it.rel?.startsWith(ACQ) == true }
                .filterNot { it.rel?.contains("/buy") == true || it.rel?.contains("/subscribe") == true }
                .map(::acquisition)
            val cover = e.links.firstOrNull {
                it.rel == "http://opds-spec.org/image" || it.rel == "http://opds-spec.org/cover" ||
                    it.rel == "x-stanza-cover-image"
            }?.href
            val thumb = e.links.firstOrNull {
                it.rel == "http://opds-spec.org/image/thumbnail" || it.rel == "http://opds-spec.org/thumbnail" ||
                    it.rel == "x-stanza-cover-image-thumbnail"
            }?.href
            val summary = (e.summary ?: e.content)?.takeIf { it.isNotBlank() }
            if (acquisitions.isNotEmpty()) {
                publications += OpdsEntry(
                    id = e.id ?: acquisitions.first().url,
                    title = e.title.ifBlank { "Untitled" },
                    authors = e.authors,
                    summary = summary,
                    coverUrl = cover ?: thumb,
                    thumbnailUrl = thumb ?: cover,
                    acquisitions = acquisitions,
                )
            } else {
                val nav = e.links.firstOrNull {
                    it.type?.contains("atom+xml") == true || it.type?.contains("opds") == true
                } ?: e.links.firstOrNull { it.rel == null || it.rel == "subsection" || it.rel == "alternate" }
                if (nav != null) {
                    navigation += OpdsEntry(
                        id = e.id ?: nav.href,
                        title = e.title.ifBlank { nav.title ?: "Untitled" },
                        summary = summary,
                        thumbnailUrl = thumb,
                        navigationUrl = nav.href,
                    )
                }
            }
        }

        return OpdsFeed(
            url = url,
            title = feedTitle ?: "Catalog",
            navigation = navigation,
            publications = publications,
            nextUrl = feedLinks.firstOrNull { it.rel == "next" }?.href,
            searchLink = feedLinks.firstOrNull { it.rel == "search" },
        )
    }

    // ---- OPDS 2.0 (JSON) ----

    private fun JSONObject.links(key: String, base: String): List<OpdsLink> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val href = o.optString("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val rel = when (val r = o.opt("rel")) {
                is JSONArray -> (0 until r.length()).joinToString(" ") { r.optString(it) }
                is String -> r
                else -> null
            }
            OpdsLink(
                href = Http.resolve(base, href),
                type = o.optString("type").takeIf { it.isNotBlank() },
                rel = rel,
                title = o.optString("title").takeIf { it.isNotBlank() },
            )
        }
    }

    private fun contributors(value: Any?): List<String> = when (value) {
        is String -> listOf(value)
        is JSONObject -> listOfNotNull(value.optString("name").takeIf { it.isNotBlank() })
        is JSONArray -> (0 until value.length()).flatMap { contributors(value.opt(it)) }
        else -> emptyList()
    }

    private fun publicationJson(o: JSONObject, base: String): OpdsEntry? {
        val meta = o.optJSONObject("metadata") ?: return null
        val links = o.links("links", base)
        val images = o.links("images", base)
        val acquisitions = links.filter { it.rel?.contains(ACQ) == true }.map(::acquisition)
        if (acquisitions.isEmpty()) return null
        val title = when (val t = meta.opt("title")) {
            is JSONObject -> t.keys().asSequence().firstOrNull()?.let { t.optString(it) }
            else -> t?.toString()
        } ?: "Untitled"
        return OpdsEntry(
            id = meta.optString("identifier").ifBlank { acquisitions.first().url },
            title = title,
            authors = contributors(meta.opt("author")),
            summary = meta.optString("description").takeIf { it.isNotBlank() },
            coverUrl = images.firstOrNull()?.href,
            thumbnailUrl = images.lastOrNull()?.href,
            acquisitions = acquisitions,
        )
    }

    fun parseJson(root: JSONObject, url: String): OpdsFeed {
        val navigation = mutableListOf<OpdsEntry>()
        val publications = mutableListOf<OpdsEntry>()

        fun collect(container: JSONObject) {
            container.links("navigation", url).forEach {
                navigation += OpdsEntry(id = it.href, title = it.title ?: "Untitled", navigationUrl = it.href)
            }
            container.optJSONArray("publications")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { publicationJson(it, url) }?.let { publications += it }
            }
        }
        collect(root)
        root.optJSONArray("groups")?.let { groups ->
            for (i in 0 until groups.length()) {
                val group = groups.optJSONObject(i) ?: continue
                collect(group)
            }
        }
        val links = root.links("links", url)
        return OpdsFeed(
            url = url,
            title = root.optJSONObject("metadata")?.optString("title")?.takeIf { it.isNotBlank() } ?: "Catalog",
            navigation = navigation,
            publications = publications,
            nextUrl = links.firstOrNull { it.rel?.split(' ')?.contains("next") == true }?.href,
            searchLink = links.firstOrNull { it.rel?.split(' ')?.contains("search") == true },
        )
    }
}

object OpdsClient {
    private const val ACCEPT =
        "application/atom+xml;profile=opds-catalog, application/opds+json, application/atom+xml, application/json;q=0.9, */*;q=0.8"

    suspend fun fetch(server: Server, url: String): OpdsFeed {
        val request = Request.Builder().url(url).header("Accept", ACCEPT).authFor(server).build()
        return withContext(Dispatchers.IO) {
            Http.client.newCall(request).execute().use { response ->
                if (response.code == 401) throw com.zakjholt.lecturn.net.HttpException(401, "Wrong username or password")
                if (!response.isSuccessful) {
                    throw com.zakjholt.lecturn.net.HttpException(response.code, "Server returned HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                OpdsParser.parse(body, response.request.url.toString(), response.header("Content-Type"))
            }
        }
    }

    /** Turns a feed's search link into a URL template containing `{searchTerms}`. */
    suspend fun searchTemplate(server: Server, link: OpdsLink): String? {
        if (link.href.contains("{searchTerms}") || link.href.contains("%7BsearchTerms%7D")) {
            return link.href.replace("%7BsearchTerms%7D", "{searchTerms}")
        }
        if (link.type?.contains("opensearchdescription") != true) return null
        val request = Request.Builder().url(link.href).authFor(server).build()
        val xml = runCatching { Http.getString(request) }.getOrNull() ?: return null
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(StringReader(xml))
        var fallback: String? = null
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name == "Url") {
                val template = p.getAttributeValue(null, "template")
                val type = p.getAttributeValue(null, "type").orEmpty()
                if (template != null) {
                    val resolved = Http.resolve(link.href, template)
                    if (type.contains("atom") || type.contains("opds")) return resolved
                    if (fallback == null) fallback = resolved
                }
            }
            event = p.next()
        }
        return fallback
    }

    fun searchUrl(template: String, query: String): String {
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        return template
            .replace("{searchTerms}", encoded)
            .replace(Regex("\\{[^}]+\\?\\}"), "")
            .replace(Regex("\\{[^}]+\\}"), "")
    }
}
