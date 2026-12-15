package com.vdelaar.mylibby

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vdelaar.mylibby.core.database.ReadingSessionEntity
import com.vdelaar.mylibby.data.RecapMode
import com.vdelaar.mylibby.notifications.Notifications
import com.vdelaar.mylibby.notifications.remindAboutRecap
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The weekly year-recap reminder, end to end: the settings, the sessions, the real notification manager. */
@RunWith(AndroidJUnit4::class)
class RecapNudgeInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val container get() = (context.applicationContext as MyLibbyApp).container
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    private fun count() = manager.activeNotifications.count { it.id == Notifications.RECAP_ID }

    /** Posting and cancelling go through the system server, so give the notification manager a moment to catch up. */
    private fun shown(expected: Int): Int {
        val deadline = System.currentTimeMillis() + 3_000
        while (count() != expected && System.currentTimeMillis() < deadline) Thread.sleep(50)
        return count()
    }

    private fun session(year: Int) {
        val start = LocalDateTime.of(year, 5, 3, 20, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runBlocking {
            container.db.sessions().insert(
                ReadingSessionEntity(
                    bookId = 9_000_000L + year, bookTitle = "Recap test $year", bookType = "EPUB", startTime = start, endTime = start + 1_800_000, durationSeconds = 1800,
                    startProgress = 0f, endProgress = 10f, startCfi = null, endCfi = null, bytesRead = 0, pagesTurned = 10, localDate = "$year-05-03", listening = false,
                )
            )
        }
    }

    private fun settings(mode: RecapMode = RecapMode.AUTO, opened: Int = 0) {
        runBlocking { container.settings.updateApp { it.copy(recapMode = mode, recapOpenedYear = opened) } }
        // The settings flow the worker reads follows the store a moment later.
        val deadline = System.currentTimeMillis() + 3_000
        while (container.settings.app.value.let { it.recapMode != mode || it.recapOpenedYear != opened } && System.currentTimeMillis() < deadline) Thread.sleep(20)
    }

    private fun remind(day: LocalDate) = runBlocking { remindAboutRecap(context, day) }

    @Before fun setUp() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        manager.cancel(Notifications.RECAP_ID); shown(0); session(2026); settings()
    }
    @After fun tearDown() { manager.cancel(Notifications.RECAP_ID); settings() }

    @Test fun reminds_in_december_until_opened() {
        assertTrue(remind(LocalDate.of(2026, 12, 15)))
        assertEquals(1, shown(1))
        manager.cancel(Notifications.RECAP_ID)
        settings(opened = 2026)
        assertFalse(remind(LocalDate.of(2026, 12, 22)))
        assertEquals(0, shown(0))
    }

    @Test fun keeps_reminding_in_january_for_the_year_before() {
        assertTrue(remind(LocalDate.of(2027, 1, 20)))
        assertEquals(1, shown(1))
    }

    @Test fun a_second_week_replaces_the_first_notification_instead_of_stacking() {
        assertTrue(remind(LocalDate.of(2026, 12, 7)))
        assertTrue(remind(LocalDate.of(2026, 12, 14)))
        assertEquals(1, shown(1))
    }

    @Test fun nothing_outside_december_and_january() {
        for (d in listOf(LocalDate.of(2026, 11, 30), LocalDate.of(2027, 2, 1), LocalDate.of(2026, 7, 4))) {
            assertFalse("$d", remind(d))
        }
        assertEquals(0, shown(0))
    }

    @Test fun nothing_when_the_recap_is_hidden() {
        settings(mode = RecapMode.OFF)
        assertFalse(remind(LocalDate.of(2026, 12, 15)))
        assertEquals(0, shown(0))
    }

    @Test fun nothing_when_there_was_no_reading_that_year() {
        // The only session is from 2026; a December 2031 recap looks back on 2031 and has nothing in it.
        assertFalse(remind(LocalDate.of(2031, 12, 15)))
        assertEquals(0, shown(0))
    }

    @Test fun opening_the_recap_screen_model_stops_the_reminder() {
        assertTrue(remind(LocalDate.of(2026, 12, 15)))
        // What the recap screen does when it opens.
        settings(opened = 2026)
        Notifications.cancelRecapNudge(context)
        assertEquals(0, shown(0))
        assertFalse(remind(LocalDate.of(2026, 12, 22)))
    }
}
