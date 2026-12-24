package com.vdelaar.mylibby.ui.reader.readium.curl

import android.content.Context
import android.view.View
import android.webkit.WebView
import com.vdelaar.mylibby.core.datastore.PageTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.preferences.ReadingProgression
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import kotlin.coroutines.resume

/**
 * Turns the pages of an EPUB in Readium the way [mode] says, and reports where the reader is. [overlay] wraps
 * [container], the view the navigator lives in. Main thread only.
 */
@OptIn(ExperimentalReadiumApi::class)
internal class PageTurner(
    context: Context,
    private val container: View,
    private val scope: CoroutineScope,
    private val onLocator: (Locator) -> Unit,
) {
    val overlay = TurnOverlay(context, container, scope, ::jump, ::awaitPainted, { report() }, ::curlActive, { selecting })

    var mode = PageTurn.NONE
        set(value) {
            field = value
            repicture()
        }

    /** Text is being selected: a drag moves the selection, not the page. */
    var selecting = false

    private var navigator: EpubNavigatorFragment? = null
    private var columns = 0 // on screen; 0 = not known yet
    private var reported: Locator? = null
    private var repicturing: Job? = null

    /** Follows [nav] for as long as [navScope] lives. */
    fun attach(nav: EpubNavigatorFragment, navScope: CoroutineScope) {
        navigator = nav
        nav.currentLocator.onEach {
            // Mid-turn Readium is already on the next page, but the turn can still be cancelled: report() follows when it settles.
            if (!overlay.turning && report()) repicture()
        }.launchIn(navScope)
        nav.settings.onEach { repicture() }.launchIn(navScope)
    }

    fun detach() {
        overlay.abort()
        repicturing?.cancel()
        navigator = null
    }

    fun turn(forward: Boolean) {
        val nav = navigator ?: return
        if (overlay.turn(forward) != TurnResult.UNSUPPORTED) return
        val animated = mode != PageTurn.NONE && !nav.settings.value.scroll // Curl falls back to Slide
        if (forward) nav.goForward(animated) else nav.goBackward(animated)
    }

    /** The page on screen changed without a curl: redraws the curl's pictures once it has painted. */
    fun repicture() {
        if (overlay.turning) return // it redraws them itself when the turn settles
        overlay.invalidatePictures()
        repicturing?.cancel()
        if (mode != PageTurn.CURL) return
        repicturing = scope.launch {
            awaitFrame() // let the navigator lay out and queue its own scripts first
            columns = parseColumns(navigator?.evaluateJavascript(COLUMNS_JS))
            if (!curlActive()) return@launch
            withTimeoutOrNull(PAINT_TIMEOUT_MS) { awaitPainted() }
            overlay.refreshPictures()
        }
    }

    /** Passes on the current place; false when it was the last one passed on. */
    private fun report(): Boolean {
        val now = navigator?.currentLocator?.value ?: return false
        if (now == reported) return false
        reported = now
        onLocator(now)
        return true
    }

    private fun curlActive(): Boolean {
        if (mode != PageTurn.CURL) return false
        val s = navigator?.settings?.value ?: return false
        return curlSupported(s.scroll, s.readingProgression == ReadingProgression.RTL, s.verticalText, columns)
    }

    /** The curl's jump: an instant turn, done once Readium reports the new place. False at the book's edge. */
    private suspend fun jump(forward: Boolean): Boolean {
        val nav = navigator ?: return false
        val before = nav.currentLocator.value
        if (!(if (forward) nav.goForward(false) else nav.goBackward(false))) return false
        withTimeoutOrNull(PAINT_TIMEOUT_MS) { nav.currentLocator.first { it != before } }
        return true
    }

    /** Returns once the visible WebView has drawn its latest content and a frame has followed. */
    private suspend fun awaitPainted() {
        val web = visibleWebView(container) ?: return
        suspendCancellableCoroutine { done ->
            web.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (done.isActive) done.resume(Unit)
                }
            })
        }
        awaitFrame()
    }

    private companion object {
        const val PAINT_TIMEOUT_MS = 1500L

        // Columns on screen. Readium CSS may leave column-count auto and lay out by column-width: then the count is
        // CSS multicol's own, max(1, floor((width + gap) / (column-width + gap))); no column-width means one column.
        const val COLUMNS_JS =
            "(() => { const cs = getComputedStyle(document.documentElement);" +
                " if (cs.columnCount !== 'auto') return cs.columnCount;" +
                " const w = parseFloat(cs.columnWidth), g = parseFloat(cs.columnGap) || 0;" +
                " return String(w > 0 ? Math.max(1, Math.floor((innerWidth + g) / (w + g))) : 1) })()"
    }
}

/** Whether a page curl fits the layout: paginated, left to right, horizontal, one column ([columns] 0 = not known yet). */
internal fun curlSupported(scroll: Boolean, rtl: Boolean, verticalText: Boolean, columns: Int): Boolean =
    !scroll && !rtl && !verticalText && columns == 1

/** The column count [PageTurner]'s script returned (a JSON string from the WebView); 0 when unknown. */
internal fun parseColumns(result: String?): Int = result?.trim('"')?.toIntOrNull() ?: 0
