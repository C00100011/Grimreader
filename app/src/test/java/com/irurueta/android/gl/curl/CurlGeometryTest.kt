package com.irurueta.android.gl.curl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sign

class CurlGeometryTest {
    private val left = -1f
    private val right = 1f

    @Test fun `forward fold is halfway between edge and finger`() {
        assertEquals(0.4f, CurlGeometry.fold(-0.2f, 0f, 1f, 0f, 0.0, left).x, 1e-4f)
    }

    @Test fun `backward fold mirrors forward`() {
        assertEquals(0.6f, CurlGeometry.fold(0.2f, 0f, right, 0f, 0.0, left).x, 1e-4f)
    }

    @Test fun `fold leans with a diagonal drag`() {
        val fold = CurlGeometry.fold(0f, -0.6f, 1f, -0.8f, 0.3, left)
        assertNotEquals(0f, fold.dirY, 0f)
        assertEquals((-0.6f - -0.8f).sign, fold.dirY.sign)
    }

    @Test fun `radius never pushes the cylinder past the left edge`() {
        for (x in listOf(-0.95f, -0.8f, -0.5f, 0.5f, 0.9f)) {
            val fold = CurlGeometry.fold(x, 0f, 1f, 0f, 0.5, left)
            assertTrue(fold.radius <= (fold.x - left).toDouble())
        }
    }

    @Test fun `release past the middle completes forward, before it cancels`() {
        assertTrue(CurlGeometry.release(-0.1f, true, left, right).completed)
        assertFalse(CurlGeometry.release(0.1f, true, left, right).completed)
        assertEquals(-3f, CurlGeometry.release(-0.1f, true, left, right).targetX, 0f)
        assertEquals(right, CurlGeometry.release(0.1f, true, left, right).targetX, 0f)
    }

    @Test fun `release past the middle completes backward, before it cancels`() {
        assertTrue(CurlGeometry.release(0.1f, false, left, right).completed)
        assertFalse(CurlGeometry.release(-0.1f, false, left, right).completed)
        assertEquals(right, CurlGeometry.release(0.1f, false, left, right).targetX, 0f)
        assertEquals(-3f, CurlGeometry.release(-0.1f, false, left, right).targetX, 0f)
    }

    @Test fun `complete target puts the fold on the left edge`() {
        val target = CurlGeometry.release(-0.5f, true, left, right).targetX
        assertEquals(left, CurlGeometry.fold(target, 0.2f, 1f, 0.2f, 0.3, left).x, 1e-3f)
    }

    @Test fun `finishProgress starts at 0 and ends at 1`() {
        assertEquals(0f, CurlGeometry.finishProgress(0, 150), 0f)
        assertEquals(1f, CurlGeometry.finishProgress(150_000_000, 150), 0f)
    }

    @Test fun `finishProgress is halfway at half the duration`() {
        assertEquals(0.5f, CurlGeometry.finishProgress(75_000_000, 150), 1e-4f)
    }

    @Test fun `finishProgress is monotonic`() {
        val values = (0..10).map { CurlGeometry.finishProgress(it * 15_000_000L, 150) }
        values.zipWithNext().forEach { (a, b) -> assertTrue(b >= a) }
    }

    @Test fun `finishProgress with no duration is complete`() {
        assertEquals(1f, CurlGeometry.finishProgress(5, 0), 0f)
    }

    @Test fun `finishProgress clamps past the end`() {
        assertEquals(1f, CurlGeometry.finishProgress(300_000_000, 150), 0f)
    }

    // A phone page in view pixels: anchor on the right edge low down, the arc peaks higher up.
    private val w = 1080f
    private val ax = w
    private val ay = 2112f
    private val endX = -w
    private val peakY = 1728f

    private fun point(e: Float) = CurlGeometry.autoTurnPoint(e, ax, ay, endX, peakY)

    @Test fun `autoTurnPoint starts a small diagonal step off the anchor`() {
        val (x, y) = point(0f)
        assertEquals(ax + (endX - ax) * CurlGeometry.AUTO_TURN_START, x, 1e-3f)
        assertTrue(x < ax)
        assertTrue(y < ay)
    }

    @Test fun `autoTurnPoint ends on the completed position, level with the anchor`() {
        assertEquals(endX to ay, point(1f))
    }

    @Test fun `autoTurnPoint x is monotonic`() {
        val xs = (0..100).map { point(it / 100f).first }
        xs.zipWithNext().forEach { (a, b) -> assertTrue(b < a) }
    }

    @Test fun `autoTurnPoint early frames drag diagonally, not horizontally`() {
        // The fold is perpendicular to anchor -> finger: a horizontal drag is a full-height fold.
        for (i in 0..10) {
            val (x, y) = point(i / 100f)
            val slope = abs(y - ay) / abs(x - ax)
            assertTrue("steeper than 20 degrees", slope > 0.36f)
        }
    }
}
