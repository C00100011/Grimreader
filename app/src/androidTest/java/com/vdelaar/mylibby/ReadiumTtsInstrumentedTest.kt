package com.vdelaar.mylibby

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vdelaar.mylibby.ui.reader.readium.ReadiumBook
import com.vdelaar.mylibby.ui.reader.readium.ReadiumSupport
import com.vdelaar.mylibby.ui.reader.readium.ReadiumTts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Reading a real EPUB aloud with Readium: which text comes next, and where it is in the book. */
@RunWith(AndroidJUnit4::class)
class ReadiumTtsInstrumentedTest {
    private lateinit var book: ReadiumBook

    @Before fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "tts-test.epub")
        context.assets.open("demo/the-time-machine.epub").use { i -> file.outputStream().use { i.copyTo(it) } }
        book = ReadiumSupport.open(context, file)
    }

    @After fun tearDown() = book.close()

    private fun List<com.vdelaar.mylibby.tts.TtsSegment>?.text() = this?.joinToString(" ") { it.text }

    @Test fun goesForwardAndBackWithoutSkippingOrRepeating() = runBlocking {
        val tts = ReadiumTts(book.publication, book.atFraction(0.5))
        val a = tts.next().text()
        val b = tts.next().text()
        assertNotEquals(a, b)
        assertEquals(a, tts.previous().text())
        val earlier = tts.previous().text()
        assertNotEquals(a, earlier)
        assertEquals(a, tts.next().text())
        assertEquals(b, tts.next().text())
    }

    /** What Readium reports as the first visible element: a paragraph, or a header that holds no text. */
    private fun at(selector: String) = runBlocking { book.locatorFor("epub/text/imprint.xhtml")!! }
        .let { it.copy(locations = it.locations.copy(otherLocations = mapOf("cssSelector" to selector))) }

    @Test fun startsAtTheFirstVisibleElement() = runBlocking {
        val tts = { selector: String -> ReadiumTts(book.publication, at(selector)) }
        assertTrue(tts("#imprint > p:nth-child(3)").next().text()!!.startsWith("This particular ebook"))
        val top = tts("#imprint > header").next().text()!!
        assertTrue(top, top == "Imprint" || top.startsWith("This ebook is the product"))
    }

    @Test fun previousAtTheStartOfTheBookRepeatsTheFirstParagraph() = runBlocking {
        val tts = ReadiumTts(book.publication, null)
        val first = tts.next().text()
        assertEquals(first, tts.previous().text())
    }

    @Test fun resumesFromTheSentenceThatWasRead() = runBlocking {
        val tts = ReadiumTts(book.publication, book.atFraction(0.5))
        var block = tts.next()!!
        while (block.size < 3) block = tts.next()!!
        val locator = tts.onStarted(block[1].mark)
        assertNotNull(locator)
        assertEquals(block[1].text, locator!!.text.highlight!!.replace(Regex("\\s+"), " ").trim())
        assertEquals(block.drop(1), tts.resume())
    }

    @Test fun aLateMarkOfThePreviousParagraphDoesNotMoveTheResumePoint() = runBlocking {
        val tts = ReadiumTts(book.publication, book.atFraction(0.5))
        var first = tts.next()!!
        while (first.size < 2) first = tts.next()!!
        val second = tts.next()!!
        assertNotNull(tts.onStarted(first.last().mark))
        assertEquals(second, tts.resume())
    }

    @Test fun readsThroughAllChaptersAndEnds() = runBlocking {
        val tts = ReadiumTts(book.publication, null)
        val chapters = mutableSetOf<String>()
        while (true) {
            val block = tts.next() ?: break
            chapters += tts.onStarted(block.first().mark)!!.href.toString()
        }
        assertTrue("only $chapters", chapters.size > 10)
        assertNull(tts.next())
    }
}
