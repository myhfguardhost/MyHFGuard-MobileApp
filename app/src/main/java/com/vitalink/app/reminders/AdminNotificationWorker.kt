package com.vitalink.app.reminders

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vitalink.app.data.model.PatientNotification
import com.vitalink.app.navigation.Route
import com.vitalink.app.util.AppLanguage
import com.vitalink.app.util.MalaysiaDateTime
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Fetches care-team messages; it does not re-enable medicine or input reminders. */
class AdminNotificationWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val auth = ReminderApiClient.open(context) ?: return Result.success()
        return try {
            val response = auth.api.getPatientNotifications("eq.${auth.patientId}")
            if (!response.isSuccessful) return Result.retry()
            response.body().orEmpty()
                .filterNot { it.notification_type in APP_OWNED_TYPES }
                .filter(::isDue)
                .filterNot(::isStaleAutomaticReminder)
                .forEach { showOnce(context, auth.patientId, it) }
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }

    private fun isDue(row: PatientNotification): Boolean {
        val scheduled = originalTime(row) ?: return true
        return !scheduled.isAfter(Instant.now())
    }

    /**
     * The server stores one automatic reminder per day. When the app was closed
     * for days, every old one used to appear at once with the same time, so a
     * reminder from an earlier day is no longer shown. Care-team messages are
     * always kept.
     */
    private fun isStaleAutomaticReminder(row: PatientNotification): Boolean {
        if (row.notification_type !in AUTOMATIC_TYPES) return false
        val day = row.notification_date?.take(10)
            ?: originalTime(row)?.atZone(MalaysiaDateTime.zoneId)?.toLocalDate()?.toString()
            ?: return false
        return day != MalaysiaDateTime.today().toString()
    }

    /** When the server meant the message to appear, so a late delivery still shows its real time. */
    private fun originalTime(row: PatientNotification): Instant? =
        (MalaysiaDateTime.parseTimestamp(row.scheduled_for) ?: MalaysiaDateTime.parseTimestamp(row.created_at))
            ?.atZone(MalaysiaDateTime.zoneId)?.toInstant()

    private fun showOnce(context: Context, patientId: String, row: PatientNotification) {
        val identity = row.id.ifBlank { row.dedupe_key.orEmpty() }
        if (identity.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "$patientId|$identity"
        val title = row.title?.trim().takeUnless { it.isNullOrBlank() } ?: AppLanguage.text("Message from your care team", "Mesej daripada pasukan penjagaan anda", "来自护理团队的信息", "உங்கள் பராமரிப்புக் குழுவின் செய்தி")
        val message = row.message?.trim().takeUnless { it.isNullOrBlank() } ?: AppLanguage.text("You have a new message from your care team.", "Anda ada mesej baharu daripada pasukan penjagaan anda.", "您有一条来自护理团队的新信息。", "உங்கள் பராமரிப்புக் குழுவிடமிருந்து புதிய செய்தி உள்ளது.")
        val sentAt = originalTime(row) ?: Instant.now()
        // History is independent of Android permission and previous tray delivery.
        // A separate marker backfills older deliveries once without restoring cleared history.
        val historyKey = "history|$key"
        if (!prefs.getBoolean(historyKey, false)) {
            NotificationHistoryStore.record(context, title, message, Route.Dashboard.path, sentAt)
            prefs.edit().putBoolean(historyKey, true).apply()
        }
        if (prefs.getBoolean(key, false)) return
        // Keep tray delivery pending until notification permission is available.
        if (!notificationsAllowed(context)) return

        val notificationId = ("admin|$patientId|$identity").hashCode()
        val channel = NotificationSoundChannels.ensureChannel(
            context,
            NotificationSoundChannels.Sound.LOG_ALL_DATA,
            AppLanguage.text("Care team messages", "Mesej pasukan penjagaan", "护理团队信息", "பராமரிப்புக் குழு செய்திகள்"),
            AppLanguage.text("Messages sent by your care team.", "Mesej yang dihantar oleh pasukan penjagaan anda.", "护理团队发送的信息。", "உங்கள் பராமரிப்புக் குழு அனுப்பிய செய்திகள்."),
            NotificationManager.IMPORTANCE_HIGH
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setWhen(sentAt.toEpochMilli()).setShowWhen(true)
            .setSound(NotificationSoundChannels.soundUri(context, NotificationSoundChannels.Sound.LOG_ALL_DATA))
            .setContentIntent(NotificationNavigation.pendingIntent(context, Route.Dashboard.path, notificationId))
            .setAutoCancel(true).build()
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
            prefs.edit().putBoolean(key, true).apply()
        } catch (_: SecurityException) { }
    }

    private fun notificationsAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val PERIODIC_WORK = "admin_patient_messages"
        private const val IMMEDIATE_WORK = "admin_patient_messages_now"
        private const val PREFS = "admin_patient_messages_seen"
        /** Daily reminders the server creates by itself (not typed by the care team). */
        private val AUTOMATIC_TYPES = setOf("low_steps", "incomplete_vitals")
        /** The app already sends its own daily step reminder, so the server copy would be a duplicate. */
        private val APP_OWNED_TYPES = setOf("low_steps")
        fun schedule(context: Context) {
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<AdminNotificationWorker>(15, TimeUnit.MINUTES).build())
        }
        fun checkNow(context: Context) {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AdminNotificationWorker>().build())
        }
    }
}
