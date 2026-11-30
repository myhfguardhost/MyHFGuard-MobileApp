package com.vitalink.app.util

import java.util.Locale
import kotlin.math.abs

/**
 * Checks a scanned weight against the patient's last known weight.
 * OCR on scale displays often drops the decimal point (65.4 -> 654) or misreads a digit,
 * so a reading far from the last weight is flagged for the patient to check.
 */
object WeightScanCheck {
    /** A scanned weight further than this from the last weight is flagged. */
    const val MAX_DIFFERENCE_KG = 5.0

    data class Result(
        val valueKg: Double,
        val scannedKg: Double,
        val referenceKg: Double?,
        val decimalFixed: Boolean,
        val needsCheck: Boolean
    )

    fun check(scannedKg: Double, referenceKg: Double?): Result {
        val reference = referenceKg?.takeIf { it in 20.0..300.0 }
        if (reference == null) {
            return Result(scannedKg, scannedKg, null, decimalFixed = false, needsCheck = scannedKg !in 20.0..300.0)
        }
        if (abs(scannedKg - reference) <= MAX_DIFFERENCE_KG) {
            return Result(scannedKg, scannedKg, reference, decimalFixed = false, needsCheck = false)
        }
        // A missing decimal point makes the reading 10x or 100x too large.
        val fixed = listOf(scannedKg / 10, scannedKg / 100)
            .firstOrNull { it in 20.0..300.0 && abs(it - reference) <= MAX_DIFFERENCE_KG }
        if (fixed != null) {
            return Result(round1(fixed), scannedKg, reference, decimalFixed = true, needsCheck = true)
        }
        return Result(scannedKg, scannedKg, reference, decimalFixed = false, needsCheck = true)
    }

    fun message(result: Result): String? {
        if (!result.needsCheck) return null
        val scanned = format(result.scannedKg)
        val reference = result.referenceKg?.let { format(it) }
        return when {
            result.decimalFixed -> AppLanguage.text(
                "The scan read $scanned, so it was changed to ${format(result.valueKg)} kg. Please check it matches your scale.",
                "Imbasan membaca $scanned, jadi ia ditukar kepada ${format(result.valueKg)} kg. Sila semak ia sama dengan penimbang anda.",
                "识别结果是 $scanned，已改为 ${format(result.valueKg)} 公斤。请核对是否与体重秤一致。",
                "ஸ்கேன் $scanned எனப் படித்தது, எனவே ${format(result.valueKg)} கி.கி. என மாற்றப்பட்டது. உங்கள் எடை அளவியுடன் பொருந்துகிறதா எனச் சரிபார்க்கவும்."
            )
            reference != null -> AppLanguage.text(
                "The scan read $scanned kg, but your last weight was $reference kg. Please check the number on your scale before saving.",
                "Imbasan membaca $scanned kg, tetapi berat terakhir anda $reference kg. Sila semak nombor pada penimbang sebelum simpan.",
                "识别结果是 $scanned 公斤，但您上次的体重是 $reference 公斤。保存前请核对体重秤上的数字。",
                "ஸ்கேன் $scanned கி.கி. எனப் படித்தது, ஆனால் உங்கள் கடைசி எடை $reference கி.கி. சேமிக்கும் முன் எடை அளவியில் உள்ள எண்ணைச் சரிபார்க்கவும்."
            )
            else -> AppLanguage.text(
                "The scan read $scanned kg, which looks wrong. Please check the number on your scale.",
                "Imbasan membaca $scanned kg, yang kelihatan salah. Sila semak nombor pada penimbang anda.",
                "识别结果是 $scanned 公斤，看起来不对。请核对体重秤上的数字。",
                "ஸ்கேன் $scanned கி.கி. எனப் படித்தது, இது தவறாகத் தெரிகிறது. உங்கள் எடை அளவியில் உள்ள எண்ணைச் சரிபார்க்கவும்."
            )
        }
    }

    fun format(kg: Double): String = String.format(Locale.US, "%.2f", kg).trimEnd('0').trimEnd('.')

    private fun round1(value: Double): Double = Math.round(value * 10) / 10.0
}
