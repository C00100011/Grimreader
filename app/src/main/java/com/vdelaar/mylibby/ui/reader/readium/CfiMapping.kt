package com.vdelaar.mylibby.ui.reader.readium

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.Selector

/**
 * A Readium-style position: resource [href] (zip path), the target element, and [progression] —
 * the fraction (0..1) of the resource's body text characters before the target point.
 */
data class PositionTarget(
    val href: String,
    val cssSelector: String?,
    val progression: Double,
)

/** Characters [start] until [end] of the text in the body of [href]. */
data class TextSpan(
    val href: String,
    val start: Int,
    val end: Int,
)

/** A [TextSpan] the way Readium finds it on the page: its words, those around them, and the element that holds it all. */
data class TextQuote(
    val href: String,
    val cssSelector: String,
    val before: String,
    val text: String,
    val after: String,
)

/** The element a CFI's steps reach and the [chars] of text in [body] before its point; [exact] when every step exists. */
private class Spot(
    val el: Element,
    val body: Element,
    val chars: Int,
    val exact: Boolean,
)

/**
 * Lands on the deepest element the CFI's element steps reach. A text-node (odd) step or a step past
 * the end stops the walk there; the offset only counts when the text step is the last one.
 */
private fun locate(
    root: Element,
    cfi: Cfi,
): Spot {
    var el: Element = root
    var inner = 0
    var exact = true
    for ((i, step) in cfi.path.withIndex()) {
        if (step % 2 == 0) {
            val child = el.children().getOrNull(step / 2 - 1)
            if (child == null) {
                // The steps just before the first and just past the last element are the edges of their parent.
                val past = step / 2 - 1 == el.childrenSize()
                exact = i == cfi.path.lastIndex && (past || step == 0)
                if (exact && past) inner = textLength(el)
                break
            }
            el = child
        } else {
            val nodes = el.childNodes().zip(el.childNodes().gapsOf())
            val before = nodes.filter { it.second < step / 2 }.sumOf { textLength(it.first) }
            val gapLength = nodes.filter { it.first !is Element && it.second == step / 2 }.sumOf { textLength(it.first) }
            val offset = if (i == cfi.path.lastIndex) (cfi.offset ?: 0).coerceIn(0, gapLength) else 0
            inner = before + offset
            exact = i == cfi.path.lastIndex
            break
        }
    }
    val body = bodyOf(root)
    // html, head and anything outside body sit before the body text
    val inBody = el === body || body in el.parents()
    return Spot(el, body, if (inBody) textLength(body, stop = el) + inner else 0, exact)
}

/** The place [cfi] points at, or the nearest one this file has. Null only when the spine step is out of range. */
fun EpubArchive.resolve(cfi: Cfi): PositionTarget? {
    val href = spine.getOrNull(cfi.spineIndex) ?: return null
    val root = document(href)?.firstElementChild()
    if (root == null || cfi.path.isEmpty()) return PositionTarget(href, null, 0.0)
    val spot = locate(root, cfi)
    val total = textLength(spot.body)
    val progression = if (total == 0) 0.0 else (spot.chars.toDouble() / total).coerceIn(0.0, 1.0)
    return PositionTarget(href, selectorOf(spot.el), progression)
}

/** The text a range CFI covers; null when it is no range, is empty, or does not fit this file exactly. */
fun EpubArchive.spanOf(cfi: String): TextSpan? {
    val (start, end) = parseCfiRange(cfi) ?: return null
    val href = spine.getOrNull(start.spineIndex) ?: return null
    val root = document(href)?.firstElementChild() ?: return null
    val from = locate(root, start).takeIf { it.exact } ?: return null
    val to = locate(root, end).takeIf { it.exact } ?: return null
    return if (from.chars < to.chars) TextSpan(href, from.chars, to.chars) else null
}

/** The range CFI of [span]; null when its chapter is not in the spine or it covers no text there. */
fun EpubArchive.cfiFor(span: TextSpan): String? {
    val spineStep = spineIndexOf(span.href).takeIf { it >= 0 }?.let { (it + 1) * 2 } ?: return null
    val (from, to) = ends(span) ?: return null
    return formatRange(pointCfi(spineStep, from.first, from.second), pointCfi(spineStep, to.first, to.second))
}

/** The words of [span], with up to [context] characters on either side so that they are found in the right place. */
fun EpubArchive.quote(
    span: TextSpan,
    context: Int = 100,
): TextQuote? {
    val (from, to) = ends(span) ?: return null
    val holders = to.first.parents().toSet()
    val el = from.first.parents().firstOrNull { it in holders } ?: return null
    val body = bodyOf(document(span.href)?.firstElementChild() ?: return null)
    val text = textNodes(el).joinToString("") { it.wholeText }
    val start = span.start - textLength(body, stop = el)
    val end = start + span.end - span.start
    return TextQuote(span.href, selectorOf(el), text.substring(0, start).takeLast(context), text.substring(start, end), text.substring(end).take(context))
}

