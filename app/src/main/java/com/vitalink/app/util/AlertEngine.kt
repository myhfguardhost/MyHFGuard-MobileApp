package com.vitalink.app.util

import com.vitalink.app.data.model.PatientSummary

enum class AlertLevel { GREEN, YELLOW, RED }

data class AlertResult(val level: AlertLevel, val title: String, val message: String, val reasons: List<String>)

object AlertEngine {
    private fun t(en: String, ms: String, zh: String, ta: String): String = AppLanguage.text(en, ms, zh, ta)

    fun evaluate(summary: PatientSummary?): AlertResult {
        if (summary == null) return AlertResult(
            AlertLevel.GREEN,
            t("Green / Stable", "Hijau / Stabil", "绿色 / 稳定", "பச்சை / நிலையானது"),
            t("No red or yellow condition is found.", "Tiada keadaan merah atau kuning dikesan.", "未发现红色或黄色情况。", "சிவப்பு அல்லது மஞ்சள் நிலை எதுவும் இல்லை."),
            emptyList()
        )

        val bp = summary.latestBp
        val sys = bp?.systolic
        val dia = bp?.diastolic
        val pulse = bp?.pulse
        val hr = summary.avgHr?.toInt()
        val spo2 = summary.avgSpo2?.takeIf { it in 1..100 }
        val weight = summary.latestWeight
        val baselineWeight = summary.baselineWeight
        val previousWeight = summary.previousWeight
        val recentGain = summary.recentWeightGainKg
        val red = mutableListOf<String>()
        val yellow = mutableListOf<String>()

        if (sys != null && (sys >= 180 || sys < 80)) red += t(
            "Systolic BP is $sys mmHg (Normal: 80 - 139 mmHg)",
            "Tekanan darah sistolik ialah $sys mmHg (Normal: 80 - 139 mmHg)",
            "收缩压为 $sys mmHg（正常：80 - 139 mmHg）",
            "சிஸ்டாலிக் இரத்த அழுத்தம் $sys mmHg (இயல்பு: 80 - 139 mmHg)"
        )
        if (dia != null && (dia >= 120 || dia < 50)) red += t(
            "Diastolic BP is $dia mmHg (Normal: 50 - 89 mmHg)",
            "Tekanan darah diastolik ialah $dia mmHg (Normal: 50 - 89 mmHg)",
            "舒张压为 $dia mmHg（正常：50 - 89 mmHg）",
            "டயஸ்டாலிக் இரத்த அழுத்தம் $dia mmHg (இயல்பு: 50 - 89 mmHg)"
        )
        if (pulse != null && (pulse < 50 || pulse > 150)) red += t(
            "Pulse is $pulse bpm (Normal: 50 - 150 bpm)",
            "Nadi ialah $pulse bpm (Normal: 50 - 150 bpm)",
            "脉搏为 $pulse bpm（正常：50 - 150 bpm）",
            "நாடித்துடிப்பு $pulse bpm (இயல்பு: 50 - 150 bpm)"
        )
        if (hr != null && (hr < 50 || hr > 150)) red += t(
            "Heart rate is $hr bpm (Normal: 50 - 150 bpm)",
            "Denyutan jantung ialah $hr bpm (Normal: 50 - 150 bpm)",
            "心率为 $hr bpm（正常：50 - 150 bpm）",
            "இதயத் துடிப்பு $hr bpm (இயல்பு: 50 - 150 bpm)"
        )
        if (spo2 != null && spo2 < 90) red += t(
            "SpO₂ is $spo2% (Normal: 95 - 100%)",
            "SpO₂ ialah $spo2% (Normal: 95 - 100%)",
            "血氧为 $spo2%（正常：95 - 100%）",
            "SpO₂ $spo2% (இயல்பு: 95 - 100%)"
        )
        if (recentGain != null && recentGain >= 3.0) red += t("Weight increased ${"%.1f".format(recentGain)} kg recently", "Berat meningkat ${"%.1f".format(recentGain)} kg baru-baru ini", "体重最近增加了 ${"%.1f".format(recentGain)} 公斤", "சமீபத்தில் எடை ${"%.1f".format(recentGain)} கி.கி. அதிகரித்துள்ளது")
        if (weight != null && baselineWeight != null && weight - baselineWeight >= 5.0) red += t("Weight is ${"%.1f".format(weight - baselineWeight)} kg above baseline", "Berat adalah ${"%.1f".format(weight - baselineWeight)} kg melebihi garis dasar", "体重比基准值高 ${"%.1f".format(weight - baselineWeight)} 公斤", "எடை அடிப்படையை விட ${"%.1f".format(weight - baselineWeight)} கி.கி. அதிகம்")

        if (sys != null && sys in 140..179) yellow += t(
            "High systolic BP: $sys mmHg (Normal: 80 - 139 mmHg)",
            "Tekanan darah sistolik tinggi: $sys mmHg (Normal: 80 - 139 mmHg)",
            "收缩压偏高：$sys mmHg（正常：80 - 139 mmHg）",
            "அதிக சிஸ்டாலிக் இரத்த அழுத்தம்: $sys mmHg (இயல்பு: 80 - 139 mmHg)"
        )
        if (dia != null && dia in 90..119) yellow += t(
            "High diastolic BP: $dia mmHg (Normal: 50 - 89 mmHg)",
            "Tekanan darah diastolik tinggi: $dia mmHg (Normal: 50 - 89 mmHg)",
            "舒张压偏高：$dia mmHg（正常：50 - 89 mmHg）",
            "அதிக டயஸ்டாலிக் இரத்த அழுத்தம்: $dia mmHg (இயல்பு: 50 - 89 mmHg)"
        )
        if (hr != null && (hr < 60 || hr > 100)) yellow += t(
            "Heart rate is $hr bpm (Normal: 60 - 100 bpm)",
            "Denyutan jantung ialah $hr bpm (Normal: 60 - 100 bpm)",
            "心率为 $hr bpm（正常：60 - 100 bpm）",
            "இதயத் துடிப்பு $hr bpm (இயல்பு: 60 - 100 bpm)"
        )
        if (pulse != null && (pulse < 60 || pulse > 100)) yellow += t(
            "Pulse is $pulse bpm (Normal: 60 - 100 bpm)",
            "Nadi ialah $pulse bpm (Normal: 60 - 100 bpm)",
            "脉搏为 $pulse bpm（正常：60 - 100 bpm）",
            "நாடித்துடிப்பு $pulse bpm (இயல்பு: 60 - 100 bpm)"
        )
        if (spo2 != null && spo2 < 95) yellow += t(
            "SpO₂ is $spo2% (Normal: 95 - 100%)",
            "SpO₂ ialah $spo2% (Normal: 95 - 100%)",
            "血氧为 $spo2%（正常：95 - 100%）",
            "SpO₂ $spo2% (இயல்பு: 95 - 100%)"
        )
        if (previousWeight != null && weight != null && weight - previousWeight >= 1.5) yellow += t("Weight increased ${"%.1f".format(weight - previousWeight)} kg since previous reading", "Berat meningkat ${"%.1f".format(weight - previousWeight)} kg sejak bacaan sebelumnya", "体重比上次读数增加了 ${"%.1f".format(weight - previousWeight)} 公斤", "முந்தைய அளவை விட எடை ${"%.1f".format(weight - previousWeight)} கி.கி. அதிகரித்துள்ளது")
        if (recentGain != null && recentGain >= 2.0) yellow += t("Weight increased ${"%.1f".format(recentGain)} kg over several days", "Berat meningkat ${"%.1f".format(recentGain)} kg dalam beberapa hari", "体重在几天内增加了 ${"%.1f".format(recentGain)} 公斤", "சில நாட்களில் எடை ${"%.1f".format(recentGain)} கி.கி. அதிகரித்துள்ளது")
        if (weight != null && baselineWeight != null && weight - baselineWeight >= 3.0) yellow += t("Weight is ${"%.1f".format(weight - baselineWeight)} kg above baseline", "Berat adalah ${"%.1f".format(weight - baselineWeight)} kg melebihi garis dasar", "体重比基准值高 ${"%.1f".format(weight - baselineWeight)} 公斤", "எடை அடிப்படையை விட ${"%.1f".format(weight - baselineWeight)} கி.கி. அதிகம்")
        if (summary.baselineSystolic != null && sys != null && sys - summary.baselineSystolic >= 20) yellow += t("Systolic BP is ${sys - summary.baselineSystolic} mmHg above baseline", "Tekanan darah sistolik ${sys - summary.baselineSystolic} mmHg melebihi garis dasar", "收缩压比基准值高 ${sys - summary.baselineSystolic} mmHg", "சிஸ்டாலிக் இரத்த அழுத்தம் அடிப்படையை விட ${sys - summary.baselineSystolic} mmHg அதிகம்")
        if (summary.baselineHeartRate != null && hr != null && kotlin.math.abs(hr - summary.baselineHeartRate) >= 20) yellow += t("Heart rate differs from baseline by ${kotlin.math.abs(hr - summary.baselineHeartRate)} bpm", "Denyutan jantung berbeza ${kotlin.math.abs(hr - summary.baselineHeartRate)} bpm daripada garis dasar", "心率与基准值相差 ${kotlin.math.abs(hr - summary.baselineHeartRate)} bpm", "இதயத் துடிப்பு அடிப்படையிலிருந்து ${kotlin.math.abs(hr - summary.baselineHeartRate)} bpm வேறுபடுகிறது")
        if ((summary.steps ?: Long.MAX_VALUE) < 3000L) yellow += t("Steps today are below 3000", "Langkah hari ini kurang daripada 3000", "今天步数少于 3000", "இன்றைய அடிகள் 3000க்குக் குறைவு")
        if ((summary.daysWithoutWeightLogThisWeek ?: 0) >= 4) yellow += t("4 or more days without weight log this week", "4 hari atau lebih tanpa rekod berat minggu ini", "本周有 4 天或以上没有记录体重", "இந்த வாரம் 4 அல்லது அதற்கு மேற்பட்ட நாட்கள் எடை பதிவு இல்லை")
        if ((summary.daysWithoutSymptomLogThisWeek ?: 0) >= 4) yellow += t("4 or more days without symptom log this week", "4 hari atau lebih tanpa rekod simptom minggu ini", "本周有 4 天或以上没有记录症状", "இந்த வாரம் 4 அல்லது அதற்கு மேற்பட்ட நாட்கள் அறிகுறி பதிவு இல்லை")

        return when {
            red.isNotEmpty() -> AlertResult(
                AlertLevel.RED,
                t("Red / Critical Alert", "Merah / Amaran Kritikal", "红色 / 严重警报", "சிவப்பு / முக்கிய எச்சரிக்கை"),
                t("This reading is high risk. Please rest now and notify your healthcare provider.", "Bacaan ini berisiko tinggi. Sila berehat sekarang dan maklumkan kepada penyedia kesihatan anda.", "此读数风险较高。请立即休息并通知您的医护人员。", "இந்த அளவு அதிக அபாயம் கொண்டது. இப்போதே ஓய்வெடுத்து உங்கள் மருத்துவரிடம் தெரிவிக்கவும்."),
                red
            )
            yellow.isNotEmpty() -> AlertResult(
                AlertLevel.YELLOW,
                t("Yellow / Warning Alert", "Kuning / Amaran", "黄色 / 警告", "மஞ்சள் / எச்சரிக்கை"),
                t("Monitor closely and continue daily check-in.", "Pantau dengan teliti dan teruskan pemeriksaan harian.", "请密切留意，并继续每日检查。", "கவனமாகக் கண்காணித்து தினசரி சரிபார்ப்பைத் தொடரவும்."),
                yellow
            )
            else -> AlertResult(
                AlertLevel.GREEN,
                t("Green / Stable", "Hijau / Stabil", "绿色 / 稳定", "பச்சை / நிலையானது"),
                t("No red or yellow condition is found.", "Tiada keadaan merah atau kuning dikesan.", "未发现红色或黄色情况。", "சிவப்பு அல்லது மஞ்சள் நிலை எதுவும் இல்லை."),
                emptyList()
            )
        }
    }
}
