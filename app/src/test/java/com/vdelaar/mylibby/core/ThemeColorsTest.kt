package com.vdelaar.mylibby.core

import com.vdelaar.mylibby.core.datastore.ReaderSettings
import com.vdelaar.mylibby.core.datastore.ReaderTheme
import com.vdelaar.mylibby.core.datastore.colors
import com.vdelaar.mylibby.core.datastore.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeColorsTest {
    @Test fun blackOnWhiteIsMaximumContrast() {
        assertEquals(21.0, contrastRatio(0xFF000000, 0xFFFFFFFF), 0.01)
        assertEquals(1.0, contrastRatio(0xFF123456, 0xFF123456), 0.001)
    }

    @Test fun everyBuiltInThemeIsReadable() {
        for (t in ReaderTheme.entries) {
            val c = t.colors(ReaderSettings())
            assertTrue("${t.name} contrast", contrastRatio(c.bg, c.fg) >= 4.5)
        }
    }

    @Test fun warmDarkThemesAreDark() {
        listOf(ReaderTheme.EMBER, ReaderTheme.COCOA, ReaderTheme.AMBER).forEach { assertTrue(it.name, it.colors(ReaderSettings()).dark) }
    }

    @Test fun darkFlagMatchesTheBackground() {
        for (t in ReaderTheme.entries - ReaderTheme.CUSTOM) {
            assertEquals(t.name, t.dark, contrastRatio(t.bg, 0xFFFFFFFF) > contrastRatio(t.bg, 0xFF000000))
        }
    }

    @Test fun customThemeUsesTheReadersColours() {
        val s = ReaderSettings(customBg = 0xFFFFFFFF, customFg = 0xFF000000, customLink = 0xFF0000FF)
        val c = ReaderTheme.CUSTOM.colors(s)
        assertEquals(0xFFFFFFFF, c.bg)
        assertEquals(0xFF000000, c.fg)
        assertFalse("light custom background is not dark", c.dark)
        assertEquals(0x660000FF, c.selection)
    }
}
