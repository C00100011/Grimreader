package com.vdelaar.mylibby.ui

import com.vdelaar.mylibby.ui.reader.readium.curl.TurnSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One page turn under the curl: when Readium jumps, when the cover goes away, and that every turn ends exactly once. */
@OptIn(ExperimentalCoroutinesApi::class)
class TurnSessionTest {
    private class Rig(
        scope: TestScope,
        jumpResult: Boolean = true,
        jumpFn: suspend (Boolean) -> Boolean = { jumpResult },
        paint: suspend () -> Unit = {},
    ) {
        val log = mutableListOf<String>()
        val session =
            TurnSession(
                scope = scope,
                jump = { fwd ->
                    log += "jump:${if (fwd) "fwd" else "back"}"
                    jumpFn(fwd)
                },
                awaitPainted = {
                    paint()
                    log += "painted"
                },
                onCover = { log += "cover:$it" },
                onSettled = { log += "settled:$it" },
            )

        fun start(
            jumpNow: Boolean,
            hasPicture: Boolean = true,
        ) = session.start(true, jumpNow, hasPicture) { log += "ready" }
    }

    @Test fun `automatic turn jumps at once and uncovers after curl and paint`() {
        runTest {
            val r = Rig(this)
            assertTrue(r.start(jumpNow = true))
            runCurrent()
            assertEquals(listOf("cover:true", "ready", "jump:fwd", "painted"), r.log)
            assertTrue(r.session.busy)
            r.session.curlFinished(true)
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `curl finishing before paint keeps the cover until paint`() {
        runTest {
            val gate = CompletableDeferred<Unit>()
            val r = Rig(this, paint = { gate.await() })
            r.start(jumpNow = true)
            runCurrent()
            r.session.curlFinished(true)
            assertFalse(r.log.contains("cover:false"))
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
        }
    }

    @Test fun `drag jumps only after passing the middle`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            runCurrent()
            assertTrue(r.log.none { it.startsWith("jump") })
            r.session.passedMiddle(true)
            runCurrent()
            assertEquals(1, r.log.count { it == "jump:fwd" })
            r.session.passedMiddle(true)
            runCurrent()
            assertEquals(1, r.log.count { it == "jump:fwd" })
            r.session.curlFinished(true)
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
        }
    }

