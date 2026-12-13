package com.zakjholt.lecturn.reader

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * Converts between Readium positions and the two position formats other readers sync with:
 *
 * - **EPUB CFIs** (`epubcfi(/6/N!/4/2/…)`), used by Grimmory's web reader. Chapters are parsed with jsoup's HTML
 *   parser, as Grimmory does, so element steps line up with the server's.
 * - **KOReader XPointers** (`/body/DocFragment[N]/body/div[1]/p[4]/text()[1].12`), used by KOReader sync servers,
 *   KOReader itself and CrossPoint. Chapters are parsed as XML, like those readers do, so no elements are added
 *   (no implied `tbody`) and sibling indexes match theirs.
 *
 * Spine indexes come from the OPF itself (all itemrefs, like Grimmory, KOReader and CrossPoint count them, not
 * Readium's linear-only reading order).
 *
 * This class has no Android dependencies so it can be tested on the JVM.
 */
class EpubPositions(private val file: File) {

    /** A position resolved from a CFI or XPointer. */
    data class Target(
        val path: String,
        val cssSelector: String,
        val highlight: String?,
        val chapterProgression: Double,
        val before: String? = null,
    )

    private val spine: List<String> by lazy { runCatching { readSpine() }.getOrDefault(emptyList()) }
    private val htmlDocs = DocCache()
    private val xmlDocs = DocCache()

    private class DocCache : LinkedHashMap<String, Document>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Document>?) = size > 3
    }

    // ---- EPUB structure ----

    private fun readSpine(): List<String> {
        ZipFile(file).use { zip ->
            val container = zip.getEntry("META-INF/container.xml") ?: return emptyList()
            val containerDoc = zip.getInputStream(container).use { Jsoup.parse(it, "UTF-8", "", Parser.xmlParser()) }
            val opfPath = containerDoc.selectFirst("rootfile")?.attr("full-path")?.takeIf { it.isNotBlank() }
                ?: return emptyList()
            val opfEntry = zip.getEntry(opfPath) ?: return emptyList()
            val opf = zip.getInputStream(opfEntry).use { Jsoup.parse(it, "UTF-8", "", Parser.xmlParser()) }
            val baseDir = opfPath.substringBeforeLast('/', "")
            val manifest = opf.getElementsByTag("item").associate { it.attr("id") to it.attr("href") }
            return opf.getElementsByTag("itemref").mapNotNull { ref ->
                manifest[ref.attr("idref")]?.let { href ->
                    normalize(if (baseDir.isEmpty()) decode(href.substringBefore('#')) else "$baseDir/${decode(href.substringBefore('#'))}")
                }
            }
        }
    }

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

    private fun document(path: String, xml: Boolean): Document? {
        val cache = if (xml) xmlDocs else htmlDocs
        synchronized(cache) {
            cache[path]?.let { return it }
            val doc = ZipFile(file).use { zip ->
                val entry = zip.getEntry(path) ?: return null
                zip.getInputStream(entry).use {
                    Jsoup.parse(it, null, "", if (xml) Parser.xmlParser() else Parser.htmlParser())
                }
            }
            cache[path] = doc
            return doc
        }
    }

    private fun Document.bodyElement(): Element? = getElementsByTag("body").firstOrNull()

    /** Spine path of a Readium href, for matching against [Target.path]. */
    fun pathOf(href: String): String = normalize(decode(href.substringBefore('#')))

    private fun spineIndexOf(href: String): Int = spine.indexOf(pathOf(href))

    // ---- EPUB CFI ----

    /** Builds an element-level CFI for the element matching [cssSelector] in the chapter at [href]. */
    fun cfiFor(href: String, cssSelector: String): String? = runCatching {
        val index = spineIndexOf(href).takeIf { it >= 0 } ?: return null
        val doc = document(spine[index], xml = false) ?: return null
        cfiForElement(index, doc.selectFirst(cssSelector) ?: return null)
    }.getOrNull()

    /** Like [cfiFor], for the text at [progression] (0..1) through the chapter, when no element is known. */
    fun cfiForProgression(href: String, progression: Double): String? = runCatching {
        val index = spineIndexOf(href).takeIf { it >= 0 } ?: return null
        val doc = document(spine[index], xml = false) ?: return null
        val body = doc.bodyElement() ?: return null
        val (text, _) = textAt(body, progression) ?: return null
        cfiForElement(index, text.parent() as? Element ?: return null)
    }.getOrNull()

    private fun cfiForElement(spineIndex: Int, target: Element): String? {
        var element: Element? = target
        val steps = ArrayDeque<String>()
        while (element != null && element.parent() != null && element.parent() !is Document) {
            val id = element.id().takeIf { SAFE_ID.matches(it) }
            steps.addFirst("/" + (element.elementSiblingIndex() + 1) * 2 + (id?.let { "[$it]" } ?: ""))
            element = element.parent()
        }
        if (steps.isEmpty()) return null
        return "epubcfi(/6/${(spineIndex + 1) * 2}!${steps.joinToString("")})"
    }

    /** Resolves [cfi] to a chapter, an element selector and a text snippet Readium can scroll to. */
    fun resolve(cfi: String): Target? = runCatching { resolveCfi(cfi) }.getOrNull()

    private fun resolveCfi(cfi: String): Target? {
        val inner = cfi.trim().removePrefix("epubcfi(").removeSuffix(")")
        val bang = inner.indexOf('!').takeIf { it > 0 } ?: return null
        val spinePos = inner.substring(0, bang).split('/').getOrNull(2)?.substringBefore('[')?.toIntOrNull()
            ?: return null
        val path = spine.getOrNull(spinePos / 2 - 1) ?: return null
        val doc = document(path, xml = false) ?: return null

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

        // Grimmory writes an offset into the element's text without a text step (`/4/2/6:120`).
        val raw = if (textStep != null) cfiTextAt(element, textStep)?.drop(offset ?: 0)
        else offset?.let { element.wholeText().drop(it) }
        val highlight = snippet(raw) ?: snippet(element.wholeText())

        return Target(path, element.cssSelector(), highlight, progressionOf(doc.body(), element, null, 0))
    }

    /** Text of the CFI text step [step] (odd) among [element]'s children. */
    private fun cfiTextAt(element: Element, step: Int): String? {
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

    // ---- KOReader XPointers ----

    /**
     * Builds an XPointer for the start of the element matching [cssSelector] in the chapter at [href], in the form
     * CrossPoint writes: every step indexed, then `text()[n].offset` (`n` counts non-empty text nodes, the offset
     * counts code points). KOReader reads the same form.
     */
    fun xpointerFor(href: String, cssSelector: String): String? = runCatching {
        val index = spineIndexOf(href).takeIf { it >= 0 } ?: return null
        val doc = document(spine[index], xml = true) ?: return null
        val element = doc.selectFirst(cssSelector) ?: return null
        val text = firstText(element)
        if (text != null) xpointerForText(index, text, 0)
        else elementPath(index, element)?.let { "$it.0" }
    }.getOrNull()

    /** Like [xpointerFor], for the text at [progression] (0..1) through the chapter, when no element is known. */
    fun xpointerForProgression(href: String, progression: Double): String? = runCatching {
        val index = spineIndexOf(href).takeIf { it >= 0 } ?: return null
        val doc = document(spine[index], xml = true) ?: return null
        val body = doc.bodyElement() ?: return null
        val (text, offset) = textAt(body, progression) ?: return "/body/DocFragment[${index + 1}]/body.0"
        xpointerForText(index, text, offset)
    }.getOrNull()

    private fun xpointerForText(spineIndex: Int, text: TextNode, offset: Int): String? {
        val parent = text.parent() as? Element ?: return null
        val path = elementPath(spineIndex, parent) ?: return null
        var n = 0
        for (node in parent.childNodes()) {
            if (node is TextNode && node.wholeText.isNotEmpty()) n++
            if (node === text) break
        }
        val whole = text.wholeText
        val codePoints = whole.codePointCount(0, offset.coerceIn(0, whole.length))
        return "$path/text()[$n].$codePoints"
    }

    /** `/body/DocFragment[N]/body/div[1]/p[4]` for [element], or null if it isn't inside the body. */
    private fun elementPath(spineIndex: Int, element: Element): String? {
        val segments = ArrayDeque<String>()
        var current: Element = element
        while (!current.isBody()) {
            val parent = current.parent() ?: return null
            val name = current.localName()
            val index = parent.children().takeWhile { it !== current }.count { it.localName() == name } + 1
            segments.addFirst("$name[$index]")
            current = parent
        }
        val prefix = "/body/DocFragment[${spineIndex + 1}]/body"
        return if (segments.isEmpty()) prefix else prefix + "/" + segments.joinToString("/")
    }

    /** Resolves a KOReader XPointer to a chapter, an element selector and a text snippet Readium can scroll to. */
    fun resolveXPointer(xpointer: String): Target? = runCatching { resolveXPointerOrNull(xpointer.trim()) }.getOrNull()

    private fun resolveXPointerOrNull(xpointer: String): Target? {
        val match = XPOINTER.matchEntire(xpointer) ?: return null
        val path = spine.getOrNull(match.groupValues[1].toInt() - 1) ?: return null
        val doc = document(path, xml = true) ?: return null
        val body = doc.bodyElement() ?: return null

        // Split off the terminal position: "/text()[n].offset", "/text().offset" or an element's ".offset".
        var rest = match.groupValues[2].removePrefix("/body")
        var textIndex: Int? = null
        var offset = 0
        TEXT_TAIL.find(rest)?.let { tail ->
            textIndex = tail.groupValues[1].ifEmpty { "1" }.toInt()
            offset = tail.groupValues[2].ifEmpty { "0" }.toInt()
            rest = rest.substring(0, tail.range.first)
        } ?: ELEMENT_TAIL.find(rest)?.let { tail ->
            rest = rest.substring(0, tail.range.first)
        }

        val steps = rest.split('/').filter { it.isNotEmpty() }.map { seg ->
            val bracket = seg.indexOf('[')
            if (bracket < 0) Step(seg.lowercase(), 1)
            else Step(seg.substring(0, bracket).lowercase(), seg.substring(bracket + 1).substringBefore(']').toIntOrNull() ?: 1)
        }
        val element = walk(body, steps)
            // Some producers leave out an unindexed wrapper: let the first step match at any depth.
            ?: steps.firstOrNull()?.let { first ->
                body.getElementsByTag(first.tag).asSequence()
                    .filter { it !== body && sameTagIndex(it) == first.index }
                    .firstNotNullOfOrNull { walk(it, steps.drop(1)) }
            }
            ?: return null

        val texts = element.childNodes().filterIsInstance<TextNode>().filter { it.wholeText.isNotEmpty() }
        val text = textIndex?.let { texts.getOrNull(it - 1) ?: texts.lastOrNull() }
        val charOffset = text?.wholeText?.let { whole ->
            runCatching { whole.offsetByCodePoints(0, offset.coerceAtMost(whole.codePointCount(0, whole.length))) }
                .getOrDefault(0)
        } ?: 0

        val highlight = text?.let { snippet(it.wholeText.substring(charOffset)) } ?: snippet(element.wholeText())
        val before = text?.wholeText?.substring(0, charOffset)?.takeLast(32)?.takeIf { it.isNotBlank() }
        return Target(
            path = path,
            cssSelector = element.cssSelector(),
            highlight = highlight,
            chapterProgression = progressionOf(body, element, text, charOffset),
            before = if (highlight != null) before else null,
        )
    }

    private data class Step(val tag: String, val index: Int)

    private fun walk(root: Element, steps: List<Step>): Element? {
        var current = root
        for (step in steps) {
            current = current.children().filter { it.localName() == step.tag }.getOrNull(step.index - 1) ?: return null
        }
        return current
    }

    private fun sameTagIndex(element: Element): Int {
        val parent = element.parent() ?: return 1
        val name = element.localName()
        return parent.children().takeWhile { it !== element }.count { it.localName() == name } + 1
    }

    // ---- Shared helpers ----

    private fun Element.localName(): String = normalName().substringAfter(':')

    private fun Element.isBody(): Boolean = localName() == "body"

    /** The first text node under [element] with visible text. */
    private fun firstText(element: Element): TextNode? {
        var found: TextNode? = null
        NodeTraversor.filter(
            object : NodeFilter {
                override fun head(node: Node, depth: Int): NodeFilter.FilterResult {
                    if (node is TextNode && !node.isBlank) {
                        found = node
                        return NodeFilter.FilterResult.STOP
                    }
                    return NodeFilter.FilterResult.CONTINUE
                }
            },
            element,
        )
        return found
    }

    /** The text node, and the offset in it, at [progression] (0..1) of the text under [body]; never a blank one. */
    private fun textAt(body: Element, progression: Double): Pair<TextNode, Int>? {
        val texts = mutableListOf<TextNode>()
        NodeTraversor.traverse(NodeVisitor { node: Node, _: Int -> if (node is TextNode) texts += node }, body)
        val total = texts.sumOf { it.wholeText.length }
        if (total == 0) return null
        val target = (progression.coerceIn(0.0, 1.0) * total).toInt()
        var seen = 0
        for ((i, node) in texts.withIndex()) {
            val len = node.wholeText.length
            if (target < seen + len || i == texts.lastIndex) {
                if (!node.isBlank) return node to (target - seen).coerceIn(0, len)
                // Whitespace: move on to the start of the next real text.
                return texts.drop(i + 1).firstOrNull { !it.isBlank }?.let { it to 0 }
                    ?: texts.lastOrNull { !it.isBlank }?.let { it to 0 }
            }
            seen += len
        }
        return null
    }

    /** Share of [body]'s text before [target] (and [offset] chars into [text], if given). */
    private fun progressionOf(body: Element, target: Element, text: TextNode?, offset: Int): Double {
        var before = 0
        var total = 0
        var reached = false
        NodeTraversor.traverse(
            NodeVisitor { node: Node, _: Int ->
                if (node === target && text == null) reached = true
                if (node is TextNode) {
                    val len = node.wholeText.length
                    total += len
                    if (node === text) {
                        before += offset
                        reached = true
                    } else if (!reached) before += len
                }
            },
            body,
        )
        return if (total == 0) 0.0 else before.toDouble() / total
    }

    private fun snippet(raw: String?): String? =
        raw?.trimStart()?.take(64)?.trimEnd()?.takeIf { it.length >= 3 }

    companion object {
        private val SAFE_ID = Regex("[A-Za-z0-9_.-]+")
        private val XPOINTER = Regex("/body/DocFragment\\[(\\d+)](.*)")
        private val TEXT_TAIL = Regex("/text\\(\\)(?:\\[(\\d+)])?(?:\\.(\\d+))?$")
        private val ELEMENT_TAIL = Regex("\\.(\\d+)$")

        /** Percent-decodes a URL path (`+` stays a plus sign), as UTF-8. */
        fun decode(s: String): String {
            if ('%' !in s) return s
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 <= s.lastIndex) {
                    val byte = s.substring(i + 1, i + 3).toIntOrNull(16)
                    if (byte != null) {
                        out.write(byte)
                        i += 3
                        continue
                    }
                }
                out.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
            return out.toString("UTF-8")
        }
    }
}
