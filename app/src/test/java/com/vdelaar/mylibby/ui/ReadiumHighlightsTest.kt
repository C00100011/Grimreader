package com.vdelaar.mylibby.ui

import com.vdelaar.mylibby.ui.reader.readium.MarkStyle
import com.vdelaar.mylibby.ui.reader.readium.MarkTemplates
import com.vdelaar.mylibby.ui.reader.readium.markCss
import com.vdelaar.mylibby.ui.reader.readium.parseSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.Decoration
import org.readium.r2.shared.ExperimentalReadiumApi

class ReadiumHighlightsTest {
    @Test fun aSelectionIsTwoNumbers() {
        assertEquals(12 to 30, parseSelection("[12,30]"))
        for (none in listOf(null, "null", "[]", "[1]", "[1,2,3]", "{}")) assertNull("$none", parseSelection(none))
    }

    @Test fun everyStyleIsDrawnInItsColour() {
        val css = listOf("highlight", "underline", "strikethrough", "squiggly").map { markCss(it, "#81C784") }
        css.forEach { assertTrue(it, "81C784" in it && "!important" in it) }
        assertEquals("each looks different", 4, css.toSet().size)
        assertEquals("an unknown style is a highlight", css[0], markCss("blink", "#81C784"))
    }

    @Test fun onlyAColourReachesThePage() {
        for (bad in listOf("", "red", "#12345", "#123456\"><script>")) {
            assertTrue(bad, "FFD54F" in markCss("highlight", bad))
            assertFalse(bad, "script" in markCss("highlight", bad))
        }
    }

    @OptIn(ExperimentalReadiumApi::class)
    @Test fun theSentenceReadAloudIsDrawnToo() {
        assertNotNull(MarkTemplates[MarkStyle::class])
        assertNotNull("Readium's own style", MarkTemplates[Decoration.Style.Highlight::class])
    }
}
