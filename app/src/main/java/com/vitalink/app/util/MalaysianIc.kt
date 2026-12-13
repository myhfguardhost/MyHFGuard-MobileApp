package com.vitalink.app.util

import java.time.LocalDate

/**
 * Checks a Malaysian MyKad number (YYMMDD-PB-###G) without any network call.
 *
 * It can catch typing mistakes: wrong length, a birth date that does not exist,
 * a place-of-birth code that is never issued, or a birth date that does not
 * match the date of birth on the form. It cannot prove the number belongs to
 * this person; that needs eKYC or a staff check of the real card.
 */
object MalaysianIc {
    sealed class Result {
        /** A valid MyKad. [formatted] is YYMMDD-PB-####. */
        data class MyKad(val formatted: String, val birthDates: List<LocalDate>, val male: Boolean) : Result()
        data class Problem(val kind: Kind) : Result()
    }

    enum class Kind { EMPTY, LENGTH, BIRTH_DATE, PLACE_CODE, DOES_NOT_MATCH_BIRTH_DATE }

    /** Place-of-birth codes that JPN issues: states (01-16, 21-59), abroad (60-68, 71-72, 74-79, 82-93, 98-99). */
    private fun validPlaceCode(code: Int): Boolean =
        code in 1..16 || code in 21..59 || code in 60..68 || code == 71 || code == 72 ||
            code in 74..79 || code in 82..93 || code == 98 || code == 99

    fun check(input: String, birthDate: LocalDate? = null, today: LocalDate = LocalDate.now()): Result {
        val compact = input.trim().replace(" ", "").replace("-", "").uppercase()
        if (compact.isEmpty()) return Result.Problem(Kind.EMPTY)
        if (compact.length != 12 || !compact.all { it.isDigit() }) return Result.Problem(Kind.LENGTH)

        val yy = compact.substring(0, 2).toInt()
        val mm = compact.substring(2, 4).toInt()
        val dd = compact.substring(4, 6).toInt()
        // The year has only two digits, so it can be 19xx or 20xx. Keep the ones that are not in the future.
        val dates = listOf(1900 + yy, 2000 + yy).mapNotNull { year ->
            runCatching { LocalDate.of(year, mm, dd) }.getOrNull()?.takeIf { !it.isAfter(today) }
        }
        if (dates.isEmpty()) return Result.Problem(Kind.BIRTH_DATE)
        if (!validPlaceCode(compact.substring(6, 8).toInt())) return Result.Problem(Kind.PLACE_CODE)
        if (birthDate != null && birthDate !in dates) return Result.Problem(Kind.DOES_NOT_MATCH_BIRTH_DATE)

        val formatted = "${compact.substring(0, 6)}-${compact.substring(6, 8)}-${compact.substring(8)}"
        return Result.MyKad(formatted, dates, male = compact.last().digitToInt() % 2 == 1)
    }

    /**
     * The birth date to fill in from a MyKad, or null when the year could be
     * either 19xx or 20xx (e.g. 25 = 1925 or 2025). Then the patient chooses the
     * date and the check accepts either year.
     */
    fun birthDateIfCertain(result: Result.MyKad): LocalDate? = result.birthDates.singleOrNull()

    /** Shows only the last 4 digits, e.g. ******-**-5678. Anything else that is saved keeps only its last 4 characters. */
    fun masked(ic: String): String {
        val result = check(ic)
        if (result is Result.MyKad) return "******-**-" + result.formatted.takeLast(4)
        val text = ic.trim()
        return "*".repeat((text.length - 4).coerceAtLeast(0)) + text.takeLast(4)
    }

    fun message(kind: Kind): String = when (kind) {
        Kind.EMPTY -> AppLanguage.text(
            "Please enter your IC number.",
            "Sila masukkan nombor IC anda.",
            "请输入您的身份证号码。",
            "உங்கள் அடையாள அட்டை எண்ணை உள்ளிடுங்கள்."
        )
        Kind.LENGTH -> AppLanguage.text(
            "A MyKad number has 12 digits, e.g. 850312-14-5678.",
            "Nombor MyKad mempunyai 12 digit, contoh 850312-14-5678.",
            "MyKad 号码有 12 位数字，例如 850312-14-5678。",
            "MyKad எண்ணில் 12 இலக்கங்கள் உள்ளன, எ.கா. 850312-14-5678."
        )
        Kind.BIRTH_DATE -> AppLanguage.text(
            "The first 6 digits must be your birth date (YYMMDD). Please check them.",
            "6 digit pertama mesti tarikh lahir anda (YYMMDD). Sila semak.",
            "前 6 位数字必须是您的出生日期（年年月月日日），请检查。",
            "முதல் 6 இலக்கங்கள் உங்கள் பிறந்த தேதி (YYMMDD) ஆக இருக்க வேண்டும். சரிபார்க்கவும்."
        )
        Kind.PLACE_CODE -> AppLanguage.text(
            "Digits 7 and 8 (place of birth) are not valid. Please check your IC.",
            "Digit ke-7 dan ke-8 (tempat lahir) tidak sah. Sila semak IC anda.",
            "第 7 和第 8 位数字（出生地代码）不正确，请检查身份证号码。",
            "7, 8 ஆம் இலக்கங்கள் (பிறந்த இடம்) சரியில்லை. உங்கள் அடையாள அட்டையைச் சரிபார்க்கவும்."
        )
        Kind.DOES_NOT_MATCH_BIRTH_DATE -> AppLanguage.text(
            "Your IC number does not match your date of birth. Please check both.",
            "Nombor IC anda tidak sepadan dengan tarikh lahir anda. Sila semak kedua-duanya.",
            "身份证号码与出生日期不一致，请检查两者。",
            "உங்கள் அடையாள அட்டை எண் பிறந்த தேதியுடன் பொருந்தவில்லை. இரண்டையும் சரிபார்க்கவும்."
        )
    }
}
