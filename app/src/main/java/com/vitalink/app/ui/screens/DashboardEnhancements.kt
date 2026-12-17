package com.vitalink.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vitalink.app.ui.components.SmallLabel
import com.vitalink.app.ui.components.fittingStyle
import com.vitalink.app.navigation.Route
import com.vitalink.app.util.*
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.LocalTime

@Composable
internal fun dashboardClock(): State<LocalDateTime> = produceState(MalaysiaDateTime.now()) {
    while (true) { value = MalaysiaDateTime.now(); delay(1000) }
}

@Composable
internal fun CompactHealthOverview(state: DashState, navigate: (String) -> Unit) {
    val context = LocalContext.current
    val bandMessage = AppLanguage.text("Use Sync Smart Band Information below to update HR and SpO₂.", "Gunakan Segerak Maklumat Smart Band di bawah untuk mengemas kini HR dan SpO₂.", "请使用下方的同步手环信息按钮更新心率和血氧。", "இதயத் துடிப்பு மற்றும் SpO₂-ஐ புதுப்பிக்க கீழுள்ள பட்டை ஒத்திசைவு பொத்தானைப் பயன்படுத்தவும்.")
    val summary = state.summary
    // Only today's Mi Fitness readings on this phone; none means "missing".
    val hr = state.syncedHeartRate
    val oxygen = state.syncedSpo2?.takeIf { it in 1..100 }
    val bp = summary?.latestBp?.takeUnless { "BP" in state.missingToday }
    val weight = summary?.latestWeight?.takeUnless { "Weight" in state.missingToday }
    val steps = state.syncedSteps ?: summary?.steps?.toInt() ?: 0
    val missing = AppLanguage.text("Missing", "Belum isi", "未记录", "பதிவில்லை")
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OneLineHeading(AppLanguage.text("Health Overview", "Gambaran Kesihatan", "健康概览", "உடல்நலச் சுருக்கம்"), MaterialTheme.colorScheme.onSurface, Modifier.fillMaxWidth())
            TargetStepsTopCard(state.targetSteps, steps)
            OverviewMetricGrid(
                listOf(
                    OverviewMetric("HR", Icons.Default.Favorite, hr?.let { "$it bpm" } ?: missing, hr?.let { it !in 60..100 }) { android.widget.Toast.makeText(context, bandMessage, android.widget.Toast.LENGTH_LONG).show() },
                    OverviewMetric("SpO₂", Icons.Default.Bloodtype, oxygen?.let { "$it%" } ?: missing, oxygen?.let { it < 95 }) { android.widget.Toast.makeText(context, bandMessage, android.widget.Toast.LENGTH_LONG).show() },
                    OverviewMetric("BP", Icons.Default.MonitorHeart, bp?.let { "${it.systolic}/${it.diastolic}" } ?: missing, bp?.let { (it.systolic ?: 0) !in 100..130 || (it.diastolic ?: 0) !in 70..90 }) { navigate(Route.SelfCheck.focus("bp")) },
                    OverviewMetric(AppLanguage.text("Weight", "Berat", "体重", "எடை"), Icons.Default.Scale, weight?.let { "%.1f kg".format(it) } ?: missing, weight?.let { w -> summary?.baselineWeight?.let { kotlin.math.abs(w-it) > 2.0 } ?: false }) { navigate(Route.SelfCheck.focus("weight")) },
                    OverviewMetric(AppLanguage.text("Water", "Air", "饮水", "நீர்"), Icons.Default.WaterDrop, state.todayWaterIntakeMl?.let { "$it ml" } ?: missing, state.todayWaterIntakeMl?.let { it > (state.todayWaterLimitMl ?: Int.MAX_VALUE) }) { navigate(Route.WaterSalt.focus("water")) },
                    OverviewMetric(AppLanguage.text("Salt level", "Tahap garam", "盐分水平", "உப்பு அளவு"), Icons.Default.Restaurant, state.todaySaltScore?.let { SaltScore.label(it) } ?: missing, state.todaySaltScore?.let { SaltScore.status(it) != "green" }) { navigate(Route.WaterSalt.focus("salt")) }
                )
            )
        }
    }
}

private class OverviewMetric(val label: String, val icon: ImageVector, val value: String, val alert: Boolean?, val onClick: () -> Unit)

private val metricLabelStyle = TextStyle(fontSize = 16.sp, color = Color(0xFF374151))
private val metricValueStyle = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color(0xFF172032))

