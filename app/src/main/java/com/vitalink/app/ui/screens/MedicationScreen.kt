package com.vitalink.app.ui.screens

import com.vitalink.app.ui.components.sameHeightButton
import com.vitalink.app.ui.components.Words
import com.vitalink.app.ui.components.TwoDialogButtons
import com.vitalink.app.ui.components.SameSizeText
import com.vitalink.app.ui.components.SmallLabel
import com.vitalink.app.ui.components.OneLineText
import com.vitalink.app.data.api.reloadOnFreshData

import com.vitalink.app.util.UserFacingError
import com.vitalink.app.util.UserFacingError.Action

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vitalink.app.data.api.ApiService
import com.vitalink.app.data.api.SessionManager
import com.vitalink.app.data.model.AddAppointmentRequest
import com.vitalink.app.data.model.Appointment
import com.vitalink.app.data.model.MedicationEntry
import com.vitalink.app.data.model.ReminderInsert
import com.vitalink.app.data.model.ReminderRow
import com.vitalink.app.reminders.AppointmentReminderWorker
import com.vitalink.app.util.AppLanguage
import com.vitalink.app.util.MalaysiaDateTime
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

data class AppointmentUiState(
    val appointments: List<Appointment> = emptyList(),
    val message: String? = null,
    val isSaving: Boolean = false,
    val deletingAppointmentId: String? = null
)

private fun ReminderRow.toAppointment(): Appointment {
    val malaysiaDue = MalaysiaDateTime.parseTimestamp(due_ts)
    return Appointment(
        id = id,
        patient_id = patient_id,
        title = title,
        appointment_date = malaysiaDue?.toLocalDate()?.toString(),
        appointment_time = malaysiaDue?.toLocalTime()?.format(DateTimeFormatter.ofPattern("HH:mm")),
        notes = notes,
        created_at = created_at,
        source = "reminders"
    )
}

private fun appointmentDueTimestamp(date: String, time: String): String =
    MalaysiaDateTime.appointmentTimestamp(LocalDate.parse(date), LocalTime.parse(time))

