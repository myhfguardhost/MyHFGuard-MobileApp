package com.vitalink.app.util

object MedicationTimeWords {
    private enum class Time { NOON, NIGHT, BOTH }

    private val shown = mapOf(
        AppLanguageCode.ENGLISH to mapOf(Time.NOON to "noon", Time.NIGHT to "night", Time.BOTH to "noon & night"),
        AppLanguageCode.MALAY to mapOf(Time.NOON to "tengah hari", Time.NIGHT to "malam", Time.BOTH to "tengah hari dan malam"),
        AppLanguageCode.MANDARIN to mapOf(Time.NOON to "中午", Time.NIGHT to "晚上", Time.BOTH to "中午和晚上"),
        AppLanguageCode.TAMIL to mapOf(Time.NOON to "மதியம்", Time.NIGHT to "இரவு", Time.BOTH to "மதியம் மற்றும் இரவு")
    )

    private const val LATIN_NOON = "noon|morning|tengah\\s*hari|pagi"
    private const val LATIN_NIGHT = "night|evening|malam"
    private const val CHINESE_NOON = "中午|早上|早晨"
    private const val CHINESE_NIGHT = "晚上|傍晚"
    private const val TAMIL_NOON = "மதியம்|காலை"
    private const val TAMIL_NIGHT = "இரவு|மாலை"
    private const val START = "(?<![\\p{L}\\p{M}])"
    private const val END = "(?![\\p{L}\\p{M}])"

    private val both = Regex(
        "$START(?:(?:$LATIN_NOON)\\s*(?:&|\\band\\b|\\bdan\\b)\\s*(?:$LATIN_NIGHT)|both|kedua-dua(?:nya)?|(?:$TAMIL_NOON)\\s*(?:&|மற்றும்)\\s*(?:$TAMIL_NIGHT))$END|(?:$CHINESE_NOON)\\s*(?:&|和|及)\\s*(?:$CHINESE_NIGHT)",
        RegexOption.IGNORE_CASE
    )
    private val noon = Regex("$START(?:$LATIN_NOON|$TAMIL_NOON)$END|$CHINESE_NOON", RegexOption.IGNORE_CASE)
    private val night = Regex("$START(?:$LATIN_NIGHT|$TAMIL_NIGHT)$END|$CHINESE_NIGHT", RegexOption.IGNORE_CASE)
    private val any = Regex("${both.pattern}|${noon.pattern}|${night.pattern}", RegexOption.IGNORE_CASE)
    private val filler = Regex("\\b(?:and|dan|at)\\b|மற்றும்|[\\s&+/.()（）和及]", RegexOption.IGNORE_CASE)
    private val separators = charArrayOf('|', ',', ';', '｜', '，', '；', '、')

    fun forDisplay(text: String, language: AppLanguageCode = AppLanguage.current): String =
        replaceTimes(text) { found ->
            val time = when {
                both.matches(found) -> Time.BOTH
                noon.matches(found) -> Time.NOON
                else -> Time.NIGHT
            }
            shown.getValue(language).getValue(time)
        }

    fun slotName(slot: String, language: AppLanguageCode = AppLanguage.current): String =
        shown.getValue(language).getValue(if (slot == MedicationTiming.NIGHT) Time.NIGHT else Time.NOON)

    fun withSlot(name: String, dosage: String, slot: String, language: AppLanguageCode = AppLanguage.current): String {
        val medicine = medicineOnly(name, dosage, language)
        return if (hasOwnTimes(name, dosage)) medicine else "$medicine · ${slotName(slot, language)}"
    }

    fun medicineOnly(name: String, dosage: String, language: AppLanguageCode = AppLanguage.current): String {
        val full = listOf(name, dosage).filter(String::isNotBlank).joinToString(", ")
        if (hasOwnTimes(name, dosage)) return forDisplay(full, language)
        return replaceTimes(full) { "" }
            .replace(Regex("[(（][\\s,，、;&+/和及]*[)）]"), "")
            .replace(Regex("[(（]\\s+"), "(")
            .split(',', '，')
            .map { it.trim() }
            .filter(String::isNotEmpty)
            .joinToString(" · ")
            .ifBlank { full }
    }

    private fun hasOwnTimes(name: String, dosage: String): Boolean =
        listOf(name, dosage).all { part -> Regex("[(（]([^)）]*)[)）]").findAll(part).any { any.containsMatchIn(it.groupValues[1]) } }

    fun withPlainPunctuation(text: String): String =
        text.replace('｜', '|').replace('，', ',').replace('；', ';').replace('（', '(').replace('）', ')')

    private fun replaceTimes(text: String, word: (String) -> String): String =
        text.split("\n").joinToString("\n") { line ->
            any.replace(line) { match -> if (isTime(line, match.range)) word(match.value) else match.value }
        }

    private fun isTime(line: String, range: IntRange): Boolean {
        val before = line.substring(0, range.first)
        val after = line.substring(range.last + 1)
        if (before.lastIndexOfAny(charArrayOf('(', '（')) > before.lastIndexOfAny(charArrayOf(')', '）'))) return true

        val fieldStart = before.lastIndexOfAny(separators)
        val fieldEnd = after.indexOfAny(separators).let { if (it < 0) after.length else it }
        if (!onlyTimes(after.substring(0, fieldEnd))) return false
        return before.any(Char::isDigit) || (fieldStart >= 0 && onlyTimes(before.substring(fieldStart + 1)))
    }

    private fun onlyTimes(text: String): Boolean = filler.replace(any.replace(text, ""), "").isEmpty()
}
