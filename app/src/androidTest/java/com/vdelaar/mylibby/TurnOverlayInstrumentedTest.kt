package com.vdelaar.mylibby

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vdelaar.mylibby.ui.reader.readium.curl.TurnOverlay
import com.vdelaar.mylibby.ui.reader.readium.curl.TurnResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The curl on a real screen: it needs a TextureView with its GL thread, which no JVM test has. */
@RunWith(AndroidJUnit4::class)
class TurnOverlayInstrumentedTest {
    /** Takes its time to draw, like a page of a real book: the GL thread can then finish a frame while the UI thread is still drawing. */
    private class SlowView(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            SystemClock.sleep(12)
            invalidate()
        }
    }

    @Test fun everyTurnCurlsWhenThePageIsSlowToDraw() = assertEveryTurnCurls("<div style='height:50vh;background:navy'>two</div>")

    /** A chapter's last page often holds one short line. */
    @Test fun everyTurnCurlsWhenAPageIsAlmostEmpty() = assertEveryTurnCurls("<div style='padding:1vh 7vw'>“No.”</div>")

    private fun assertEveryTurnCurls(secondPage: String) {
        val scope = MainScope()
        var settled = CompletableDeferred<Boolean>()
        lateinit var overlay: TurnOverlay
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                WebView.enableSlowWholeDocumentDraw()
                val web = WebView(activity)
                web.loadDataWithBaseURL(null, PAGES + secondPage, "text/html", "utf-8", null)
                overlay = TurnOverlay(
                    activity, FrameLayout(activity).apply { addView(web) }, scope,
                    jump = { forward -> web.scrollBy(if (forward) web.width else -web.width, 0); true },
                    awaitPainted = {},
                    onSettled = { settled.complete(it) },
                    curlActive = { true },
                    selecting = { false },
                )
                activity.setContentView(FrameLayout(activity).apply { addView(overlay); addView(SlowView(activity)) })
            }
            runBlocking {
                try {
                    delay(2000)
                    withContext(Dispatchers.Main) { overlay.refreshPictures() }
                    val plain = (0 until TURNS).filter { i ->
                        delay(300)
                        settled = CompletableDeferred()
                        withContext(Dispatchers.Main) { assertEquals(TurnResult.STARTED, overlay.turn(forward = i % 2 == 0)) }
                        // The curl view shows only once its first frame is up; a turn without a curl never shows it.
                        var curled = false
                        withTimeout(5000) {
                            while (!settled.isCompleted) {
                                curled = curled || withContext(Dispatchers.Main) { overlay.getChildAt(1).alpha == 1f }
                                delay(10)
                            }
                        }
                        assertTrue(settled.await())
                        !curled
                    }
                    assertEquals("turns without a curl", emptyList<Int>(), plain)
                } finally {
                    // SlowView keeps the main thread busy, and closing the activity waits for it to be idle.
                    withContext(Dispatchers.Main) { (overlay.parent as ViewGroup).removeAllViews() }
                }
            }
        }
        scope.cancel()
    }

    private companion object {
        const val TURNS = 16
        const val PAGES = "<body style='margin:0;height:100vh;column-width:100vw;column-gap:0'>" +
            "<div style='height:50vh;background:teal;break-after:column'>one</div>"
    }
}
