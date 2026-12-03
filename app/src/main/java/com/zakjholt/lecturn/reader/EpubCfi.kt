package com.zakjholt.lecturn.reader

import android.net.Uri
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.File
import java.util.zip.ZipFile

/**
 * Converts between Readium positions and EPUB CFIs (`epubcfi(/6/N!/4/2/…)`), the position format Grimmory's
 * web reader uses and translates to and from KOReader's sync format.
 *
 * Spine indexes come from the OPF itself (all itemrefs, like Grimmory counts them, not Readium's linear-only
 * reading order), and chapter documents are parsed with jsoup's HTML parser, as Grimmory does, so element
 * steps line up with the server's.
 */
class EpubCfi(private val file: File) {

    /** A position resolved from a CFI. */
    data class Target(
        val path: String,
        val cssSelector: String,
        val highlight: String?,
        val chapterProgression: Double,
    )

    private val spine: List<String> by lazy { readSpine() }
    private val docs = object : LinkedHashMap<String, Document>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Document>?) = size > 3
    }

    private fun readSpine(): List<String> = runCatching { readSpineOrThrow() }.getOrDefault(emptyList())

    private fun readSpineOrThrow(): List<String> {
        ZipFile(file).use { zip ->
        val container = zip.getEntry("META-INF/container.xml") ?: return emptyList()
        val containerDoc = zip.getInputStream(container).use { Jsoup.parse(it, "UTF-8", "", Parser.xmlParser()) }
        val opfPath = containerDoc.selectFirst("rootfile")?.attr("full-path")?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        val opfEntry = zip.getEntry(opfPath) ?: return emptyList()
        val opf = zip.getInputStream(opfEntry).use { Jsoup.parse(it, "UTF-8", "", Parser.xmlParser()) }
        val baseDir = opfPath.substringBeforeLast('/', "")
        val manifest = opf.select("manifest > item").associate { it.attr("id") to it.attr("href") }
        return opf.select("spine > itemref").mapNotNull { ref ->
            manifest[ref.attr("idref")]?.let { href -> normalize(resolve(baseDir, Uri.decode(href.substringBefore('#')))) }
        }
        }
    }

    private fun resolve(baseDir: String, href: String): String =
        if (baseDir.isEmpty()) href else "$baseDir/$href"

    /** Collapses `./` and `../` segments and strips a leading slash. */
    private fun normalize(path: String): String {
        val out = ArrayDeque<String>()
        path.trimStart('/').split('/').forEach { seg ->
            when (seg) {
                "", "." -> Unit
                ".." -> out.removeLastOrNull()
                else -> out.addLast(seg)
            }
        }
        return out.joinToString("/")
    }

    private fun document(path: String): Document? {
        synchronized(docs) {
            docs[path]?.let { return it }
            val doc = ZipFile(file).use { zip ->
                val entry = zip.getEntry(path) ?: return null
                zip.getInputStream(entry).use { Jsoup.parse(it, null, "", Parser.htmlParser()) }
            }
            docs[path] = doc
            return doc
        }
    }

    /** Builds an element-level CFI for the element matching [cssSelector] in the chapter at [href]. */
    fun cfiFor(href: String, cssSelector: String): String? = try {
        cfiForOrNull(href, cssSelector)
    } catch (e: Exception) {
        null
    }

    private fun cfiForOrNull(href: String, cssSelector: String): String? {
        val path = normalize(Uri.decode(href.substringBefore('#')))
        val index = spine.indexOf(path).takeIf { it >= 0 } ?: return null
        val doc = document(path) ?: return null
        var element: Element? = doc.selectFirst(cssSelector) ?: return null
        val steps = ArrayDeque<String>()
        while (element != null && element.parent() != null && element.parent() !is Document) {
            val id = element.id().takeIf { SAFE_ID.matches(it) }
            steps.addFirst("/" + (element.elementSiblingIndex() + 1) * 2 + (id?.let { "[$it]" } ?: ""))
            element = element.parent()
        }
        if (steps.isEmpty()) return null
        return "epubcfi(/6/${(index + 1) * 2}!${steps.joinToString("")})"
    }

    /** Resolves [cfi] to a chapter, an element selector and a text snippet Readium can scroll to. */
    fun resolve(cfi: String): Target? = try {
        resolveOrNull(cfi)
    } catch (e: Exception) {
        null
    }

    private fun resolveOrNull(cfi: String): Target? {
        val inner = cfi.trim().removePrefix("epubcfi(").removeSuffix(")")
        val bang = inner.indexOf('!').takeIf { it > 0 } ?: return null
        val spinePos = inner.substring(0, bang).split('/').getOrNull(2)?.substringBefore('[')?.toIntOrNull()
            ?: return null
        val path = spine.getOrNull(spinePos / 2 - 1) ?: return null
        val doc = document(path) ?: return null

        // For a range, use its start: "shared,start,end" -> "shared" + "start".
        val content = inner.substring(bang + 1).split(',').let { parts ->
            if (parts.size >= 3) parts[0] + parts[1] else parts[0]
        }
        var offset: Int? = null
        val steps = content.split('/').filter { it.isNotEmpty() }.mapNotNull { token ->
            val clean = token.replace(Regex("\\[[^]]*]"), "")
            val colon = clean.indexOf(':')
            if (colon >= 0) offset = clean.substring(colon + 1).takeWhile { it.isDigit() }.toIntOrNull()
            clean.substringBefore(':').substringBefore('~').substringBefore('@').toIntOrNull()
        }

        var element: Element = doc.selectFirst("html") ?: return null
        var textStep: Int? = null
        for (step in steps) {
            if (step % 2 == 0) {
                element = element.children().getOrNull(step / 2 - 1) ?: break
            } else {
                textStep = step
                break
            }
        }
        if (element.tagName() == "html") element = doc.body()

        val raw = if (textStep != null) textAt(element, textStep)?.drop(offset ?: 0) else null
        val highlight = (raw?.takeIf { it.isNotBlank() } ?: element.wholeText())
            .trimStart()
            .take(64)
            .trimEnd()
            .takeIf { it.length >= 3 }

        return Target(path, element.cssSelector(), highlight, progressionOf(doc, element))
    }

    /** Text of the CFI text step [step] (odd) among [element]'s children. */
    private fun textAt(element: Element, step: Int): String? {
        var index = 0
        val sb = StringBuilder()
        for (node in element.childNodes()) {
            if (node is Element) {
                if (index == step) return sb.toString()
                index = if (index % 2 == 0) index + 2 else index + 1
            } else if (node is TextNode) {
                if (index % 2 == 0) index += 1
                if (index == step) sb.append(node.wholeText)
            }
        }
        return sb.toString().takeIf { index == step }
    }

    private fun progressionOf(doc: Document, target: Element): Double {
        val body = doc.body()
        var before = 0
        var total = 0
        var reached = false
        NodeTraversor.traverse(
            NodeVisitor { node: Node, _: Int ->
                if (node === target) reached = true
                if (node is TextNode) {
                    val len = node.wholeText.length
                    total += len
                    if (!reached) before += len
                }
            },
            body,
        )
        return if (total == 0) 0.0 else before.toDouble() / total
    }

    /** Spine path of a Readium href, for matching against [Target.path]. */
    fun pathOf(href: String): String = normalize(Uri.decode(href.substringBefore('#')))

    private companion object {
        val SAFE_ID = Regex("[A-Za-z0-9_.-]+")
    }
}