@Composable
internal fun OneLineHeading(text: String, color: Color, modifier: Modifier) {
    val height = with(LocalDensity.current) { 34.sp.toDp() }
    BoxWithConstraints(modifier.height(height), contentAlignment = Alignment.CenterStart) {
        val style = fittingStyle(listOf(text), TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color), maxWidth)
        Text(text, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
    }
}

@Composable
private fun OverviewMetricGrid(metrics: List<OverviewMetric>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val textWidth = (maxWidth - gap) / 2 - 24.dp
        val labelStyle = fittingStyle(metrics.map { it.label }, metricLabelStyle, textWidth - 22.dp)
        val valueStyle = fittingStyle(metrics.map { it.value }, metricValueStyle, textWidth)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            metrics.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    pair.forEach { metric -> OverviewMetricBox(metric, labelStyle, valueStyle, Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun OverviewMetricBox(metric: OverviewMetric, labelStyle: TextStyle, valueStyle: TextStyle, modifier: Modifier) {
    val background = when (metric.alert) { null -> Color.White; true -> Color(0xFFFFE2BD); false -> Color(0xFFD9F0D7) }
    val density = LocalDensity.current
    val labelHeight = with(density) { 24.sp.toDp() }
    val valueHeight = with(density) { 36.sp.toDp() }
    Surface(modifier.clickable(onClick = metric.onClick), shape = RoundedCornerShape(14.dp), color = background, border = BorderStroke(1.dp, Color(0xFFCBD5E1))) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(Modifier.height(labelHeight), verticalAlignment = Alignment.CenterVertically) {
                Icon(metric.icon, contentDescription = null, modifier = Modifier.size(17.dp), tint = Color(0xFF5E35B1))
                Spacer(Modifier.width(5.dp))
                Text(metric.label, style = labelStyle, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            }
            Box(Modifier.height(valueHeight), contentAlignment = Alignment.CenterStart) {
                Text(metric.value, style = valueStyle, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
            }
        }
    }
}

@Composable
internal fun UnifiedTodayAdvice(state: DashState, now: LocalDateTime, healthTitle: String, healthMessage: String, healthPriority: Boolean = false, onNavigate: (String) -> Unit) {
    val context = LocalContext.current
    val checklistStore = remember(context) { MedicationChecklistStore(context) }
    var doseChecks by remember(state.patientId, checklistStore) { mutableStateOf(checklistStore.read(state.patientId)) }
    val today = now.toLocalDate()
    val dueSlots = MedicationChecklist.dueSlots(now)
    LaunchedEffect(state.patientId, today, dueSlots, state.profileMedications, state.medications, state.medicationSchedules) {
        doseChecks = checklistStore.update(
            state.patientId,
            dueSlots.associateWith { slot ->
                MedicationTiming.due(state.profileMedications, state.medications, state.medicationSchedules, slot)
            },
            now
        )
    }
    // Noon and night doses are shown together in one list.
    val pendingDoses = MedicationChecklist.visible(doseChecks, state.patientId, today)
        .sortedWith(compareBy<MedicationDoseCheck> { it.slot != MedicationTiming.DAY }.thenBy { it.name })
    // Ticks are only kept on screen until the patient presses Confirm, so a wrong tap can be unticked.
    var pendingTicks by remember(state.patientId, today) { mutableStateOf(setOf<String>()) }
    // Doses saved by the last Confirm press, kept for a few seconds so they can be undone.
    var lastConfirmed by remember(state.patientId) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(lastConfirmed) {
        if (lastConfirmed.isNotEmpty()) {
            delay(6000)
            lastConfirmed = emptyList()
        }
    }
    val reminderAppointments = state.reminders.filter { it.type.equals("appointment", true) && it.status?.lowercase() !in setOf("cancelled", "canceled", "completed", "done") }.mapNotNull { row ->
        val due = MalaysiaDateTime.parseTimestamp(row.due_ts) ?: return@mapNotNull null
        com.vitalink.app.data.model.Appointment(id = row.id, title = row.title, appointment_date = due.toLocalDate().toString(), appointment_time = due.toLocalTime().toString(), notes = row.notes)
    }
    val appointments = (state.appointments + reminderAppointments).mapNotNull { item ->
        val due = runCatching { LocalDateTime.of(java.time.LocalDate.parse(item.appointment_date?.take(10)), java.time.LocalTime.parse(item.appointment_time?.take(5))) }.getOrNull()
        due?.let { item to it }
    }.filter { (_, due) ->
        AppointmentAdviceWindow.visible(now, due)
    }.distinctBy { (item, due) -> item.title.orEmpty().trim().lowercase() to due }.sortedBy { it.second }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFF3E8F8))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("💡 " + AppLanguage.text("Today's Advice", "Nasihat Hari Ini", "今日建议", "இன்றைய ஆலோசனை"), fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Text("🩺 " + healthTitle, fontWeight = FontWeight.SemiBold)
            Text(healthMessage, fontSize = 17.sp)
            if (pendingDoses.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    "💊 " + AppLanguage.text(
                        "Have you taken your medication?",
                        "Adakah anda sudah mengambil ubat?",
                        "您服药了吗？",
                        "உங்கள் மருந்தை எடுத்துக்கொண்டீர்களா?"
                    ),
                    fontWeight = FontWeight.Bold
                )
                pendingDoses.forEach { dose ->
                    key(dose.id) {
                        val ticked = dose.id in pendingTicks
                        Row(
                            Modifier.fillMaxWidth().toggleable(
                                value = ticked,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    pendingTicks = if (checked) pendingTicks + dose.id else pendingTicks - dose.id
                                }
                            ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = ticked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                            Text(
                                MedicationTimeWords.withSlot(dose.name, dose.dosage, dose.slot),
                                Modifier.weight(1f),
                                fontSize = 17.sp
                            )
                        }
                    }
                }
                val tickedIds = pendingDoses.map { it.id }.filter { it in pendingTicks }
                if (tickedIds.isNotEmpty()) {
                    Button(
                        onClick = {
                            val savedAt = MalaysiaDateTime.now()
                            tickedIds.forEach { id ->
                                doseChecks = checklistStore.setCompleted(state.patientId, id, true, savedAt)
                            }
                            pendingTicks = pendingTicks - tickedIds.toSet()
                            lastConfirmed = tickedIds
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            AppLanguage.text("Confirm", "Sahkan", "确认", "உறுதிப்படுத்து") + " (${tickedIds.size})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                    }
                }
            }
            if (lastConfirmed.isNotEmpty()) {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFFE6F4EA)
                ) {
                    Row(
                        Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "✅ " + AppLanguage.text("Recorded", "Direkodkan", "已记录", "பதிவு செய்யப்பட்டது"),
                            Modifier.weight(1f),
                            color = Color(0xFF087F5B),
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(onClick = {
                            val undoAt = MalaysiaDateTime.now()
                            lastConfirmed.forEach { id ->
                                doseChecks = checklistStore.setCompleted(state.patientId, id, false, undoAt)
                            }
                            lastConfirmed = emptyList()
                        }) {
                            Text(AppLanguage.text("Undo", "Batal", "撤销", "செயல்தவிர்"), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            appointments.groupBy { it.second.toLocalDate() }.forEach { (date, sameDay) ->
                HorizontalDivider()
                Text("📅 " + if (date == now.toLocalDate().plusDays(1)) AppLanguage.text("Tomorrow's appointment", "Temu janji esok", "明天的预约", "நாளைய சந்திப்பு")
                    else AppLanguage.text("Today's appointment", "Temu janji hari ini", "今天的预约", "இன்றைய சந்திப்பு"), fontWeight = FontWeight.Bold)
                sameDay.forEach { (item, due) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.title.orEmpty(), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
                            timeLeftLabel(now, due)?.let { label ->
                                Spacer(Modifier.width(8.dp))
                                SmallLabel(label)
                            }
                        }
                        Text(due.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy · '${if (due.hour < 12) "☀️" else "🌙"}' h:mm a")))
                        item.notes?.takeIf { it.isNotBlank() }?.let { Text(it) }
                    }
                }
            }
        }
    }
}

private fun timeLeftLabel(now: LocalDateTime, due: LocalDateTime): String? {
    val seconds = java.time.Duration.between(now, due).seconds
    val minutes = (seconds + 59) / 60
    val hours = minutes / 60
    return when {
        seconds <= 0 -> AppLanguage.text("Now", "Sekarang", "现在", "இப்போது")
        minutes < 60 -> AppLanguage.text("In $minutes min", "$minutes minit lagi", "还有 $minutes 分钟", "இன்னும் $minutes நிமிடம்")
        hours < 24 -> AppLanguage.text(if (hours == 1L) "In 1 hour" else "In $hours hours", "$hours jam lagi", "还有 $hours 小时", "இன்னும் $hours மணி நேரம்")
        else -> null
    }
}
