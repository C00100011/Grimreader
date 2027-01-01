package com.vdelaar.mylibby.ui.reader.readium

import android.os.Parcel
import com.vdelaar.mylibby.core.database.AnnotationEntity
import com.vdelaar.mylibby.ui.reader.HighlightColors
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.html.HtmlDecorationTemplate
import org.readium.r2.navigator.html.HtmlDecorationTemplates
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator

/** The decoration group the reader's highlights are drawn in. */
internal const val HIGHLIGHTS = "highlights"

/** A highlight in one of the app's own styles, drawn the way the Foliate reader draws it. */
internal data class MarkStyle(val style: String, val color: String) : Decoration.Style {
    override fun describeContents() = 0
    override fun writeToParcel(dest: Parcel, flags: Int) { dest.writeString(style); dest.writeString(color) }
}

internal fun decoration(a: AnnotationEntity, at: Locator) = Decoration(a.localId.toString(), at, MarkStyle(a.style, a.color))

@OptIn(ExperimentalReadiumApi::class)
internal val MarkTemplates = HtmlDecorationTemplates.defaultTemplates().apply { // the defaults draw the sentence read aloud
    set(
        MarkStyle::class,
        HtmlDecorationTemplate(
            layout = HtmlDecorationTemplate.Layout.BOXES,
            width = HtmlDecorationTemplate.Width.WRAP,
            element = { d -> (d.style as MarkStyle).let { """<div style="${markCss(it.style, it.color)}"></div>""" } },
        ),
    )
}

/** Where the selection starts and ends, in characters of the page's text: what [TextSpan] counts. */
internal const val SELECTION_JS =
    "(() => { const s = getSelection(); if (!s || !s.rangeCount || s.isCollapsed) return null;" +
        " const r = s.getRangeAt(0), b = document.createRange(); b.selectNodeContents(document.body);" +
        " b.setEnd(r.startContainer, r.startOffset); const n = b.toString().length; return [n, n + r.toString().length] })()"

/** The two numbers [SELECTION_JS] answered with; null when nothing was selected. */
internal fun parseSelection(result: String?): Pair<Int, Int>? =
    result?.trim('[', ']')?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

private val HEX = Regex("#[0-9a-fA-F]{6}")

/** Inline CSS of one line's box. `!important`: Readium CSS clears every background in its dark theme. */
internal fun markCss(style: String, color: String): String {
    // The colour may come from the server and ends up in the page: only a real one gets through.
    val hex = (color.takeIf(HEX::matches) ?: HighlightColors.first()).drop(1)
    fun line(at: String) = "background: linear-gradient(#$hex, #$hex) $at / 100% 2px no-repeat !important"
    return when (style) {
        "underline" -> line("bottom")
        "strikethrough" -> line("center")
        "squiggly" -> "background: url(&quot;data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='8' height='5'%3E" +
            "%3Cpath d='M0 4L4 1L8 4' fill='none' stroke='%23$hex' stroke-width='1.5'/%3E%3C/svg%3E&quot;) bottom left repeat-x !important"
        else -> "background: #$hex !important; opacity: .3"
    }
}