/** The text nodes [span] starts and ends in, with the offsets there; null when it is empty or runs past the text. */
private fun EpubArchive.ends(span: TextSpan): Pair<Pair<TextNode, Int>, Pair<TextNode, Int>>? {
    val texts = textNodes(bodyOf(document(span.href)?.firstElementChild() ?: return null))
    if (span.start < 0 || span.start >= span.end) return null
    var before = 0
    var from: Pair<TextNode, Int>? = null
    for (node in texts) {
        val after = before + node.wholeText.length
        if (from == null && span.start < after) from = node to span.start - before
        if (span.end <= after) return from?.let { it to (node to span.end - before) }
        before = after
    }
    return null
}

private fun TextNode.parents(): List<Element> = (parent() as Element).let { listOf(it) + it.parents() }

/**
 * CFI for [cssSelector] in [href] when it parses and matches (any selector, Readium's included);
 * otherwise for the character at [progression]. Null when [href] isn't in the spine.
 */
fun EpubArchive.cfiFor(
    href: String,
    cssSelector: String?,
    progression: Double,
): String? {
    val index = spineIndexOf(href)
    if (index < 0) return null
    val spineStep = (index + 1) * 2
    val root = document(href)?.firstElementChild() ?: return Cfi(spineStep, emptyList(), null).format()
    val selected =
        cssSelector?.takeIf { it.isNotBlank() }?.let {
            try {
                root.ownerDocument()?.selectFirst(it)
            } catch (_: Selector.SelectorParseException) {
                null
            } catch (_: IllegalArgumentException) {
                null // e.g. a bad regex inside :matches()
            }
        }
    if (selected != null) return Cfi(spineStep, pathOf(selected), null).format()
    return cfiAt(spineStep, root, progression)
}

private fun cfiAt(
    spineStep: Int,
    root: Element,
    progression: Double,
): String {
    val body = bodyOf(root)
    val texts = textNodes(body)
    val total = texts.sumOf { it.wholeText.length }
    if (total == 0) return Cfi(spineStep, pathOf(body), null).format()
    val target = (progression.coerceIn(0.0, 1.0) * total).toInt().coerceAtMost(total - 1)
    var start = 0
    var i = 0
    while (start + texts[i].wholeText.length <= target) start += texts[i++].wholeText.length
    return pointCfi(spineStep, texts[i], target - start).format()
}

/** The CFI of the character [offset] places into [node]. */
private fun pointCfi(
    spineStep: Int,
    node: TextNode,
    offset: Int,
): Cfi {
    val parent = node.parent() as Element
    val siblings = parent.childNodes()
    val gaps = siblings.gapsOf()
    val gap = gaps[node.siblingIndex()]
    // a gap may hold several text nodes; the offset counts from the gap's start
    val gapBefore =
        siblings
            .zip(gaps)
            .take(node.siblingIndex())
            .filter {
                it.first !is Element && it.second == gap
            }.sumOf { textLength(it.first) }
    return Cfi(spineStep, pathOf(parent) + (gap * 2 + 1), gapBefore + offset)
}

/** `#id` when the id is unique and a plain CSS identifier, else `:root > :nth-child(i) > …`. */
internal fun selectorOf(el: Element): String {
    val id = el.id()
    val doc: Document? = el.ownerDocument()
    if (CSS_IDENT.matches(id) && doc != null && doc.getElementsByAttributeValue("id", id).size == 1) return "#$id"
    return el.ancestorsBelowRoot().joinToString("", prefix = ":root") { " > :nth-child(${it.elementSiblingIndex() + 1})" }
}

private val CSS_IDENT = Regex("-?[_a-zA-Z][_a-zA-Z0-9-]*")

private fun Element.ancestorsBelowRoot(): List<Element> =
    (listOf(this) + parents())
        .filter {
            it.parent() is Element &&
                it.parent() !is Document
        }.reversed()

private fun pathOf(el: Element): List<Int> = el.ancestorsBelowRoot().map { (it.elementSiblingIndex() + 1) * 2 }

/**
 * For each child node, how many element siblings precede it: text in gap k has CFI step 2k+1,
 * so a node with value < k precedes gap k.
 */
private fun List<Node>.gapsOf(): List<Int> {
    var k = 0
    return map { if (it is Element) k++ else k }
}

private fun bodyOf(root: Element): Element = root.children().firstOrNull { it.normalName() == "body" } ?: root

internal fun textNodes(root: Node): List<TextNode> =
    buildList {
        fun walk(n: Node) {
            if (n is TextNode) add(n) else n.childNodes().forEach(::walk)
        }
        walk(root)
    }

/** Text characters under [root], or only those before [stop] in document order. */
private fun textLength(
    root: Node,
    stop: Node? = null,
): Int {
    var n = 0
    var done = false

    fun walk(node: Node) {
        if (done) return
        if (node === stop) {
            done = true
            return
        }
        if (node is TextNode) n += node.wholeText.length
        node.childNodes().forEach(::walk)
    }
    walk(root)
    return n
}
