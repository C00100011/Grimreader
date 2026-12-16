package com.vdelaar.mylibby.core

import com.vdelaar.mylibby.core.datastore.PageFlow
import com.vdelaar.mylibby.core.datastore.ReaderSettings
import com.vdelaar.mylibby.core.datastore.TapAction
import com.vdelaar.mylibby.core.datastore.tapAction
import com.vdelaar.mylibby.core.datastore.zoneAction
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.Assert.assertEquals

class TapZonesTest {
    private val s = ReaderSettings()

    @Test fun defaultsKeepTheOldBehaviour() {
        assertEquals(TapAction.PREV, s.tapAction(0.1f, 0.5f))
        assertEquals(TapAction.NEXT, s.tapAction(0.9f, 0.5f))
        assertEquals(TapAction.MENU, s.tapAction(0.5f, 0.5f))
        assertEquals(TapAction.MENU, s.tapAction(0.5f, 0.05f))
    }

    @Test fun zonesFollowTheGrid() {
        val custom = s.copy(tapZones = List(9) { TapAction.NONE }.toMutableList().also { it[0] = TapAction.BOOKMARK; it[8] = TapAction.SEARCH })
        assertEquals(TapAction.BOOKMARK, custom.tapAction(0.1f, 0.1f))
        assertEquals(TapAction.SEARCH, custom.tapAction(0.95f, 0.95f))
        assertEquals(TapAction.NONE, custom.tapAction(0.5f, 0.1f))
    }

    @Test fun theMiddleIsAlwaysTheMenu() {
        val custom = s.copy(tapZones = List(9) { TapAction.NONE })
        assertEquals(TapAction.MENU, custom.tapAction(0.5f, 0.5f))
        assertEquals(TapAction.MENU, custom.zoneAction(4))
    }

    @Test fun edgesOfThePageStayInsideTheGrid() {
        assertEquals(TapAction.NEXT, s.tapAction(1.0f, 1.0f))
        assertEquals(TapAction.PREV, s.tapAction(0.0f, 0.0f))
        assertEquals(TapAction.NEXT, s.tapAction(1.2f, 0.5f))
    }

    @Test fun switchedOffMeansEverythingIsTheMenu() {
        val off = s.copy(tapToTurn = false)
        assertEquals(TapAction.MENU, off.tapAction(0.1f, 0.5f))
        assertEquals(TapAction.MENU, off.tapAction(0.9f, 0.5f))
    }

    @Test fun scrollingPagesNeverTurnPages() {
        val scrolled = s.copy(flow = PageFlow.SCROLLED, tapZones = s.tapZones.toMutableList().also { it[0] = TapAction.BOOKMARK })
        assertEquals(TapAction.MENU, scrolled.tapAction(0.9f, 0.5f))
        assertEquals(TapAction.BOOKMARK, scrolled.tapAction(0.1f, 0.1f))
    }

    @Test fun aShortListFallsBackToTheDefaults() {
        val short = s.copy(tapZones = listOf(TapAction.NONE))
        assertEquals(TapAction.NONE, short.zoneAction(0))
        assertEquals(TapAction.NEXT, short.zoneAction(2))
    }

    @Test fun settingsSavedBeforeTheZonesExistedStillLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(ReaderSettings.serializer(), """{"tapToTurn":true}""")
        assertEquals(TapAction.NEXT, old.tapAction(0.9f, 0.5f))
        val round = json.decodeFromString(ReaderSettings.serializer(), Json { encodeDefaults = true }.encodeToString(ReaderSettings.serializer(), s.copy(tapZones = List(9) { TapAction.SEARCH })))
        assertEquals(TapAction.SEARCH, round.zoneAction(0))
    }
}