@HiltViewModel
class MedicationViewModel @Inject constructor(
    private val api: ApiService,
    session: SessionManager,
    @ApplicationContext private val appContext: Context
) : ViewModel() {
    private val _state = MutableStateFlow(AppointmentUiState())
    val state = _state.asStateFlow()
    private var pid = ""

    init {
        reloadOnFreshData { fetch() }
        viewModelScope.launch {
            session.patientId.filterNotNull().collect {
                pid = it
                fetch()
            }
        }
    }

    fun fetch() = viewModelScope.launch {
        if (pid.isBlank()) return@launch
        try {
            val today = MalaysiaDateTime.today().toString()

            // Some deployed MyHFGuard databases use the appointments table, while
            // the web project stores appointment entries in reminders. Read both so
            // records created from either client appear in the app.
            val appointmentRows: List<Appointment> = runCatching {
                val response = api.getAppointments("eq.$pid")
                if (response.isSuccessful) {
                    response.body().orEmpty().map { it.copy(source = "appointments") }
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())

            val reminderAppointments: List<Appointment> = runCatching {
                val response = api.getReminders("eq.$pid")
                if (response.isSuccessful) {
                    response.body().orEmpty()
                        .filter { it.type.equals("appointment", ignoreCase = true) }
                        .map { it.toAppointment() }
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())

            val appointments = (reminderAppointments + appointmentRows)
                .filter { it.appointment_date?.take(10)?.let { d -> d >= today } ?: false }
                .distinctBy {
                    listOf(
                        it.title.orEmpty().trim().lowercase(),
                        it.appointment_date.orEmpty().take(10),
                        it.appointment_time.orEmpty().take(5),
                        it.notes.orEmpty().trim().lowercase()
                    ).joinToString("|")
                }
                .sortedWith(
                    compareBy<Appointment> { it.appointment_date.orEmpty() }
                        .thenBy { it.appointment_time.orEmpty() }
                )

            _state.value = _state.value.copy(appointments = appointments)
        } catch (e: Exception) {
            _state.value = _state.value.copy(message = UserFacingError.from(e, Action.LOAD))
        }
    }

    fun saveAppointment(
        editing: Appointment?,
        title: String,
        date: String,
        time: String,
        period: String,
        notes: String,
        onSuccess: () -> Unit = {}
    ) = viewModelScope.launch {
        if (pid.isBlank()) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "Please login again.",
                    "Sila log masuk semula.",
                    "请重新登录。",
                    "மீண்டும் உள்நுழையவும்."
                )
            )
            return@launch
        }
        if (title.isBlank()) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "Please enter an appointment title.",
                    "Sila masukkan tajuk temu janji.",
                    "请输入预约标题。",
                    "சந்திப்பு தலைப்பை உள்ளிடவும்."
                )
            )
            return@launch
        }

        val appointmentDate = runCatching { LocalDate.parse(date) }.getOrNull()
        if (appointmentDate == null) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "The appointment date is invalid.",
                    "Tarikh temu janji tidak sah.",
                    "预约日期无效。",
                    "சந்திப்பு தேதி செல்லாது."
                )
            )
            return@launch
        }
        if (appointmentDate.isBefore(MalaysiaDateTime.today())) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "Please choose today or a future date.",
                    "Sila pilih hari ini atau tarikh akan datang.",
                    "请选择今天或未来日期。",
                    "இன்று அல்லது எதிர்கால தேதியைத் தேர்ந்தெடுக்கவும்."
                )
            )
            return@launch
        }

        val normalizedTime = time.trim()
        val normalizedPeriod = period.trim().uppercase(Locale.US)
        val appointmentTime = runCatching {
            LocalTime.parse(
                "$normalizedTime $normalizedPeriod",
                DateTimeFormatter.ofPattern("h:mm a", Locale.US)
            )
        }.getOrNull()
        if (appointmentTime == null) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "Enter a valid time and choose AM or PM, for example 08:30 AM.",
                    "Masukkan masa yang sah dan pilih AM atau PM, contohnya 08:30 AM.",
                    "请输入有效时间并选择 AM 或 PM，例如 08:30 AM。",
                    "சரியான நேரத்தை உள்ளிட்டு AM அல்லது PM-ஐ தேர்வு செய்யுங்கள், உதாரணம் 08:30 AM."
                )
            )
            return@launch
        }

        if (appointmentDate == MalaysiaDateTime.today() && !appointmentTime.isAfter(MalaysiaDateTime.now().toLocalTime())) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "This time has already passed. Please choose a later time.",
                    "Masa ini telah berlalu. Sila pilih masa yang lebih lewat.",
                    "这个时间已经过了，请选择较晚的时间。",
                    "இந்த நேரம் கடந்துவிட்டது. பிந்தைய நேரத்தைத் தேர்ந்தெடுக்கவும்."
                )
            )
            return@launch
        }

        _state.value = _state.value.copy(isSaving = true, message = null)
        try {
            val cleanTitle = title.trim()
            val cleanNotes = notes.trim().ifBlank { null }
            val canonicalTime = appointmentTime.format(DateTimeFormatter.ofPattern("HH:mm"))
            var saved = false
            var failureStatus = 0

            if (!editing?.id.isNullOrBlank()) {
                val idFilter = "eq.${editing?.id}"
                val reminderBody = mapOf<String, Any?>(
                    "title" to cleanTitle,
                    "type" to "appointment",
                    "due_ts" to appointmentDueTimestamp(appointmentDate.toString(), canonicalTime),
                    "notes" to cleanNotes,
                    "status" to "upcoming"
                )
                val appointmentBody = mapOf<String, Any?>(
                    "title" to cleanTitle,
                    "appointment_date" to appointmentDate.toString(),
                    "appointment_time" to canonicalTime,
                    "notes" to cleanNotes
                )

                when (editing?.source) {
                    "reminders" -> {
                        val response = api.updateReminder(idFilter, reminderBody)
                        saved = response.isSuccessful
                        if (!saved) failureStatus = response.code()
                    }
                    "appointments" -> {
                        val response = api.updateAppointment(idFilter, appointmentBody)
                        saved = response.isSuccessful
                        if (!saved) failureStatus = response.code()
                    }
                    else -> {
                        val reminderResponse = api.updateReminder(idFilter, reminderBody)
                        saved = reminderResponse.isSuccessful
                        if (!saved) {
                            val appointmentResponse = api.updateAppointment(idFilter, appointmentBody)
                            saved = appointmentResponse.isSuccessful
                            if (!saved) {
                                failureStatus = appointmentResponse.code()
                            }
                        }
                    }
                }
            } else {
                val reminderResponse = api.insertReminder(
                    ReminderInsert(
                        patient_id = pid,
                        title = cleanTitle,
                        type = "appointment",
                        due_ts = appointmentDueTimestamp(appointmentDate.toString(), canonicalTime),
                        notes = cleanNotes,
                        status = "upcoming"
                    )
                )
                saved = reminderResponse.isSuccessful
                failureStatus = if (saved) 0 else reminderResponse.code()

                if (!saved) {
                    val appointmentResponse = api.addAppointment(
                        AddAppointmentRequest(
                            patientId = pid,
                            title = cleanTitle,
                            appointmentDate = appointmentDate.toString(),
                            appointmentTime = canonicalTime,
                            notes = cleanNotes
                        )
                    )
                    saved = appointmentResponse.isSuccessful
                    if (!saved) {
                        failureStatus = appointmentResponse.code()
                    }
                }
            }

            if (saved) {
                _state.value = _state.value.copy(
                    isSaving = false,
                    message = if (editing == null) {
                        AppLanguage.text(
                            "Appointment saved.",
                            "Temu janji disimpan.",
                            "预约已保存。",
                            "சந்திப்பு சேமிக்கப்பட்டது."
                        )
                    } else {
                        AppLanguage.text(
                            "Appointment updated.",
                            "Temu janji dikemas kini.",
                            "预约已更新。",
                            "சந்திப்பு புதுப்பிக்கப்பட்டது."
                        )
                    }
                )
                onSuccess()
                AppointmentReminderWorker.schedule(appContext)
                AppointmentReminderWorker.checkNow(appContext)
                fetch()
            } else {
                _state.value = _state.value.copy(
                    isSaving = false,
                    message = UserFacingError.http(failureStatus, Action.SAVE)
                )
            }
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isSaving = false,
                message = UserFacingError.from(e, Action.SAVE)
            )
        }
    }

    fun deleteAppointment(
        appointment: Appointment,
        onSuccess: () -> Unit = {}
    ) = viewModelScope.launch {
        val appointmentId = appointment.id.orEmpty()
        if (appointmentId.isBlank()) {
            _state.value = _state.value.copy(
                message = AppLanguage.text(
                    "This appointment cannot be deleted because its record ID is missing.",
                    "Temu janji ini tidak boleh dipadam kerana ID rekod tiada.",
                    "无法删除此预约，因为记录 ID 缺失。",
                    "பதிவு ID இல்லாததால் இந்த சந்திப்பை நீக்க முடியாது."
                )
            )
            return@launch
        }

        _state.value = _state.value.copy(deletingAppointmentId = appointmentId, message = null)
        try {
            val idFilter = "eq.$appointmentId"
            val response = when (appointment.source) {
                "reminders" -> api.deleteReminder(idFilter)
                "appointments" -> api.deleteAppointment(idFilter)
                else -> {
                    val reminderResponse = api.deleteReminder(idFilter)
                    if (reminderResponse.isSuccessful) reminderResponse else api.deleteAppointment(idFilter)
                }
            }

            val stillExists = if (response.isSuccessful) {
                runCatching {
                    when (appointment.source) {
                        "reminders" -> api.getReminders("eq.$pid").body().orEmpty().any { it.id == appointmentId }
                        "appointments" -> api.getAppointments("eq.$pid").body().orEmpty().any { it.id == appointmentId }
                        else -> {
                            api.getReminders("eq.$pid").body().orEmpty().any { it.id == appointmentId } ||
                                api.getAppointments("eq.$pid").body().orEmpty().any { it.id == appointmentId }
                        }
                    }
                }.getOrNull()
            } else {
                true
            }

            if (response.isSuccessful && stillExists != true) {
                _state.value = _state.value.copy(
                    deletingAppointmentId = null,
                    message = AppLanguage.text(
                        "Appointment deleted.",
                        "Temu janji dipadam.",
                        "预约已删除。",
                        "சந்திப்பு நீக்கப்பட்டது."
                    )
                )
                onSuccess()
                AppointmentReminderWorker.checkNow(appContext)
                fetch()
            } else {
                _state.value = _state.value.copy(
                    deletingAppointmentId = null,
                    message = UserFacingError.http(response.code(), Action.DELETE)
                )
            }
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                deletingAppointmentId = null,
                message = UserFacingError.from(e, Action.DELETE)
            )
        }
    }

}

