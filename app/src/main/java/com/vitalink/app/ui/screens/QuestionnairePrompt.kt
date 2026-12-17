package com.vitalink.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.hilt.navigation.compose.hiltViewModel
import com.vitalink.app.ui.components.sameHeightButton
import com.vitalink.app.ui.components.Words
import com.vitalink.app.ui.components.SameSizeText
import com.vitalink.app.ui.components.OneLineText
import com.vitalink.app.BuildConfig
import com.vitalink.app.data.api.ApiService
import com.vitalink.app.data.api.SessionManager
import com.vitalink.app.data.model.QuestionnaireResponseInsert
import com.vitalink.app.util.AppLanguage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import javax.inject.Inject

/**
 * Study questionnaires: T1 after 3 months and T2 after 6 months of use, counted from
 * the day Personal Information was first submitted (profiles.profile_completed_at).
 * Same rules and same Supabase table (questionnaire_responses) as the website.
 */
object Questionnaire {
    // TODO: replace with the real Google Form link(s). Keep in step with the website (src/lib/questionnaire.ts).
    private const val PLACEHOLDER_FORM = "https://docs.google.com/forms/d/1OyW7gvsiXLM9__mwBw417eecP7-ENNp0rbhPf8ZmZGA/viewform"

    // Optional: the Google Form question ID to fill with the User ID, e.g. "entry.123456789". Empty = skip.
    private const val USER_ID_ENTRY = ""

    data class Stage(val id: String, val months: Long, val url: String)

    val stages = listOf(
        Stage("T1", 3, PLACEHOLDER_FORM),
        Stage("T2", 6, PLACEHOLDER_FORM),
    )

    private const val PREFS = "questionnaire"
    private const val DEMO_START = "demo_start_millis"
    const val EXTRA_DEMO = "questionnaire_demo"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Once T2 is due, a missed T1 is skipped, so only one questionnaire shows at a time. */
    fun dueStage(start: LocalDate, done: Set<String>, today: LocalDate): Stage? {
        val latest = stages.lastOrNull { !start.plusMonths(it.months).isAfter(today) } ?: return null
        return latest.takeUnless { it.id in done }
    }

    fun formLink(stage: Stage, assignedUserId: String?): String =
        if (USER_ID_ENTRY.isBlank() || assignedUserId.isNullOrBlank()) stage.url
        else stage.url + (if ('?' in stage.url) "&" else "?") + "usp=pp_url&$USER_ID_ENTRY=" + Uri.encode(assignedUserId)

    fun isDoneLocally(context: Context, userId: String, stage: String) =
        prefs(context).getBoolean("$userId.$stage.done", false)

    fun markDoneLocally(context: Context, userId: String, stage: String) =
        prefs(context).edit().putBoolean("$userId.$stage.done", true).apply()

    /** "Remind me tomorrow": no popup until tomorrow. The card on the home page stays. */
    fun snooze(context: Context, userId: String, stage: String, today: LocalDate) =
        prefs(context).edit().putString("$userId.$stage.snooze", today.plusDays(1).toString()).apply()

    fun isSnoozed(context: Context, userId: String, stage: String, today: LocalDate): Boolean {
        val until = prefs(context).getString("$userId.$stage.snooze", null) ?: return false
        return runCatching { LocalDate.parse(until).isAfter(today) }.getOrDefault(false)
    }

    /** Debug builds only, for demos: pretend Personal Information was submitted earlier. */
    fun demoStart(context: Context): LocalDate? {
        if (!BuildConfig.DEBUG) return null
        val millis = prefs(context).getLong(DEMO_START, 0L).takeIf { it > 0 } ?: return null
        return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
    }