    @Test fun `drag back before the middle jumps back`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            r.session.passedMiddle(true)
            runCurrent()
            r.session.passedMiddle(false)
            runCurrent()
            assertEquals(listOf("jump:fwd", "jump:back"), r.log.filter { it.startsWith("jump") })
            r.session.curlFinished(false)
            assertEquals(listOf("cover:false", "settled:false"), r.log.takeLast(2))
        }
    }

    @Test fun `completed drag that never passed the middle still jumps`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            r.session.curlFinished(true)
            runCurrent()
            assertEquals(listOf("jump:fwd", "painted", "cover:false", "settled:true"), r.log.takeLast(4))
        }
    }

    @Test fun `cancelled turn after a jump jumps back, waits for paint, then uncovers`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = true)
            runCurrent()
            r.session.curlFinished(false)
            assertFalse(r.log.contains("cover:false"))
            runCurrent()
            assertEquals(listOf("jump:back", "painted", "cover:false", "settled:false"), r.log.takeLast(4))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `cancelled drag that never jumped just uncovers`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            r.session.curlFinished(false)
            assertEquals(listOf("cover:true", "ready", "cover:false", "settled:false"), r.log)
        }
    }

    @Test fun `missing picture jumps first, then covers and readies after paint`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false, hasPicture = false)
            runCurrent()
            assertEquals(listOf("jump:fwd", "painted", "cover:true", "ready"), r.log)
            r.session.curlFinished(true)
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
        }
    }

    @Test fun `no neighbour at the books edge means nothing happens`() {
        runTest {
            val r = Rig(this, jumpResult = false)
            assertTrue(r.start(jumpNow = true, hasPicture = false))
            runCurrent()
            assertEquals(listOf("jump:fwd", "settled:false"), r.log)
            assertFalse(r.session.busy)
        }
    }

    @Test fun `second turn while busy is ignored`() {
        runTest {
            val r = Rig(this)
            assertTrue(r.start(jumpNow = true))
            assertFalse(r.start(jumpNow = true))
            r.session.abort()
        }
    }

    @Test fun `paint never arrives means curl removed after timeout`() {
        runTest {
            val r = Rig(this, paint = { awaitCancellation() })
            r.start(jumpNow = true)
            runCurrent()
            r.session.curlFinished(true)
            advanceTimeBy(1499)
            assertFalse(r.log.contains("cover:false"))
            advanceTimeBy(2)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `abort removes the curl and keeps the navigator page`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            r.session.abort()
            assertEquals(listOf("cover:true", "ready", "cover:false", "settled:false"), r.log)
            r.session.passedMiddle(true)
            runCurrent()
            assertTrue(r.log.none { it.startsWith("jump") })
            assertFalse(r.session.busy)
        }
    }

    @Test fun `abort after the jump reports the reader on the new page`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = true)
            runCurrent()
            r.session.abort()
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `abort during forth and back toggling leaves no late jump`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            r.session.passedMiddle(true)
            r.session.passedMiddle(false)
            r.session.abort()
            runCurrent()
            assertTrue(r.log.none { it.startsWith("jump") })
            assertEquals(listOf("cover:false", "settled:false"), r.log.takeLast(2))
        }
    }

    @Test fun `abort while the forth jump is in flight cancels it`() {
        runTest {
            val r = Rig(this, jumpFn = { awaitCancellation() })
            r.start(jumpNow = true)
            runCurrent()
            r.session.abort()
            runCurrent()
            assertEquals(listOf("cover:false", "settled:false"), r.log.takeLast(2))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `forth, back, forth ends completed on the new page`() {
        runTest {
            val r = Rig(this)
            r.start(jumpNow = false)
            r.session.passedMiddle(true)
            r.session.passedMiddle(false)
            r.session.passedMiddle(true)
            runCurrent()
            r.session.curlFinished(true)
            assertEquals(listOf("jump:fwd", "jump:back", "jump:fwd"), r.log.filter { it.startsWith("jump") })
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
        }
    }

    @Test fun `failed jump back settles on the new page`() {
        runTest {
            val r = Rig(this, jumpFn = { fwd -> fwd })
            r.start(jumpNow = true)
            runCurrent()
            r.session.curlFinished(false)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `hung jump ends the turn after the timeout`() {
        runTest {
            val r = Rig(this, jumpFn = { awaitCancellation() })
            r.start(jumpNow = true)
            runCurrent()
            advanceTimeBy(1499)
            assertTrue(r.session.busy)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(listOf("cover:true", "ready", "jump:fwd", "cover:false", "settled:false"), r.log)
            assertFalse(r.session.busy)
            r.session.curlFinished(true)
            assertEquals(1, r.log.count { it.startsWith("settled") })
        }
    }

    @Test fun `throwing jump ends the turn once`() {
        runTest {
            val r = Rig(this, jumpFn = { error("boom") })
            r.start(jumpNow = true)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:false"), r.log.takeLast(2))
            assertFalse(r.session.busy)
            r.session.curlFinished(true)
            assertEquals(1, r.log.count { it.startsWith("settled") })
        }
    }

    @Test fun `throwing awaitPainted ends the turn once`() {
        runTest {
            val r = Rig(this, paint = { error("boom") })
            r.start(jumpNow = true)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:true"), r.log.takeLast(2))
            assertFalse(r.session.busy)
        }
    }

    @Test fun `foreign CancellationException from jump ends the turn once`() {
        runTest {
            val r = Rig(this, jumpFn = { throw CancellationException() })
            r.start(jumpNow = true)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:false"), r.log.takeLast(2))
            assertFalse(r.session.busy)
            assertEquals(1, r.log.count { it.startsWith("settled") })
        }
    }

    @Test fun `TimeoutCancellationException from an inner withTimeout ends the turn once`() {
        runTest {
            val r = Rig(this, jumpFn = { withTimeout(10) { awaitCancellation() } })
            r.start(jumpNow = true)
            runCurrent()
            advanceTimeBy(11)
            runCurrent()
            assertEquals(listOf("cover:false", "settled:false"), r.log.takeLast(2))
            assertFalse(r.session.busy)
            assertEquals(1, r.log.count { it.startsWith("settled") })
        }
    }
}
