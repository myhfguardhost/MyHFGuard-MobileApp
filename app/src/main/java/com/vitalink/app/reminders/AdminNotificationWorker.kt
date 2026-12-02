package com.vitalink.app.reminders

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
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
    override suspend fun doWork(): Result =
        if (runCheck(applicationContext)) Result.success() else Result.retry()

    companion object {
        private const val PERIODIC_WORK = "admin_patient_messages"
        private const val IMMEDIATE_WORK = "admin_patient_messages_now"
        private const val PREFS = "admin_patient_messages_seen"
        /** Daily reminders the server creates by itself (not typed by the care team). */
        private val AUTOMATIC_TYPES = setOf("low_steps", "incomplete_vitals")
        /** The app already sends its own daily step reminder, so the server copy would be a duplicate. */
        private val APP_OWNED_TYPES = setOf("low_steps")
        // The alarm and the background job can run at the same moment.
        private val runLock = Mutex()

    /**
     * Shows new care-team messages. Called by the background job and directly
     * by the daily alarms. Returns false if it should be retried.
     */
    suspend fun runCheck(context: Context): Boolean = runLock.withLock {
        val auth = ReminderApiClient.open(context) ?: return@withLock true
        try {
            // One download serves both the shared bell and the pop-ups.
            val rows = NotificationCloudSync.sync(context) ?: return@withLock false
            rows.filter { it.cleared_at == null && it.read_at == null }
                .filterNot { it.notification_type in APP_OWNED_TYPES }
                // Each phone pops up its own app reminders at the right time.
                .filterNot(NotificationCloudSync::isAppReminder)
                .filter(NotificationCloudSync::isDue)
                .filterNot(::isStaleAutomaticReminder)
                .forEach { showOnce(context, auth.patientId, it) }
            true
        } catch (_: Exception) { false }
    }

    private fun isStaleAutomaticReminder(row: PatientNotification): Boolean {
        if (row.notification_type !in AUTOMATIC_TYPES) return false
        val day = row.notification_date?.take(10)
            ?: originalTime(row)?.atZone(MalaysiaDateTime.zoneId)?.toLocalDate()?.toString()
            ?: return false
        return day != MalaysiaDateTime.today().toString()
    }

    private fun originalTime(row: PatientNotification): Instant? = NotificationCloudSync.originalTime(row)

    private fun showOnce(context: Context, patientId: String, row: PatientNotification) {
        val identity = row.id.ifBlank { row.dedupe_key.orEmpty() }
        if (identity.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "$patientId|$identity"
        val title = row.title?.trim().takeUnless { it.isNullOrBlank() } ?: AppLanguage.text("Message from your care team", "Mesej daripada pasukan penjagaan anda", "来自护理团队的信息", "உங்கள் பராமரிப்புக் குழுவின் செய்தி")
        val message = row.message?.trim().takeUnless { it.isNullOrBlank() } ?: AppLanguage.text("You have a new message from your care team.", "Anda ada mesej baharu daripada pasukan penjagaan anda.", "您有一条来自护理团队的新信息。", "உங்கள் பராமரிப்புக் குழுவிடமிருந்து புதிய செய்தி உள்ளது.")
        val sentAt = originalTime(row) ?: Instant.now()
        // The bell gets this message from the shared sync, not from here.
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

        fun schedule(context: Context) {
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<AdminNotificationWorker>(15, TimeUnit.MINUTES).build())
        }
        fun checkNow(context: Context) {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AdminNotificationWorker>().build())
        }
    }
}