    /**
     * Debug builds only. adb shell am start -n com.vitalink.app/.MainActivity --es questionnaire_demo T1
     * T1 = 3 months ago, T2 = 6 months ago, off = back to normal (also forgets this phone's snooze and done marks).
     */
    fun applyDemoIntent(context: Context, intent: Intent?) {
        if (!BuildConfig.DEBUG) return
        val value = intent?.getStringExtra(EXTRA_DEMO) ?: return
        intent.removeExtra(EXTRA_DEMO)
        val today = LocalDate.now()
        val start = when (value.uppercase()) {
            "T1" -> today.minusMonths(3).minusDays(2)
            "T2" -> today.minusMonths(6).minusDays(1)
            else -> null
        }
        val editor = prefs(context).edit().clear()
        if (start != null) editor.putLong(DEMO_START, start.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
        editor.apply()
    }
}

data class QuestionnaireUiState(
    val userId: String = "",
    val assignedUserId: String? = null,
    val stage: Questionnaire.Stage? = null,
    val showPopup: Boolean = false,
    /** After the form is opened, ask whether it was submitted. */
    val askSubmitted: Boolean = false
)

@HiltViewModel
class QuestionnaireViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val session: SessionManager,
    private val api: ApiService
) : ViewModel() {
    private val _state = MutableStateFlow(QuestionnaireUiState())
    val state = _state.asStateFlow()

    fun check() = viewModelScope.launch {
        val userId = session.patientId.first().orEmpty()
        if (userId.isBlank()) return@launch
        val profile = runCatching { api.getProfile("eq.$userId").body()?.firstOrNull() }.getOrNull() ?: return@launch
        if (profile.profile_completed != true) return@launch
        val startedAt = profile.profile_completed_at ?: profile.created_at ?: return@launch
        val today = LocalDate.now()
        val start = Questionnaire.demoStart(context)
            ?: runCatching { OffsetDateTime.parse(startedAt).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate() }.getOrNull()
            ?: return@launch

        // The database is the source of truth, shared with the website. If it cannot be
        // read (offline), use what this phone remembers so the patient is not asked again.
        val done = Questionnaire.stages.filter { Questionnaire.isDoneLocally(context, userId, it.id) }.map { it.id }.toMutableSet()
        runCatching { api.getQuestionnaireResponses("eq.$userId") }.getOrNull()
            ?.takeIf { it.isSuccessful }?.body()?.forEach { row ->
                row.stage?.let { done += it; Questionnaire.markDoneLocally(context, userId, it) }
            }

        val stage = Questionnaire.dueStage(start, done, today)
        _state.value = QuestionnaireUiState(
            userId = userId,
            assignedUserId = session.assignedUserIdOrNull(),
            stage = stage,
            showPopup = stage != null && !Questionnaire.isSnoozed(context, userId, stage.id, today)
        )
    }

    fun formOpened() { _state.value = _state.value.copy(showPopup = true, askSubmitted = true) }

    fun remindTomorrow() {
        val s = _state.value
        s.stage?.let { Questionnaire.snooze(context, s.userId, it.id, LocalDate.now()) }
        _state.value = s.copy(showPopup = false, askSubmitted = false)
    }

    fun submitted() {
        val s = _state.value
        val stage = s.stage ?: return
        Questionnaire.markDoneLocally(context, s.userId, stage.id)
        _state.value = QuestionnaireUiState(userId = s.userId)
        viewModelScope.launch {
            runCatching { api.insertQuestionnaireResponse(QuestionnaireResponseInsert(s.userId, stage.id)) }
        }
    }
}

private suspend fun SessionManager.assignedUserIdOrNull(): String? =
    runCatching { assignedUserId.first() }.getOrNull()?.takeIf { it.isNotBlank() }

private fun stageTitle(stage: Questionnaire.Stage) =
    if (stage.id == "T1") Words("3-month questionnaire", "Soal selidik 3 bulan", "3个月问卷", "3 மாத கேள்வித்தாள்")
    else Words("6-month questionnaire", "Soal selidik 6 bulan", "6个月问卷", "6 மாத கேள்வித்தாள்")

private fun stageText(stage: Questionnaire.Stage) =
    if (stage.id == "T1") Words(
        "You have used MyHFGuard for 3 months. Please take a few minutes to answer a short questionnaire about your experience. It helps us improve the app.",
        "Anda telah menggunakan MyHFGuard selama 3 bulan. Sila luangkan beberapa minit untuk menjawab soal selidik ringkas tentang pengalaman anda. Ia membantu kami menambah baik aplikasi.",
        "您已使用 MyHFGuard 3 个月。请花几分钟回答一份关于使用体验的简短问卷，帮助我们改进应用程序。",
        "நீங்கள் MyHFGuard-ஐ 3 மாதங்களாகப் பயன்படுத்தி வருகிறீர்கள். உங்கள் அனுபவம் பற்றிய சிறிய கேள்வித்தாளுக்குப் பதிலளிக்க சில நிமிடங்கள் ஒதுக்குங்கள். இது செயலியை மேம்படுத்த உதவும்."
    ) else Words(
        "You have used MyHFGuard for 6 months. Please take a few minutes to answer a short questionnaire about your experience. It helps us improve the app.",
        "Anda telah menggunakan MyHFGuard selama 6 bulan. Sila luangkan beberapa minit untuk menjawab soal selidik ringkas tentang pengalaman anda. Ia membantu kami menambah baik aplikasi.",
        "您已使用 MyHFGuard 6 个月。请花几分钟回答一份关于使用体验的简短问卷，帮助我们改进应用程序。",
        "நீங்கள் MyHFGuard-ஐ 6 மாதங்களாகப் பயன்படுத்தி வருகிறீர்கள். உங்கள் அனுபவம் பற்றிய சிறிய கேள்வித்தாளுக்குப் பதிலளிக்க சில நிமிடங்கள் ஒதுக்குங்கள். இது செயலியை மேம்படுத்த உதவும்."
    )

