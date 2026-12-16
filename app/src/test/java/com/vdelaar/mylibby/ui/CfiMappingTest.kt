package com.vdelaar.mylibby.ui

import com.vdelaar.mylibby.ui.reader.readium.Cfi
import com.vdelaar.mylibby.ui.reader.readium.EpubArchive
import com.vdelaar.mylibby.ui.reader.readium.PositionTarget
import com.vdelaar.mylibby.ui.reader.readium.cfiFor
import com.vdelaar.mylibby.ui.reader.readium.format
import com.vdelaar.mylibby.ui.reader.readium.parseCfi
import com.vdelaar.mylibby.ui.reader.readium.resolve
import com.vdelaar.mylibby.ui.reader.readium.selectorOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CfiMappingTest {
    private fun xhtml(body: String) =
        """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>T</title></head><body>$body</body></html>"""

    private fun epub(
        c1: String = xhtml("<p>One</p>"),
        c2: String = xhtml("""<p id="a">Alpha</p><p>Beta</p><div><p>Gamma</p></div>"""),
    ): EpubArchive {
        val file = File.createTempFile("tiny", ".epub").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            put("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            // The manifest is deliberately in another order than the spine, and the second chapter is not linear.
            put("content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest><item id="i2" href="c2.xhtml" media-type="application/xhtml+xml"/><item id="i1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="i1"/><itemref idref="i2" linear="no"/></spine></package>""")
            put("c1.xhtml", c1)
            put("c2.xhtml", c2)
        }
        return EpubArchive(file)
    }

    private fun EpubArchive.at(cfi: String) = resolve(parseCfi(cfi)!!)

    @Test fun parsesWhatFoliateAndTheWebReaderWrite() {
        assertEquals(Cfi(12, listOf(4, 2), 10), parseCfi("epubcfi(/6/12!/4/2:10)"))
        assertEquals("a range counts from its start", Cfi(8, listOf(4, 2, 2, 1), 0), parseCfi("epubcfi(/6/8!/4/2,/2/1:0,/40/1:120)"))
        assertEquals("ids are ignored", Cfi(4, listOf(4, 10), 3), parseCfi("epubcfi(/6/4[chap01]!/4[body01]/10[para05]:3)"))
        assertEquals(Cfi(10, emptyList(), null), parseCfi("epubcfi(/6/10)"))
        assertEquals("epubcfi(/6/2!/4/2/2/1:0)", parseCfi("epubcfi(/6/2!/4/2/2/1:0)")!!.format())
    }

    @Test fun garbageIsNoCfi() {
        for (s in listOf("", "/6/4", "epubcfi(/6/x)", "epubcfi(/4/2!/4)", "epubcfi(/6/99999999999)", "epubcfi(/6/4!/4:99999999999)")) assertNull(s, parseCfi(s))
    }

    @Test fun aCfiLeadsToItsElement() = epub().use {
        assertEquals(PositionTarget("c2.xhtml", "#a", 0.0), it.at("epubcfi(/6/4!/4/2)"))
        assertEquals(":root > :nth-child(2) > :nth-child(3) > :nth-child(1)", it.at("epubcfi(/6/4!/4/6/2)")!!.cssSelector)
        assertEquals("the offset counts", 3.0 / 14, it.at("epubcfi(/6/4!/4/2/1:3)")!!.progression, 1e-9)
        assertEquals(PositionTarget("c1.xhtml", null, 0.0), it.at("epubcfi(/6/2)"))
    }

    @Test fun aCfiFromAnotherEditionNeverThrows() = epub().use {
        assertNull("no such chapter", it.at("epubcfi(/6/40)"))
        assertEquals("no such paragraph", ":root > :nth-child(2)", it.at("epubcfi(/6/4!/4/40)")!!.cssSelector)
        assertEquals("#a", it.at("epubcfi(/6/4!/4/2/9:100)")!!.cssSelector)
    }

    @Test fun aPlaceBecomesACfi() = epub().use {
        assertEquals("epubcfi(/6/4!/4/2)", it.cfiFor("c2.xhtml", "#a", 0.9))
        assertEquals("epubcfi(/6/4!/4/4/1:2)", it.cfiFor("c2.xhtml", null, 0.5))
        assertEquals("a selector that does not match", "epubcfi(/6/4!/4/4/1:2)", it.cfiFor("c2.xhtml", "p:matches((", 0.5))
        assertNull(it.cfiFor("missing.xhtml", null, 0.0))
    }

    @Test fun lineEndsCountLikeInABrowser() {
        for (end in listOf("\n", "\r\n", "\r")) epub(c2 = xhtml("<p>ab${end}cd</p>")).use { assertEquals("epubcfi(/6/4!/4/2/1:4)", it.cfiFor("c2.xhtml", null, 0.9)) }
    }

    @Test fun thereAndBackAgain() = epub(
        c1 = xhtml("\n <h1>Chapter &amp; verse</h1>\n <p>Call me <em>Ishmael</em>. Some years ago, never mind <!-- note -->how long <b>precisely</b>, having little or no money.</p>\n"),
    ).use {
        for (p in listOf(0.0, 0.13, 0.5, 0.87)) assertEquals(p, it.at(it.cfiFor("c1.xhtml", null, p)!!)!!.progression, 0.02)
    }

    @Test fun everyParagraphOfTheDemoBooksRoundTrips() {
        val books = File("src/main/assets").walk().filter { it.extension == "epub" }.toList()
        assertTrue("no demo books found", books.isNotEmpty())
        for (book in books) EpubArchive(book).use { b ->
            val paragraphs = b.spine.flatMap { href -> b.document(href)!!.select("*|p").map { href to selectorOf(it) } }
            assertTrue(book.name, paragraphs.isNotEmpty())
            for ((href, selector) in paragraphs) assertEquals(selector, b.at(b.cfiFor(href, selector, 0.0)!!)!!.cssSelector)
        }
    }
}