// Kept for the existing medicine reminder worker/profile format. The Appointment UI no longer edits it.
fun parseCurrentMedication(text: String): List<MedicationEntry> =
    com.vitalink.app.util.MedicationTiming.parseProfile(text)

private fun appointmentDateLabel(raw: String?): String {
    if (raw.isNullOrBlank()) return "-"
    return runCatching {
        LocalDate.parse(raw.take(10)).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))
    }.getOrElse { raw }
}

private fun appointmentTimeForInput(raw: String?): Pair<String, String> {
    val parsed = runCatching {
        LocalTime.parse(raw.orEmpty().take(5), DateTimeFormatter.ofPattern("H:mm", Locale.US))
    }.getOrElse { LocalTime.of(8, 0) }
    return parsed.format(DateTimeFormatter.ofPattern("hh:mm", Locale.US)) to
        parsed.format(DateTimeFormatter.ofPattern("a", Locale.US))
}

private fun daysLeftLabel(raw: String?): String? {
    val date = runCatching { LocalDate.parse(raw.orEmpty().take(10)) }.getOrNull() ?: return null
    val days = date.toEpochDay() - MalaysiaDateTime.today().toEpochDay()
    return when {
        days < 0 -> null
        days == 0L -> AppLanguage.text("Today", "Hari ini", "今天", "இன்று")
        days == 1L -> AppLanguage.text("Tomorrow", "Esok", "明天", "நாளை")
        else -> AppLanguage.text("In $days days", "$days hari lagi", "还有 $days 天", "இன்னும் $days நாட்கள்")
    }
}

