package com.vdelaar.mylibby.ui.reader.readium

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import com.vdelaar.mylibby.core.datastore.ReaderSettings
import com.vdelaar.mylibby.core.datastore.ThemeColors
import com.vdelaar.mylibby.ui.reader.GuidePalettes
import com.vdelaar.mylibby.ui.reader.cssColor
import org.json.JSONObject
import kotlin.math.roundToInt

private fun mix(a: Long, b: Long, t: Float): Long = listOf(16, 8, 0).fold(0xFFL) { argb, shift ->
    val x = (a ushr shift) and 0xFF
    val y = (b ushr shift) and 0xFF
    (argb shl 8) or (x + (y - x) * t).roundToInt().toLong()
}

/** The gradient over every line of text, as guideCSS in reader.js draws it for Foliate; empty when it is switched off. */
fun guideCss(s: ReaderSettings, c: ThemeColors): String {
    if (!s.guidedColors) return ""
    val (from, to) = GuidePalettes[s.guidePalette.mod(GuidePalettes.size)]
    // On dark pages the palette is lightened so it keeps its contrast.
    fun tone(colour: Long) = mix(c.fg, if (c.dark) mix(colour, 0xFFFFFFFF, .45f) else colour, s.guideIntensity.coerceIn(0f, 1f)).cssColor()
    // Readium sets --USER__ properties on reflowable pages only; a fixed layout keeps its own colours.
    return """
        :root[style*="--USER__"] :is(p, li, dd, h1, h2, h3, h4, h5, h6) {
            background-image: linear-gradient(90deg, ${tone(from)}, ${tone(to)}) !important;
            -webkit-background-clip: text !important;
            background-clip: text !important;
            -webkit-text-fill-color: transparent !important;
        }
    """.trimIndent()
}

/** Puts [css] on every chapter Readium has loaded under this view, not only the one on screen, replacing what was there. */
internal fun View.applyGuide(css: String) {
    when (this) {
        is WebView -> evaluateJavascript(
            """(() => {
                let e = document.getElementById('guided-colours')
                if (!e) {
                    e = document.createElement('style')
                    e.id = 'guided-colours'
                    ;(document.head ?? document.documentElement).append(e)
                }
                e.textContent = ${JSONObject.quote(css)}
            })()""",
            null,
        )
        is ViewGroup -> for (i in 0 until childCount) getChildAt(i).applyGuide(css)
    }
}
