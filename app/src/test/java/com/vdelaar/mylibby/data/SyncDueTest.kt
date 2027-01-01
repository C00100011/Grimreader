package com.vdelaar.mylibby.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDueTest {
    private val now = 1_800_000_000_000L
    private fun due(minutesAgo: Int, ok: Boolean = true, postponed: Boolean = false) =
        syncDue(postponed, now - minutesAgo * 60_000L, ok, now)

    @Test fun `switching between apps does not synchronise every time`() {
        assertFalse(due(minutesAgo = 59))
        assertTrue(due(minutesAgo = 60))
    }

    @Test fun `a failed run is retried sooner`() {
        assertFalse(due(minutesAgo = 4, ok = false))
        assertTrue(due(minutesAgo = 5, ok = false))
    }

    @Test fun `a postponed run is always caught up`() = assertTrue(due(minutesAgo = 1, postponed = true))

    @Test fun `never synchronised, or a clock that was set back`() {
        assertTrue(syncDue(false, 0, true, now))
        assertTrue(due(minutesAgo = -10))
    }
}