private fun appointmentTimeIcon(raw: String?): String =
    when (raw.orEmpty().substringBefore(':').toIntOrNull()) {
        null -> ""
        in 0..11 -> "☀️ "
        else -> "🌙 "
    }

private fun appointmentTimeLabel(raw: String?): String {
    if (raw.isNullOrBlank()) return "-"
    return runCatching {
        LocalTime.parse(raw.take(5), DateTimeFormatter.ofPattern("H:mm", Locale.US))
            .format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
    }.getOrElse { raw }
}

private fun manualAppointmentTime(time: String, period: String): LocalTime? = runCatching {
    LocalTime.parse(
        "${time.trim()} ${period.trim().uppercase(Locale.US)}",
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    )
}.getOrNull()

@Composable
private fun SwipeNumberPicker(
    label: String,
    values: List<String>,
    selectedIndex: Int,
    dimmed: Boolean = false,
    onSelectedIndexChange: (Int) -> Unit
) {
    var dragDistance by remember { mutableStateOf(0f) }

    fun moveBy(delta: Int) {
        val size = values.size.coerceAtLeast(1)
        onSelectedIndexChange((selectedIndex + delta + size) % size)
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = { moveBy(-1) }) {
            Icon(Icons.Default.KeyboardArrowUp, contentDescription = null)
        }
        Surface(
            modifier = Modifier
                .width(82.dp)
                .height(68.dp)
                .pointerInput(selectedIndex, values) {
                    detectVerticalDragGestures(
                        onDragStart = { dragDistance = 0f },
                        onVerticalDrag = { _, dragAmount -> dragDistance += dragAmount },
                        onDragEnd = {
                            when {
                                dragDistance < -20f -> moveBy(1)
                                dragDistance > 20f -> moveBy(-1)
                            }
                            dragDistance = 0f
                        },
                        onDragCancel = { dragDistance = 0f }
                    )
                },
            shape = RoundedCornerShape(16.dp),
            // Grey when the chosen time has already passed today.
            color = if (dimmed) Color(0xFFEEEEEE) else Color(0xFFF3E5F5),
            border = androidx.compose.foundation.BorderStroke(2.dp, if (dimmed) Color(0xFFBDBDBD) else Color(0xFF8E24AA).copy(alpha = 0.35f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(values[selectedIndex], fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = if (dimmed) Color(0xFF9E9E9E) else Color(0xFF6A1B9A))
            }
        }
        IconButton(onClick = { moveBy(1) }) {
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EasyTimePickerDialog(
    initialHour24: Int,
    initialMinute: Int,
    /** For an appointment today: times up to now are greyed out and cannot be selected. */
    earliest: LocalTime? = null,
    onDismiss: () -> Unit,
    onConfirm: (hour24: Int, minute: Int) -> Unit
) {
    val hours = (1..12).map { String.format(Locale.US, "%02d", it) }
    val minutes = (0..55 step 5).map { String.format(Locale.US, "%02d", it) }
    val periods = listOf("AM", "PM")
    val initialHour12 = when {
        initialHour24 == 0 -> 12
        initialHour24 > 12 -> initialHour24 - 12
        else -> initialHour24
    }
    var hourIndex by remember(initialHour24) { mutableStateOf((initialHour12 - 1).coerceIn(0, 11)) }
    var minuteIndex by remember(initialMinute) { mutableStateOf(((initialMinute.coerceIn(0, 59) + 2) / 5).coerceIn(0, 11)) }
    var periodIndex by remember(initialHour24) { mutableStateOf(if (initialHour24 >= 12) 1 else 0) }
    val chosenHour24 = (hourIndex + 1).let { hour12 ->
        when {
            periodIndex == 0 && hour12 == 12 -> 0
            periodIndex == 1 && hour12 != 12 -> hour12 + 12
            else -> hour12
        }
    }
    val chosenPassed = earliest != null && !LocalTime.of(chosenHour24, minuteIndex * 5).isAfter(earliest)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { SameSizeText(Words("Choose time", "Pilih masa", "选择时间", "நேரத்தைத் தேர்வு செய்"), fontWeight = FontWeight.Bold) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SameSizeText(
                    Words(
                        "Swipe the numbers up or down, then tap Select.",
                        "Leret nombor ke atas atau bawah, kemudian tekan Pilih.",
                        "上下滑动数字，然后点击“选择”。",
                        "எண்களை மேலே அல்லது கீழே நகர்த்தி, பிறகு தேர்வு என்பதைத் தட்டவும்."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SwipeNumberPicker(AppLanguage.text("Hour", "Jam", "小时", "மணி"), hours, hourIndex, chosenPassed) { hourIndex = it }
                    Text(":", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = if (chosenPassed) Color(0xFF9E9E9E) else Color.Unspecified)
                    SwipeNumberPicker(AppLanguage.text("Minute", "Minit", "分钟", "நிமிடம்"), minutes, minuteIndex, chosenPassed) { minuteIndex = it }
                    SwipeNumberPicker("AM/PM", periods, periodIndex, chosenPassed) { periodIndex = it }
                }
                if (chosenPassed) {
                    SameSizeText(
                        Words(
                            "This time has already passed. Choose a later time.",
                            "Masa ini telah berlalu. Pilih masa yang lebih lewat.",
                            "这个时间已经过了，请选择较晚的时间。",
                            "இந்த நேரம் கடந்துவிட்டது. பிந்தைய நேரத்தைத் தேர்ந்தெடுக்கவும்."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TwoDialogButtons(
                dismissText = AppLanguage.text("Cancel", "Batal", "取消", "ரத்துசெய்"),
                onDismiss = onDismiss,
                confirmText = AppLanguage.text("Select", "Pilih", "选择", "தேர்வு"),
                onConfirm = { onConfirm(chosenHour24, minuteIndex * 5) },
                confirmEnabled = !chosenPassed
            )
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicationScreen(onBack: () -> Unit, vm: MedicationViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val appointmentBusy = state.isSaving || state.deletingAppointmentId != null
    var editingAppointment by remember { mutableStateOf<Appointment?>(null) }
    var showAllAppointments by remember { mutableStateOf(false) }
    var appointmentPendingDelete by remember { mutableStateOf<Appointment?>(null) }
    var showDataCollected by remember { mutableStateOf(false) }

    editingAppointment?.let { appointment ->
        var tried by remember(appointment) { mutableStateOf(false) }
        Dialog(
            onDismissRequest = { if (!state.isSaving) editingAppointment = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
        ) {
            Box(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
                AppointmentForm(
                    editing = appointment,
                    saving = state.isSaving,
                    message = state.message.takeIf { tried && !state.isSaving },
                    onCancel = { editingAppointment = null },
                    onSave = { title, date, time, period, notes, _ ->
                        tried = true
                        vm.saveAppointment(appointment, title, date, time, period, notes) {
                            editingAppointment = null
                            showDataCollected = true
                        }
                    }
                )
            }
        }
    }

    appointmentPendingDelete?.let { appointment ->
        AlertDialog(
            onDismissRequest = {
                if (state.deletingAppointmentId == null) appointmentPendingDelete = null
            },
            icon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = {
                SameSizeText(Words("Delete appointment?", "Padam temu janji?", "删除预约？", "சந்திப்பை நீக்கவா?"))
            },
            text = {
                SameSizeText(
                    Words(
                        "This will permanently delete ${appointment.title.orEmpty().ifBlank { "this appointment" }} on ${appointmentDateLabel(appointment.appointment_date)} at ${appointmentTimeLabel(appointment.appointment_time)}.",
                        "Ini akan memadam secara kekal ${appointment.title.orEmpty().ifBlank { "temu janji ini" }} pada ${appointmentDateLabel(appointment.appointment_date)} jam ${appointmentTimeLabel(appointment.appointment_time)}.",
                        "这将永久删除 ${appointment.title.orEmpty().ifBlank { "此预约" }}（${appointmentDateLabel(appointment.appointment_date)} ${appointmentTimeLabel(appointment.appointment_time)}）。",
                        "${appointment.title.orEmpty().ifBlank { "இந்த சந்திப்பு" }} ${appointmentDateLabel(appointment.appointment_date)} ${appointmentTimeLabel(appointment.appointment_time)} அன்று நிரந்தரமாக நீக்கப்படும்."
                    )
                )
            },
            confirmButton = {
                TwoDialogButtons(
                    dismissText = AppLanguage.text("Cancel", "Batal", "取消", "ரத்துசெய்"),
                    onDismiss = { appointmentPendingDelete = null },
                    confirmText = AppLanguage.text("Delete", "Padam", "删除", "நீக்கு"),
                    onConfirm = {
                        vm.deleteAppointment(appointment)
                        appointmentPendingDelete = null
                    },
                    dismissEnabled = state.deletingAppointmentId == null,
                    confirmEnabled = state.deletingAppointmentId == null,
                    confirmColor = MaterialTheme.colorScheme.error
                )
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        AppLanguage.text("My Appointment", "Temu Janji Saya", "我的预约", "என் சந்திப்பு"),
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
                actions = { IconButton(onClick = vm::fetch) { Icon(Icons.Default.Refresh, null) } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF8E24AA),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                SameSizeText(
                    Words("Upcoming Appointments", "Temu Janji Akan Datang", "即将到来的预约", "வரவிருக்கும் சந்திப்புகள்"),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (state.appointments.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                        SameSizeText(
                            Words(
                                "No upcoming appointments.",
                                "Tiada temu janji akan datang.",
                                "暂无即将到来的预约。",
                                "வரவிருக்கும் சந்திப்புகள் இல்லை."
                            ),
                            modifier = Modifier.padding(18.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(if (showAllAppointments) state.appointments else state.appointments.take(2), key = { it.source.orEmpty() + it.id.orEmpty() }) { appointment ->
                    UpcomingAppointmentCard(
                        appointment = appointment,
                        deleting = state.deletingAppointmentId == appointment.id,
                        enabled = state.deletingAppointmentId == null,
                        onEdit = { editingAppointment = appointment },
                        onDelete = { appointmentPendingDelete = appointment }
                    )
                }
                if (state.appointments.size > 2) {
                    item {
                        TextButton(onClick = { showAllAppointments = !showAllAppointments }, modifier = Modifier.sameHeightButton()) {
                            OneLineText(
                                if (showAllAppointments) {
                                    AppLanguage.text("Show less", "Tunjuk kurang", "收起", "குறைவாகக் காட்டு")
                                } else {
                                    val more = state.appointments.size - 2
                                    AppLanguage.text("Show more ($more)", "Tunjuk lagi ($more)", "显示更多（$more）", "மேலும் காட்டு ($more)")
                                }
                            )
                        }
                    }
                }
                item {
                    SameSizeText(
                        Words("Swipe left to delete.", "Leret ke kiri untuk padam.", "向左滑动即可删除。", "நீக்க இடதுபுறம் ஸ்வைப் செய்யவும்."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item(key = "new_appointment_form") {
                AppointmentForm(
                    editing = null,
                    saving = state.isSaving,
                    message = null,
                    onCancel = {},
                    onSave = { title, date, time, period, notes, done ->
                        vm.saveAppointment(null, title, date, time, period, notes) {
                            done()
                            showDataCollected = true
                        }
                    }
                )
            }

            state.message?.let { message ->
                item {
                    val success = message.contains("saved", true) ||
                        message.contains("updated", true) ||
                        message.contains("disimpan", true) ||
                        message.contains("dikemas kini", true) ||
                        message.contains("deleted", true) ||
                        message.contains("dipadam", true) ||
                        message.contains("已保存") || message.contains("已更新") || message.contains("已删除") ||
                        message.contains("நீக்கப்பட்டது")
                    Text(message, color = if (success) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    BlockingLoadingScreen(
        visible = appointmentBusy,
        title = if (state.deletingAppointmentId != null) {
            AppLanguage.text(
                "Deleting appointment...",
                "Memadam temu janji...",
                "正在删除预约……",
                "சந்திப்பு நீக்கப்படுகிறது..."
            )
        } else {
            AppLanguage.text(
                "Saving appointment...",
                "Menyimpan temu janji...",
                "正在保存预约……",
                "சந்திப்பு சேமிக்கப்படுகிறது..."
            )
        }
    )

    DataCollectedSuccessScreen(
        visible = showDataCollected,
        onDismiss = { showDataCollected = false }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpcomingAppointmentCard(
    appointment: Appointment,
    deleting: Boolean,
    enabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val currentOnDelete by rememberUpdatedState(onDelete)
    val swipeState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) currentOnDelete()
            false
        }
    )
    val deleteLabel = AppLanguage.text("Delete", "Padam", "删除", "நீக்கு")
    SwipeToDismissBox(
        state = swipeState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = enabled,
        modifier = Modifier.semantics {
            if (enabled) customActions = listOf(CustomAccessibilityAction(deleteLabel) { currentOnDelete(); true })
        },
        backgroundContent = {
            Row(
                Modifier.fillMaxSize().background(Color(0xFFFFEBEE), RoundedCornerShape(16.dp)).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                Text(deleteLabel, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
            }
        }
    ) {
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFF7F3FC)),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE1D6EE))
        ) {
            Row(Modifier.padding(start = 14.dp, top = 8.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            appointment.title.orEmpty().ifBlank { AppLanguage.text("Appointment", "Temu janji", "预约", "சந்திப்பு") },
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        daysLeftLabel(appointment.appointment_date)?.let { label ->
                            Spacer(Modifier.width(8.dp))
                            SmallLabel(label)
                        }
                    }
                    Text(
                        "${appointmentDateLabel(appointment.appointment_date)} · ${appointmentTimeIcon(appointment.appointment_time)}${appointmentTimeLabel(appointment.appointment_time)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF6A1B9A)
                    )
                    if (!appointment.notes.isNullOrBlank()) {
                        Text(appointment.notes, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (deleting) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                } else {
                    IconButton(onClick = onEdit, enabled = enabled) {
                        Icon(Icons.Default.Edit, AppLanguage.text("Edit appointment", "Edit temu janji", "编辑预约", "சந்திப்பைத் திருத்து"))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppointmentForm(
    editing: Appointment?,
    saving: Boolean,
    message: String?,
    onCancel: () -> Unit,
    onSave: (title: String, date: String, time: String, period: String, notes: String, done: () -> Unit) -> Unit
) {
    val (startTime, startPeriod) = editing?.let { appointmentTimeForInput(it.appointment_time) } ?: ("" to "")
    var title by rememberSaveable(editing?.id) { mutableStateOf(editing?.title.orEmpty()) }
    var date by rememberSaveable(editing?.id) { mutableStateOf(editing?.appointment_date.orEmpty().take(10).ifBlank { MalaysiaDateTime.today().toString() }) }
    // Empty until the patient chooses; no time is filled in for them.
    var appointmentTime by rememberSaveable(editing?.id) { mutableStateOf(startTime) }
    var appointmentPeriod by rememberSaveable(editing?.id) { mutableStateOf(startPeriod) }
    var notes by rememberSaveable(editing?.id) { mutableStateOf(editing?.notes.orEmpty()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    // A time today that has already passed cannot be saved.
    val typedTimePassed = date == MalaysiaDateTime.today().toString() &&
        manualAppointmentTime(appointmentTime, appointmentPeriod)?.let { !it.isAfter(MalaysiaDateTime.now().toLocalTime()) } == true

    fun clearForm() {
        title = ""
        date = MalaysiaDateTime.today().toString()
        appointmentTime = ""
        appointmentPeriod = ""
        notes = ""
    }

    if (showDatePicker) {
        val initialDateMillis = remember(date) {
            runCatching {
                LocalDate.parse(date).toEpochDay() * 86_400_000L
            }.getOrNull()
        }
        // Days before today are greyed out and cannot be chosen.
        val todayMillis = MalaysiaDateTime.today().toEpochDay() * 86_400_000L
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialDateMillis?.takeIf { it >= todayMillis },
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= todayMillis
                override fun isSelectableYear(year: Int) = year >= MalaysiaDateTime.today().year
            }
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TwoDialogButtons(
                    dismissText = AppLanguage.text("Cancel", "Batal", "取消", "ரத்துசெய்"),
                    onDismiss = { showDatePicker = false },
                    confirmText = AppLanguage.text("Select", "Pilih", "选择", "தேர்வு"),
                    onConfirm = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString()
                        }
                        showDatePicker = false
                    }
                )
            }
        ) { DatePicker(state = datePickerState) }
    }

    if (showTimePicker) {
        val earliest = if (date == MalaysiaDateTime.today().toString()) MalaysiaDateTime.now().toLocalTime() else null
        val now = MalaysiaDateTime.now().toLocalTime()
        val nothingChosen = appointmentTime.isBlank() && appointmentPeriod.isBlank()
        val period = appointmentPeriod.ifBlank { now.format(DateTimeFormatter.ofPattern("a", Locale.US)) }
        val typedTime = manualAppointmentTime(appointmentTime, period)
            ?: manualAppointmentTime(now.format(DateTimeFormatter.ofPattern("h:mm", Locale.US)), period)
            ?: now
        // For today, start on the next free 5-minute slot instead of a time that has passed.
        val nextSlot = earliest?.let { now ->
            val minutes = (now.hour * 60 + now.minute) / 5 * 5 + 5
            if (minutes < 24 * 60) LocalTime.of(minutes / 60, minutes % 60) else null
        }
        val selectedTime = if (nothingChosen && nextSlot != null) nextSlot else typedTime
        EasyTimePickerDialog(
            initialHour24 = selectedTime.hour,
            initialMinute = selectedTime.minute,
            earliest = earliest,
            onDismiss = { showTimePicker = false },
            onConfirm = { hour, minute ->
                val pickedTime = LocalTime.of(hour, minute)
                appointmentTime = pickedTime.format(DateTimeFormatter.ofPattern("hh:mm", Locale.US))
                appointmentPeriod = pickedTime.format(DateTimeFormatter.ofPattern("a", Locale.US))
                showTimePicker = false
            }
        )
    }

    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SameSizeText(
                if (editing == null) {
                    Words("Add New Appointment", "Tambah Temu Janji Baharu", "添加新预约", "புதிய சந்திப்பைச் சேர்")
                } else {
                    Words("Edit Appointment", "Edit Temu Janji", "编辑预约", "சந்திப்பைத் திருத்து")
                },
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(AppLanguage.text("Title", "Tajuk", "标题", "தலைப்பு")) },
                singleLine = true
            )
            OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.DateRange, null)
                Spacer(Modifier.width(6.dp))
                Text(appointmentDateLabel(date))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = appointmentTime,
                    isError = typedTimePassed,
                    onValueChange = { raw ->
                        appointmentTime = raw.filter { it.isDigit() || it == ':' }.take(5)
                    },
                    modifier = Modifier.weight(1f),
                    label = {
                        OneLineText(
                            AppLanguage.text(
                                "Time (hh:mm)",
                                "Masa (hh:mm)",
                                "时间 (hh:mm)",
                                "நேரம் (hh:mm)"
                            )
                        )
                    },
                    placeholder = { Text("08:30") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { showTimePicker = true }) {
                            Icon(
                                Icons.Default.Schedule,
                                AppLanguage.text(
                                    "Choose time",
                                    "Pilih masa",
                                    "选择时间",
                                    "நேரத்தைத் தேர்வு செய்"
                                )
                            )
                        }
                    }
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "AM / PM",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("AM", "PM").forEach { period ->
                            val selected = appointmentPeriod == period
                            FilterChip(
                                selected = selected,
                                onClick = { appointmentPeriod = period },
                                label = { Text(period, fontWeight = FontWeight.Bold) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Color.White,
                                    labelColor = Color(0xFF6A1B9A),
                                    selectedContainerColor = Color(0xFF8E24AA),
                                    selectedLabelColor = Color.White
                                ),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF8E24AA))
                            )
                        }
                    }
                }
            }
            if (typedTimePassed) {
                SameSizeText(
                    Words(
                        "This time has already passed. Please choose a later time.",
                        "Masa ini telah berlalu. Sila pilih masa yang lebih lewat.",
                        "这个时间已经过了，请选择较晚的时间。",
                        "இந்த நேரம் கடந்துவிட்டது. பிந்தைய நேரத்தைத் தேர்ந்தெடுக்கவும்."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            SameSizeText(
                Words(
                    "Type the time, then choose AM for morning or PM for afternoon/evening.",
                    "Taip masa, kemudian pilih AM untuk waktu pagi atau PM untuk petang/malam.",
                    "输入时间后，上午请选择 AM，下午或晚上请选择 PM。",
                    "நேரத்தை உள்ளிட்டு, காலை நேரத்திற்கு AM அல்லது பிற்பகல்/மாலை நேரத்திற்கு PM-ஐ தேர்வு செய்யுங்கள்."
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(AppLanguage.text("Notes", "Nota", "备注", "குறிப்புகள்")) }
            )
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    onSave(title, date, appointmentTime, appointmentPeriod, notes) { clearForm() }
                },
                enabled = title.isNotBlank() && appointmentTime.isNotBlank() && appointmentPeriod.isNotBlank() && !saving && !typedTimePassed,
                modifier = Modifier.sameHeightButton(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8E24AA))
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                    Spacer(Modifier.width(8.dp))
                }
                OneLineText(
                    when {
                        saving -> AppLanguage.text("Saving...", "Menyimpan...", "保存中……", "சேமிக்கிறது...")
                        editing != null -> AppLanguage.text("Update Appointment", "Kemas Kini Temu Janji", "更新预约", "சந்திப்பைப் புதுப்பி")
                        else -> AppLanguage.text("Save Appointment", "Simpan Temu Janji", "保存预约", "சந்திப்பைச் சேமி")
                    }
                )
            }
            if (editing != null) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.sameHeightButton()) {
                    OneLineText(AppLanguage.text("Cancel Editing", "Batal Mengedit", "取消编辑", "திருத்தத்தை ரத்துசெய்"))
                }
            }
        }
    }
}
