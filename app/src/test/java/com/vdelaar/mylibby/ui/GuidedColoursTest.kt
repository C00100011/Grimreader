package com.vdelaar.mylibby.ui

import com.vdelaar.mylibby.core.datastore.ReaderSettings
import com.vdelaar.mylibby.core.datastore.ThemeColors
import com.vdelaar.mylibby.ui.reader.readium.guideCss
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedColoursTest {
    private val light = ThemeColors(bg = 0xFFFFFFFF, fg = 0xFF000000, link = 0xFF0000FF, selection = 0x660000FF, dark = false)
    private val dark = light.copy(bg = 0xFF000000, fg = 0xFFFFFFFF, dark = true)
    private val on = ReaderSettings(guidedColors = true, guidePalette = 0, guideIntensity = 1f)

    private fun assertGradient(from: String, to: String, css: String) = assertTrue(css, "linear-gradient(90deg, $from, $to)" in css)

    @Test fun `nothing is drawn when switched off`() = assertEquals("", guideCss(on.copy(guidedColors = false), light))

    @Test fun `full intensity shows the palette itself`() = assertGradient("#1d4ed8", "#0d9488", guideCss(on, light))

    @Test fun `lower intensity stays closer to the text colour`() = assertGradient("#0f276c", "#074a44", guideCss(on.copy(guideIntensity = .5f), light))

    @Test fun `a dark page gets a lighter palette`() = assertGradient("#839eea", "#7ac4be", guideCss(on, dark))

    @Test fun `an unknown palette number wraps around`() = assertGradient("#c2410c", "#be185d", guideCss(on.copy(guidePalette = 5), light))
}
