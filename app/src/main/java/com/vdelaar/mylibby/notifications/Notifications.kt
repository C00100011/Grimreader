package com.vdelaar.mylibby.notifications

import android.Manifest
import com.vdelaar.mylibby.core.str
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vdelaar.mylibby.MainActivity
import com.vdelaar.mylibby.MyLibbyApp
import com.vdelaar.mylibby.R
import com.vdelaar.mylibby.core.datastore.GoalSettings
import com.vdelaar.mylibby.core.datastore.GoalType
import com.vdelaar.mylibby.data.StreakCalculator
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

object Notifications {
    const val CHANNEL_DOWNLOADS = "downloads"
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_RECAP = "recap"
    const val EXTRA_RECAP_YEAR = "recapYear"
    const val RECAP_ID = 4243
    private const val REMINDER_ID = 4242

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, context.getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.channel_downloads_d)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDERS, context.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.channel_reminders_d)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECAP, context.getString(R.string.channel_recap), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.channel_recap_d)
            }
        )
    }

    /** A dictionary being downloaded and read in; [fraction] is null while that is not known. [cancel] stops the work. */
    fun dictionaryProgress(context: Context, label: String, fraction: Float?, preparing: Boolean, cancel: PendingIntent): Notification =
        NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_book)
            .setContentTitle(label)
            .setContentText(context.getString(if (preparing) R.string.dict_preparing else R.string.dict_downloading))
            .setContentIntent(openApp(context))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .addAction(0, context.getString(R.string.action_cancel), cancel)
            .build()

    /** The end of a dictionary install: "ready", or why it did not work. Shown only when notifications are allowed. */
    fun dictionaryFinished(context: Context, id: Int, label: String, error: String?) {
        val n = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_stat_book)
            .setContentTitle(context.getString(if (error == null) R.string.dict_notif_done_title else R.string.dict_notif_failed_title))
            .setContentText(if (error == null) context.getString(R.string.dict_notif_done_text, label) else "$label: $error")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationManagerCompat.from(context).notify(id, n)
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 2,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun canNotify(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** "A surprise is waiting": opens the year recap of [year] straight away. */
    fun showRecapNudge(context: Context, year: Int, variant: Int) {
        if (!canNotify(context)) return
        val title = context.getString(if (variant % 2 == 0) R.string.recap_nudge_title_a else R.string.recap_nudge_title_b)
        val text = context.getString(if (variant % 2 == 0) R.string.recap_nudge_text_a else R.string.recap_nudge_text_b)
        val intent = PendingIntent.getActivity(
            context, 3,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra(EXTRA_RECAP_YEAR, year),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_RECAP)
            .setSmallIcon(R.drawable.ic_stat_book)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationManagerCompat.from(context).notify(RECAP_ID, n)
    }

    fun cancelRecapNudge(context: Context) = NotificationManagerCompat.from(context).cancel(RECAP_ID)

    fun showReminder(context: Context, streak: Int, remaining: Long, goal: GoalSettings) {
        if (!canNotify(context)) return
        val unit = str(if (goal.type == GoalType.MINUTES) R.string.unit_min else R.string.unit_pages)
        val title = if (streak > 0) str(R.string.reminder_keep_streak, streak) else str(R.string.reminder_break)
        val text = str(R.string.reminder_text, remaining.toInt(), unit)
        val intent = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_stat_book)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationManagerCompat.from(context).notify(REMINDER_ID, n)
    }
}

object ReminderScheduler {
    private const val WORK = "reading-reminder"

    /** Daily check at the configured time; only notifies if the goal isn't met yet. */
    fun schedule(context: Context, goal: GoalSettings) {
        val wm = WorkManager.getInstance(context)
        if (!goal.reminderEnabled) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(goal.reminderHour, goal.reminderMinute)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val delay = Duration.between(now, next).toMinutes()
        val request = PeriodicWorkRequestBuilder<ReminderWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(delay, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as MyLibbyApp).container
        val goal = c.settings.goal.value
        if (!goal.reminderEnabled) return Result.success()
        val info = StreakCalculator.compute(c.db.sessions().dayTotals(), goal, LocalDate.now())
        if (!info.todayMet) {
            Notifications.showReminder(applicationContext, info.current, (goal.dailyTarget - info.todayValue).coerceAtLeast(1), goal)
        }
        return Result.success()
    }
}

/** Once a week, from December through January, nudges the reader who has not opened their year recap yet. */
object RecapNudgeScheduler {
    private const val WORK = "recap-nudge"
    private const val HOUR = 11

    fun schedule(context: Context) {
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(HOUR, 0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val request = PeriodicWorkRequestBuilder<RecapNudgeWorker>(7, TimeUnit.DAYS)
            .setInitialDelay(Duration.between(now, next).toMinutes(), TimeUnit.MINUTES)
            .build()
        // Keep the running schedule: re-enqueueing at every launch would push the first run back each time.
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

class RecapNudgeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        remindAboutRecap(applicationContext, LocalDate.now())
        return Result.success()
    }
}

/** Posts the "your recap is waiting" reminder when it is due on [today] (see [com.vdelaar.mylibby.data.RecapNudge]); true when it did. */
suspend fun remindAboutRecap(context: Context, today: LocalDate): Boolean {
    val c = (context.applicationContext as MyLibbyApp).container
    val app = c.settings.app.value
    val season = com.vdelaar.mylibby.data.RecapSeason.yearFor(today) ?: return false
    val year = com.vdelaar.mylibby.data.RecapNudge.yearToRemind(today, app.recapMode, app.recapOpenedYear, !c.stats.yearRecap(season).isEmpty) ?: return false
    if (!Notifications.canNotify(context)) return false
    Notifications.showRecapNudge(context, year, com.vdelaar.mylibby.data.RecapNudge.variantFor(today))
    return true
}
