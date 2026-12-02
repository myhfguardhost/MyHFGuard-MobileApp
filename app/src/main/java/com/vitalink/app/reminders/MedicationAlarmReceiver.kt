package com.vitalink.app.reminders
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.TimeZone
class MedicationAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        // Run the reminder checks right here while the alarm keeps the phone
        // awake. Handing them to the background job let Android delay them until
        // the app was next opened, so 5pm/6pm reminders appeared late.
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val done = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                    val reminders = SystemReminderWorker.runChecks(appContext)
                    val messages = AdminNotificationWorker.runCheck(appContext)
                    reminders to messages
                }
                // No network or too slow: let the background job try again later.
                if (done?.first != true) SystemReminderWorker.checkNow(appContext)
                if (done?.second != true) AdminNotificationWorker.checkNow(appContext)
            } catch (_: Exception) {
                SystemReminderWorker.checkNow(appContext)
                AdminNotificationWorker.checkNow(appContext)
            } finally {
                schedule(appContext)
                pending.finish()
            }
        }
    }
    companion object {
        private const val ACTION = "com.vitalink.app.MEDICATION_ALARM"
        // A receiver may run for about 30 seconds after goAsync().
        private const val CHECK_TIMEOUT_MS = 25_000L
        private const val NOON_ID = 5101
        private const val NIGHT_ID = 5102
        private const val STEPS_ID = 5103
        private const val DAILY_LOG_ID = 5104

        /**
         * Daily alarms that wake the app at each reminder time, even when it is
         * closed: 5pm steps, 6pm weight/BP/symptom/water/salt, and 12pm/9pm to fetch
         * care-team messages. Medicines are not notified; they are ticked in
         * Today's Advice. The reminder check itself decides what is still missing.
         */
        fun schedule(context: Context) {
            val manager = context.getSystemService(AlarmManager::class.java) ?: return
            scheduleOne(context, manager, NOON_ID, 12)
            scheduleOne(context, manager, STEPS_ID, 17)
            scheduleOne(context, manager, DAILY_LOG_ID, 18)
            scheduleOne(context, manager, NIGHT_ID, 21)
        }

        private fun scheduleOne(context: Context, manager: AlarmManager, requestCode: Int, hour: Int) {
            val zone = TimeZone.getTimeZone("Asia/Kuala_Lumpur")
            val now = Calendar.getInstance(zone)
            val next = Calendar.getInstance(zone).apply {
                timeInMillis = now.timeInMillis
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (!after(now)) add(Calendar.DATE, 1)
            }
            val intent = Intent(context, MedicationAlarmReceiver::class.java).apply { action = ACTION }
            val pending = PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
                // Exact alarms are a special app access on Android 12+. The
                // inexact idle-safe fallback still wakes the app when exact
                // alarm access has not yet been granted.
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.timeInMillis, pending)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.timeInMillis, pending)
                }.onFailure {
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.timeInMillis, pending)
                }
            } else {
                manager.setExact(AlarmManager.RTC_WAKEUP, next.timeInMillis, pending)
            }
        }

        private const val APPOINTMENT_ACTION = "com.vitalink.app.APPOINTMENT_ALARM"

        /**
         * One-off alarm, used one day and 30 minutes before an appointment. When
         * it rings, the same reminder check runs and posts the appointment notice.
         */
        fun scheduleAt(context: Context, key: String, at: java.time.LocalDateTime) {
            val manager = context.getSystemService(AlarmManager::class.java) ?: return
            val millis = at.atZone(java.time.ZoneId.of("Asia/Kuala_Lumpur")).toInstant().toEpochMilli()
            if (millis <= System.currentTimeMillis()) return
            val intent = Intent(context, MedicationAlarmReceiver::class.java).apply {
                action = APPOINTMENT_ACTION
                // Different appointments need different alarms.
                data = android.net.Uri.parse("myhfguard://appointment/" + android.net.Uri.encode(key))
            }
            val pending = PendingIntent.getBroadcast(context, key.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending) }
                    .onFailure { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pending) }
            } else {
                manager.setExact(AlarmManager.RTC_WAKEUP, millis, pending)
            }
        }

        fun cancel(context: Context) {
            listOf(NOON_ID, NIGHT_ID, STEPS_ID, DAILY_LOG_ID).forEach { id ->
                val intent = Intent(context, MedicationAlarmReceiver::class.java).apply { action = ACTION }
                PendingIntent.getBroadcast(context,id,intent,PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let { context.getSystemService(AlarmManager::class.java).cancel(it); it.cancel() }
            }
        }
    }
}