private val Purple = Color(0xFF6D28D9)

/** Home-page card plus a once-a-day popup, until the patient says the form was submitted. */
@Composable
fun QuestionnairePrompt(
    /** False while another popup is open (e.g. the Mi Fitness reminder), so two popups never stack. */
    allowPopup: Boolean = true,
    vm: QuestionnaireViewModel = hiltViewModel()
) {
    val s by vm.state.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.check() }
    val stage = s.stage ?: return

    val fillLabel = AppLanguage.text("Fill in questionnaire", "Isi soal selidik", "填写问卷", "கேள்வித்தாளை நிரப்பவும்")
    val openForm = {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(Questionnaire.formLink(stage, s.assignedUserId)))
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { }
        vm.formOpened()
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Purple.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, Purple.copy(alpha = 0.35f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.Assignment, null, tint = Purple)
                Spacer(Modifier.width(10.dp))
                Column {
                    SameSizeText(stageTitle(stage), fontWeight = FontWeight.Bold, color = Purple)
                    SameSizeText(
                        Words(
                            "Ready to fill in. It takes a few minutes.",
                            "Sedia untuk diisi. Ia mengambil beberapa minit.",
                            "可以填写了，只需几分钟。",
                            "நிரப்பத் தயார். சில நிமிடங்கள் மட்டுமே ஆகும்."
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            Button(
                onClick = openForm,
                modifier = Modifier.sameHeightButton(),
                colors = ButtonDefaults.buttonColors(containerColor = Purple)
            ) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                OneLineText(fillLabel)
            }
        }
    }

    if (s.showPopup && allowPopup) {
        AlertDialog(
            onDismissRequest = vm::remindTomorrow,
            icon = {
                Box(
                    Modifier.size(48.dp).background(Purple.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.AutoMirrored.Filled.Assignment, null, tint = Purple) }
            },
            title = {
                SameSizeText(
                    if (s.askSubmitted) Words(
                        "Have you submitted the questionnaire?", "Adakah anda sudah menghantar soal selidik?",
                        "您已经提交问卷了吗？", "கேள்வித்தாளைச் சமர்ப்பித்துவிட்டீர்களா?"
                    ) else stageTitle(stage),
                    textAlign = TextAlign.Center
                )
            },
            text = {
                SameSizeText(
                    if (s.askSubmitted) Words(
                        "Press the button below after you press Submit in the questionnaire.",
                        "Tekan butang di bawah selepas anda menekan Hantar dalam soal selidik.",
                        "在问卷中按下“提交”后，请按下方按钮。",
                        "கேள்வித்தாளில் சமர்ப்பி அழுத்திய பிறகு கீழே உள்ள பொத்தானை அழுத்தவும்."
                    ) else stageText(stage),
                    textAlign = TextAlign.Center
                )
            },
            confirmButton = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.askSubmitted) {
                        Button(onClick = vm::submitted, Modifier.sameHeightButton(), colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
                            OneLineText(AppLanguage.text("Yes, I have submitted it", "Ya, saya sudah hantar", "是的，我已提交", "ஆம், சமர்ப்பித்துவிட்டேன்"))
                        }
                        OutlinedButton(onClick = vm::remindTomorrow, Modifier.sameHeightButton()) {
                            OneLineText(AppLanguage.text("Not yet, remind me tomorrow", "Belum, ingatkan saya esok", "还没有，明天再提醒我", "இன்னும் இல்லை, நாளை நினைவூட்டவும்"))
                        }
                    } else {
                        Button(onClick = openForm, Modifier.sameHeightButton(), colors = ButtonDefaults.buttonColors(containerColor = Purple)) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            OneLineText(fillLabel)
                        }
                        OutlinedButton(onClick = vm::remindTomorrow, Modifier.sameHeightButton()) {
                            OneLineText(AppLanguage.text("Remind me tomorrow", "Ingatkan saya esok", "明天再提醒我", "நாளை நினைவூட்டவும்"))
                        }
                    }
                }
            }
        )
    }
}
