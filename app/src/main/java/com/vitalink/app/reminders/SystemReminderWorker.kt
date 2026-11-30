package com.vitalink.app.reminders

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vitalink.app.data.model.Appointment
import com.vitalink.app.navigation.Route
import com.vitalink.app.util.AppLanguage
import com.vitalink.app.util.MalaysiaDateTime
import com.vitalink.app.util.MedicationTiming
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * Patient reminders shown in Android notifications and the in-app history.
 */
class SystemReminderWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!allowed(context)) return Result.success()
        val auth = ReminderApiClient.open(context) ?: return Result.success()
        return try {
            val now = MalaysiaDateTime.now()
            val today = now.toLocalDate().toString()
            val api = auth.api
            // Match the appointment page: entries can come from either table.
            val appointmentRows = runCatching {
                api.getAppointments("eq.${auth.patientId}").body().orEmpty()
            }.getOrDefault(emptyList())
            val reminderRows = runCatching {
                api.getReminders("eq.${auth.patientId}").body().orEmpty()
            }.getOrDefault(emptyList())
            val appointments = (appointmentRows + reminderRows
                .filter { it.type.equals("appointment", ignoreCase = true) }
                .filterNot { it.status?.lowercase() in setOf("cancelled", "canceled", "completed", "done") }
                .mapNotNull { row ->
                    val due = MalaysiaDateTime.parseTimestamp(row.due_ts) ?: return@mapNotNull null
                    Appointment(
                        id = row.id, patient_id = row.patient_id, title = row.title,
                        appointment_date = due.toLocalDate().toString(),
                        appointment_time = due.toLocalTime().toString(),
                        notes = row.notes, source = "reminders"
                    )
                }).distinctBy {
                    listOf(it.title.orEmpty().trim().lowercase(), it.appointment_date?.take(10), it.appointment_time?.take(5))
                }
            val weights = api.getWeightDay("eq.${auth.patientId}").body().orEmpty()
            val bp = api.getBpEvents("eq.${auth.patientId}").body().orEmpty()
            val symptoms = api.getSymptomLogs("eq.${auth.patientId}").body().orEmpty()
            val water = api.getWaterLogs("eq.${auth.patientId}").body().orEmpty()
            val steps = api.getStepsDay("eq.${auth.patientId}").body().orEmpty()
            val profile = api.getProfile("eq.${auth.patientId}").body().orEmpty().firstOrNull()

            // Medicines are not sent as phone notifications (client request).
            // Patients tick them in Today's Advice on the home page instead.

            if (now.hour >= 18) {
                if (weights.none { it.date == today }) postOnce(context, auth.patientId, "$today|weight", NotificationSoundChannels.Sound.WEIGHT, LocalizedNotificationText("Weight reminder", "Peringatan berat", "体重提醒", "எடை நினைவூட்டல்"), LocalizedNotificationText("Please record today's weight.", "Sila rekod berat hari ini.", "请记录今天的体重。", "இன்றைய உங்கள் எடையைப் பதிவு செய்யுங்கள்."), Route.SelfCheck.focus("weight"))
                if (bp.none { (it.reading_date ?: it.recorded_at?.take(10)) == today }) postOnce(context, auth.patientId, "$today|bp", NotificationSoundChannels.Sound.BLOOD_PRESSURE, LocalizedNotificationText("Blood pressure reminder", "Peringatan tekanan darah", "血压提醒", "இரத்த அழுத்த நினைவூட்டல்"), LocalizedNotificationText("Please record today's blood pressure.", "Sila rekod tekanan darah hari ini.", "请记录今天的血压。", "இன்றைய உங்கள் இரத்த அழுத்தத்தைப் பதிவு செய்யுங்கள்."), Route.SelfCheck.focus("bp"))
                if (symptoms.none { (it.date ?: it.logged_at?.take(10) ?: it.created_at?.take(10)) == today }) postOnce(context, auth.patientId, "$today|symptom", NotificationSoundChannels.Sound.SYMPTOM, LocalizedNotificationText("Symptom reminder", "Peringatan simptom", "症状提醒", "அறிகுறி நினைவூட்டல்"), LocalizedNotificationText("Please complete today's symptom check.", "Sila lengkapkan semakan simptom hari ini.", "请完成今天的症状检查。", "இன்றைய அறிகுறி சரிபார்ப்பை முடிக்கவும்."), Route.SelfCheck.focus("symptom"))
                val waterToday = water.firstOrNull { it.entry_date == today }
                if (waterToday?.water_intake_ml == null && waterToday?.water_ml == null) postOnce(context, auth.patientId, "$today|water", NotificationSoundChannels.Sound.WATER, LocalizedNotificationText("Water reminder", "Peringatan air", "饮水提醒", "தண்ணீர் நினைவூட்டல்"), LocalizedNotificationText("Please record today's water intake.", "Sila rekod pengambilan air hari ini.", "请记录今天的饮水量。", "இன்று குடித்த தண்ணீரின் அளவைப் பதிவு செய்யுங்கள்."), Route.WaterSalt.focus("water"))
                if (waterToday?.salt_score == null) postOnce(context, auth.patientId, "$today|salt", NotificationSoundChannels.Sound.SALT, LocalizedNotificationText("Salt reminder", "Peringatan garam", "盐分提醒", "உப்பு நினைவூட்டல்"), LocalizedNotificationText("Please record today's salt intake.", "Sila rekod pengambilan garam hari ini.", "请记录今天的盐分摄入量。", "இன்று உப்பு உட்கொள்ளலைப் பதிவு செய்யுங்கள்."), Route.WaterSalt.focus("salt"))
            }

            if (now.hour >= 17) {
                val todaySteps = steps.firstOrNull { it.date == today }?.steps_total ?: 0L
                val target = profile?.target_steps?.toLong() ?: 3000L
                if (todaySteps < target) postOnce(context, auth.patientId, "$today|steps", NotificationSoundChannels.Sound.STEPS, LocalizedNotificationText("Daily step reminder", "Peringatan langkah harian", "每日步数提醒", "தினசரி அடி நினைவூட்டல்"), LocalizedNotificationText("You have $todaySteps of $target steps today.", "Anda ada $todaySteps daripada $target langkah hari ini.", "您今天已走 $todaySteps / $target 步。", "இன்று நீங்கள் $target அடிகளில் $todaySteps அடிகள் நடந்துள்ளீர்கள்."), Route.Exercise.path)
            }
            appointments.forEach { appointment -> notifyAppointmentIfDue(context, auth.patientId, appointment, now) }
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }

    private fun notifyAppointmentIfDue(context: Context, patientId: String, item: Appointment, now: LocalDateTime) {
        val date = item.appointment_date?.take(10) ?: return
        val time = item.appointment_time?.take(5) ?: return
        val scheduled = runCatching { LocalDateTime.of(java.time.LocalDate.parse(date), LocalTime.parse(time)) }.getOrNull() ?: return
        val minutes = Duration.between(now, scheduled).toMinutes()
        val appointmentKey = "${item.title.orEmpty().trim().lowercase()}|$date|$time"
        when {
            minutes in 0..30 -> postOnce(context, patientId, "appointment_soon|$appointmentKey", NotificationSoundChannels.Sound.APPOINTMENT,
                LocalizedNotificationText("Appointment reminder", "Peringatan temu janji", "预约提醒", "சந்திப்பு நினைவூட்டல்"),
                LocalizedNotificationText(
                    "${item.title ?: "Appointment"} is in about $minutes minutes.",
                    "${item.title ?: "Temu janji"} dalam kira-kira $minutes minit lagi.",
                    "${item.title ?: "预约"}大约还有 $minutes 分钟。",
                    "${item.title ?: "சந்திப்பு"} சுமார் $minutes நிமிடங்களில் உள்ளது."
                ), Route.Medication.path)
            // A two-hour window makes the one-day reminder reliable with Android's
            // 15-minute background scheduling, while its key prevents duplicates.
            minutes in 1380..1500 -> postOnce(context, patientId, "appointment_day_before|$appointmentKey", NotificationSoundChannels.Sound.APPOINTMENT,
                LocalizedNotificationText("Appointment tomorrow", "Temu janji esok", "明天的预约", "நாளைய சந்திப்பு"),
                LocalizedNotificationText(
                    "${item.title ?: "Appointment"} is tomorrow at $time.",
                    "${item.title ?: "Temu janji"} esok pada pukul $time.",
                    "${item.title ?: "预约"}在明天 $time。",
                    "${item.title ?: "சந்திப்பு"} நாளை $time மணிக்கு."
                ), Route.Medication.path)
        }
    }

    private fun postOnce(context: Context, patientId: String, key: String, sound: NotificationSoundChannels.Sound, localizedTitle: LocalizedNotificationText, localizedMessage: LocalizedNotificationText, route: String) {
        val title = localizedTitle.resolve()
        val message = localizedMessage.resolve()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("$patientId|$key", false)) return
        val channel = NotificationSoundChannels.ensureChannel(context, sound, title, message, NotificationManager.IMPORTANCE_DEFAULT)
        val id = ("system|$patientId|$key").hashCode()
        context.getSystemService(NotificationManager::class.java).notify(id, NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message)).setSound(NotificationSoundChannels.soundUri(context, sound))
            .setContentIntent(NotificationNavigation.pendingIntent(context, route, id)).setAutoCancel(true).build())
        NotificationHistoryStore.record(context, localizedTitle, localizedMessage, route)
        prefs.edit().putBoolean("$patientId|$key", true).apply()
    }

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    companion object {
        private const val PREFS = "system_only_reminders"
        fun schedule(context: Context) = WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork("system_only_reminders", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<SystemReminderWorker>(15, TimeUnit.MINUTES).build())
        fun checkNow(context: Context) = WorkManager.getInstance(context.applicationContext).enqueueUniqueWork("system_only_reminders_now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SystemReminderWorker>().build())
    }
}
