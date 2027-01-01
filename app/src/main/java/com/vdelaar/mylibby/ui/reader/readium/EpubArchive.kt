package com.vdelaar.mylibby.ui.reader.readium

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.Closeable
import java.io.File
import java.net.URI
import java.util.zip.ZipFile

/** Read-only view of an EPUB zip: the spine and its XHTML documents. */
class EpubArchive private constructor(
    private val zip: ZipFile,
) : Closeable by zip {
    constructor(file: File) : this(ZipFile(file))

    private val documents = mutableMapOf<String, Document?>()

    /** Zip paths of every spine `itemref` (linear or not) in OPF order — CFI spine steps count them all. */
    val spine: List<String> = readSpine()

    private fun parse(path: String): Document? {
        val entry = zip.getEntry(path) ?: return null
        val doc = zip.getInputStream(entry).use { Jsoup.parse(it, null, "", Parser.xmlParser()) }
        // XML end-of-line handling (as browsers, so foliate-js offsets match): CRLF and lone CR become LF
        textNodes(doc).forEach { if ('\r' in it.wholeText) it.text(it.wholeText.replace("\r\n", "\n").replace('\r', '\n')) }
        return doc
    }

    private fun readSpine(): List<String> {
        val opfPath = parse("META-INF/container.xml")?.selectFirst("*|rootfile[full-path]")?.attr("full-path") ?: return emptyList()
        val opf = parse(opfPath) ?: return emptyList()
        val hrefs = opf.select("*|manifest > *|item").associate { it.attr("id") to resolvePath(opfPath, it.attr("href")) }
        return opf.select("*|spine > *|itemref").mapNotNull { hrefs[it.attr("idref")] }
    }

    /** Parsed (and cached) document at [href]; null when it isn't in the archive. */
    fun document(href: String): Document? = normalize(href).let { path -> documents.getOrPut(path) { parse(path) } }

    /** Spine index of [href] (a zip path or Readium's publication-relative URL), or -1. */
    fun spineIndexOf(href: String): Int = spine.indexOf(normalize(href))
}

private fun normalize(href: String): String {
    val bare = href.substringBefore('#')
    return (runCatching { URI(bare).normalize().path }.getOrNull() ?: bare).trimStart('/')
}

/** Zip path of [href] as written in the file at [base] (relative, percent-encoded). */
private fun resolvePath(
    base: String,
    href: String,
): String =
    runCatching { URI(null, null, base, null).resolve(URI(href.substringBefore('#'))).path }.getOrNull()?.trimStart('/')
        ?: (base.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + href.substringBefore('#'))
