package com.vitalink.app.reminders

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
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
import com.vitalink.app.util.MedicationChecklist
import com.vitalink.app.util.MedicationChecklistStore
import com.vitalink.app.util.AppLanguageCode
import com.vitalink.app.util.MedicationTimeWords
import com.vitalink.app.util.MedicationTiming
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/**
 * Patient reminders shown in Android notifications and the in-app history.
 */
class SystemReminderWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result =
        if (runChecks(applicationContext)) Result.success() else Result.retry()

    companion object {
        private const val PREFS = "system_only_reminders"
        private const val MEDICINE_TYPE = "app_medicine"
        // The alarm and the background job can run at the same moment; one at a
        // time stops the same reminder from being posted twice.
        private val runLock = Mutex()

    /**
     * Posts every reminder that is due and not yet shown today. Called by the
     * background job and directly by the 5pm/6pm/9pm alarm, so reminders appear
     * on time even while the phone is asleep. Returns false if it should be retried.
     */
    suspend fun runChecks(context: Context): Boolean = runLock.withLock {
        if (!allowed(context)) return@withLock true
        val auth = ReminderApiClient.open(context) ?: return@withLock true
        try {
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

            // Medicines stay in Today's Advice for ticking; a notification at
            // 12pm / 9pm reminds the patient while doses there are still unticked.
            notifyMedicinesIfDue(context, auth.patientId, api, profile?.current_medication, now)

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
            appointments.forEach { appointment ->
                notifyAppointmentIfDue(context, auth.patientId, appointment, now)
                scheduleAppointmentAlarms(context, appointment, now)
            }
            true
        } catch (_: Exception) { false }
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
                ), Route.Medication.path, "app_appointment")
            // A two-hour window makes the one-day reminder reliable with Android's
            // 15-minute background scheduling, while its key prevents duplicates.
            minutes in 1380..1500 -> postOnce(context, patientId, "appointment_day_before|$appointmentKey", NotificationSoundChannels.Sound.APPOINTMENT,
                LocalizedNotificationText("Appointment tomorrow", "Temu janji esok", "明天的预约", "நாளைய சந்திப்பு"),
                LocalizedNotificationText(
                    "${item.title ?: "Appointment"} is tomorrow at $time.",
                    "${item.title ?: "Temu janji"} esok pada pukul $time.",
                    "${item.title ?: "预约"}在明天 $time。",
                    "${item.title ?: "சந்திப்பு"} நாளை $time மணிக்கு."
                ), Route.Medication.path, "app_appointment")
        }
    }

    /**
     * Exact alarms one day and 30 minutes before each appointment, so its
     * reminder appears on time even when the app is closed and the phone asleep.
     */
    private fun scheduleAppointmentAlarms(context: Context, item: Appointment, now: LocalDateTime) {
        val date = item.appointment_date?.take(10) ?: return
        val time = item.appointment_time?.take(5) ?: return
        val scheduled = runCatching { LocalDateTime.of(java.time.LocalDate.parse(date), LocalTime.parse(time)) }.getOrNull() ?: return
        if (scheduled.isBefore(now) || scheduled.isAfter(now.plusDays(60))) return
        val key = "${item.title.orEmpty().trim().lowercase()}|$date|$time"
        listOf(scheduled.minusDays(1), scheduled.minusMinutes(30)).forEachIndexed { index, at ->
            if (at.isAfter(now)) MedicationAlarmReceiver.scheduleAt(context, "appointment|$index|$key", at)
        }
    }

    /** One notification per time slot while that slot's medicines are not ticked. */
    private suspend fun notifyMedicinesIfDue(context: Context, patientId: String, api: com.vitalink.app.data.api.ApiService, profileMedication: String?, now: LocalDateTime) {
        val slots = MedicationChecklist.dueSlots(now)
        if (slots.isEmpty()) return
        val medications = runCatching { api.getMedications("eq.$patientId").body().orEmpty() }.getOrDefault(emptyList())
        val schedules = runCatching { api.getMedicationSchedule("eq.$patientId").body().orEmpty() }.getOrDefault(emptyList())
        val profile = MedicationTiming.parseProfile(profileMedication.orEmpty())
        // The same list Today's Advice shows, with the patient's ticks.
        val records = MedicationChecklistStore(context).update(
            patientId,
            slots.associateWith { slot -> MedicationTiming.due(profile, medications, schedules, slot) },
            now
        )
        val today = now.toLocalDate().toString()
        slots.forEach { slot ->
            val open = records.filter { it.date == today && it.slot == slot && !it.completed }
            if (open.isEmpty()) return@forEach
            fun names(language: AppLanguageCode) = open.joinToString(", ") { MedicationTimeWords.medicineOnly(it.name, it.dosage, language).replace(" · ", " ") }
            val night = slot == MedicationTiming.NIGHT
            postOnce(context, patientId, "$today|medicine_$slot", NotificationSoundChannels.Sound.MEDICINE,
                if (night) LocalizedNotificationText("Night medicine reminder", "Peringatan ubat malam", "晚上服药提醒", "இரவு மருந்து நினைவூட்டல்")
                else LocalizedNotificationText("Noon medicine reminder", "Peringatan ubat tengah hari", "中午服药提醒", "மதிய மருந்து நினைவூட்டல்"),
                LocalizedNotificationText(
                    "Time to take: ${names(AppLanguageCode.ENGLISH)}. Tick them in Today's Advice.",
                    "Masa untuk makan: ${names(AppLanguageCode.MALAY)}. Tandakan dalam Nasihat Hari Ini.",
                    "该服药了：${names(AppLanguageCode.MANDARIN)}。请在今日建议中打勾。",
                    "மருந்து எடுக்கும் நேரம்: ${names(AppLanguageCode.TAMIL)}. இன்றைய ஆலோசனையில் டிக் செய்யவும்."
                ), Route.Dashboard.path, MEDICINE_TYPE)
        }
    }

    private fun postOnce(context: Context, patientId: String, key: String, sound: NotificationSoundChannels.Sound, localizedTitle: LocalizedNotificationText, localizedMessage: LocalizedNotificationText, route: String, type: String = APP_REMINDER_TYPE) {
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
        // Medicines only pop up; they are ticked in Today's Advice, not kept in the bell.
        // Others use the same key on every phone, so the shared bell keeps one item.
        if (type != MEDICINE_TYPE) {
            NotificationHistoryStore.record(context, localizedTitle, localizedMessage, route, key = key, type = type)
        }
        prefs.edit().putBoolean("$patientId|$key", true).apply()
    }

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        fun schedule(context: Context) = WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork("system_only_reminders", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<SystemReminderWorker>(15, TimeUnit.MINUTES).build())
        fun checkNow(context: Context) = WorkManager.getInstance(context.applicationContext).enqueueUniqueWork("system_only_reminders_now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SystemReminderWorker>().build())
    }
}
