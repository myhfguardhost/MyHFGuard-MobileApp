package com.vitalink.app.util

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reads the seven-segment numbers shown on weight scales and blood pressure
 * monitors (the "calculator" digits made of 7 short bars).
 *
 * General text OCR (ML Kit) is trained on printed letters and often misreads
 * these digits: the gaps between bars split one digit into pieces, 1/7, 8/0 and
 * 5/6 get mixed up, and the decimal point is lost. This reader instead finds each
 * digit and checks which of its 7 bars are lit.
 *
 * Steps: shrink the image, make black-and-white versions with several
 * thresholds (dark digits on a light screen and light digits on a dark screen,
 * with and without correcting uneven light), straighten slanted digits, join the
 * bars of each digit, decode each digit, then group digits into numbers.
 * Every black-and-white version "votes"; a number is only returned when the
 * votes agree, so an unclear photo gives no reading rather than a wrong one.
 *
 * Pure Kotlin with no Android classes, so it can be tested on a computer
 * (see tools/SevenSegmentReaderSelfTest.kt).
 */
internal object SevenSegmentReader {

    class GreyImage(val width: Int, val height: Int, val pixels: IntArray) {
        init {
            require(width > 0 && height > 0 && pixels.size >= width * height)
        }
    }

    data class Digit(val value: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val error: Double, val votes: Int = 1) {
        val height: Int get() = bottom - top
    }

    /** Digits next to each other on one line, with the position of a decimal point if one was seen. */
    class NumberRun(val digits: List<Digit>, val decimalAfter: Int?) {
        val left = digits.first().left
        val right = digits.last().right
        val top = digits.minOf { it.top }
        val bottom = digits.maxOf { it.bottom }
        val height = bottom - top
        val centerY = (top + bottom) / 2.0
        val error = digits.sumOf { it.error }
        val integer: Int get() = digits.fold(0) { total, digit -> total * 10 + digit.value }
        val text: String
            get() = buildString {
                digits.forEachIndexed { index, digit ->
                    append(digit.value)
                    if (decimalAfter == index) append('.')
                }
            }
    }

    /** votes = how many black-and-white versions read this value; total = how many were tried. */
    data class WeightReading(val kg: Double, val votes: Int, val total: Int)
    data class BloodPressureReading(val systolic: Int, val diastolic: Int, val pulse: Int, val votes: Int, val total: Int)

    private const val WORK_SIZE = 480
    /** Quick (live) reading: first check after this many versions, then every few versions. */
    private const val QUICK_FIRST_CHECK = 6
    private const val QUICK_CHECK_EVERY = 2
    /** Two whole digits above each other are kept apart when the smaller is at least this part of the larger. */
    private const val COMPLETE_RATIO = 0.2
    private val THRESHOLD_FACTORS = doubleArrayOf(0.75, 1.0, 1.35)
    /** At least this many black-and-white versions must read the same value. */
    private const val MIN_VOTES = 2
    /**
     * Smallest digit looked at, as a part of the picture height. The pulse on a blood pressure
     * monitor is smaller than SYS/DIA (about 7% of a photo of the whole monitor).
     */
    private const val MIN_DIGIT_HEIGHT = 0.05

    /** Set only by the computer test, to print what the reader sees. */
    internal var debugLog: ((String) -> Unit)? = null

    // Segment order: top, upper-left, upper-right, middle, lower-left, lower-right, bottom.
    private val patterns: List<Pair<Int, IntArray>> = listOf(
        0 to intArrayOf(1, 1, 1, 0, 1, 1, 1),
        2 to intArrayOf(1, 0, 1, 1, 1, 0, 1),
        3 to intArrayOf(1, 0, 1, 1, 0, 1, 1),
        4 to intArrayOf(0, 1, 1, 1, 0, 1, 0),
        5 to intArrayOf(1, 1, 0, 1, 0, 1, 1),
        6 to intArrayOf(1, 1, 0, 1, 1, 1, 1),
        6 to intArrayOf(0, 1, 0, 1, 1, 1, 1), // 6 without the top bar
        7 to intArrayOf(1, 0, 1, 0, 0, 1, 0),
        7 to intArrayOf(1, 1, 1, 0, 0, 1, 0), // 7 with the upper-left bar
        8 to intArrayOf(1, 1, 1, 1, 1, 1, 1),
        9 to intArrayOf(1, 1, 1, 1, 0, 1, 1),
        9 to intArrayOf(1, 1, 1, 1, 0, 1, 0)  // 9 without the bottom bar
    )

    // Where each bar sits inside a straightened digit box (left, top, right, bottom as parts of the box).
    private val zones = arrayOf(
        doubleArrayOf(0.22, 0.00, 0.78, 0.17),
        doubleArrayOf(0.00, 0.12, 0.30, 0.42),
        doubleArrayOf(0.70, 0.12, 1.00, 0.42),
        doubleArrayOf(0.22, 0.42, 0.78, 0.58),
        doubleArrayOf(0.00, 0.58, 0.30, 0.88),
        doubleArrayOf(0.70, 0.58, 1.00, 0.88),
        doubleArrayOf(0.22, 0.83, 0.78, 1.00)
    )

    // ------------------------------------------------------------------ results

    /**
     * workSize: the image is shrunk to this many pixels on its longest side (smaller is faster).
     * quick: for live camera frames. Stops before all black-and-white versions are read once
     * two checks in a row give the same answer (see [readStoppingEarly]).
     */
    fun readWeight(image: GreyImage, workSize: Int = WORK_SIZE, quick: Boolean = false): WeightReading? =
        readStoppingEarly(image, workSize, quick) { runs, total ->
            val best = runs.mapNotNull { run -> weightOf(run)?.let { run to it } }.maxByOrNull { it.first.height }
            best?.let { WeightReading(it.second, it.first.digits.minOf { d -> d.votes }, total) }
        }

    fun readBloodPressure(image: GreyImage, workSize: Int = WORK_SIZE, quick: Boolean = false): BloodPressureReading? =
        readStoppingEarly(image, workSize, quick) { runs, total ->
            bloodPressureOf(runs)?.let { (sys, dia, pulse) ->
                val votes = runs.filter { it.integer in setOf(sys, dia, pulse) }.flatMap { it.digits }.minOfOrNull { it.votes } ?: 0
                BloodPressureReading(sys, dia, pulse, votes, total)
            }
        }

    /**
     * Reads the versions one by one. Without [quick], all of them are read and combined.
     * With [quick], the combined answer is checked after [QUICK_FIRST_CHECK] versions and then
     * every [QUICK_CHECK_EVERY]; it stops when two checks in a row give the same answer.
     * Each reading is compared by its value only (not by vote counts).
     */
    private fun <R : Any> readStoppingEarly(
        image: GreyImage,
        workSize: Int,
        quick: Boolean,
        answer: (List<NumberRun>, Int) -> R?
    ): R? {
        val done = mutableListOf<VariantResult>()
        var previous: Any? = null
        for (variant in variantSequence(image, workSize)) {
            done += variant
            if (quick && done.size >= QUICK_FIRST_CHECK && (done.size - QUICK_FIRST_CHECK) % QUICK_CHECK_EVERY == 0) {
                val current = answer(combine(done), done.size)
                val key = current?.let(::valueOf)
                if (key != null && key == previous) return current
                previous = key
            }
        }
        return answer(combine(done), done.size)
    }

    private fun valueOf(reading: Any): Any = when (reading) {
        is WeightReading -> reading.kg
        is BloodPressureReading -> Triple(reading.systolic, reading.diastolic, reading.pulse)
        else -> reading
    }

    /**
     * Turns one line of digits into kilograms, or null if it does not look like a body weight.
     * Scales show one decimal (72.5) or two (53.95, e.g. Swiss Thomas body-fat scales).
     * If the small point was missed: 725 is read as 72.5; 4 digits are read as the one of
     * 539.5 / 53.95 that is a body weight (both possible: no reading); 5 digits as 100.25.
     * 2 digits ("72") are refused, because the last digit may simply not have been read.
     */
    private fun weightOf(run: NumberRun): Double? {
        val count = run.digits.size
        if (count !in 2..5 || run.digits.first().value == 0 || run.error > 1.2) return null
        fun body(value: Double) = value.takeIf { it in 20.0..300.0 }
        // Two-decimal scales count in steps of 0.05 kg, so the last digit is 0 or 5. Anything
        // else is usually the "k" of "kg" read as an extra "1" after a one-decimal weight.
        fun twoDecimals() = if (run.digits.last().value % 5 == 0) body(run.integer / 100.0) else null
        if (run.decimalAfter != null) {
            val fraction = count - (run.decimalAfter + 1)
            return when (fraction) {
                1 -> body(run.integer / 10.0)
                2 -> twoDecimals()
                else -> null
            }
        }
        return when (count) {
            3 -> body(run.integer / 10.0)
            4 -> {
                val one = body(run.integer / 10.0)
                val two = twoDecimals()
                if (one != null && two != null) null else one ?: two
            }
            5 -> twoDecimals()
            else -> null
        }
    }

    /** SYS, DIA and pulse are the biggest numbers on the screen, from top to bottom. */
    private fun bloodPressureOf(runs: List<NumberRun>): Triple<Int, Int, Int>? {
        val numbers = runs.filter { run ->
            run.digits.size in 2..3 && run.digits.first().value != 0 && run.error <= 1.2 && run.integer in 30..260
        }
        if (numbers.size < 3) return null
        val tallest = numbers.maxOf { it.height }
        val big = numbers.filter { it.height >= tallest * 0.35 }.sortedBy { it.centerY }
        var best: Triple<Int, Int, Int>? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var tie = false
        for (i in big.indices) for (j in i + 1 until big.size) for (k in j + 1 until big.size) {
            val sys = big[i]; val dia = big[j]; val pulse = big[k]
            if (!differentRows(sys, dia) || !differentRows(dia, pulse)) continue
            if (sys.integer !in 60..260 || dia.integer !in 30..160 || pulse.integer !in 30..220) continue
            if (sys.integer <= dia.integer) continue
            // The three numbers are right-aligned in one column. A number further left in the
            // pulse row is the memory count or date, not the pulse.
            if (!rightAligned(sys, dia) || !rightAligned(dia, pulse)) continue
            // SYS and DIA are the two largest numbers; pulse may be smaller.
            val score = sys.height + dia.height + pulse.height * 0.6 - (sys.error + dia.error + pulse.error) * 4
            val triple = Triple(sys.integer, dia.integer, pulse.integer)
            when {
                score > bestScore + 0.5 -> { best = triple; bestScore = score; tie = false }
                score >= bestScore - 0.5 && triple != best -> tie = true
            }
        }
        return if (tie) null else best
    }

    /** The right ends of two numbers are close (within about one digit width of the larger). */
    private fun rightAligned(a: NumberRun, b: NumberRun): Boolean {
        val digitWidth = max((a.right - a.left).toDouble() / a.digits.size, (b.right - b.left).toDouble() / b.digits.size)
        return abs(a.right - b.right) <= digitWidth * 0.9
    }

    private fun differentRows(upper: NumberRun, lower: NumberRun): Boolean =
        lower.centerY - upper.centerY >= min(upper.height, lower.height) * 0.6

    // --------------------------------------------------------------- reading

    /** What one black-and-white version saw, with positions in the original (not straightened) image. */
    private class VariantResult(val digits: List<Digit>, val dots: List<Group>, val runs: List<NumberRun>)

    /** Every black-and-white version of the image, each read into lines of digits (for testing). */
    fun readAllVariants(image: GreyImage): List<List<NumberRun>> = readVariants(image).map { it.runs }

    private fun readVariants(image: GreyImage, workSize: Int = WORK_SIZE): List<VariantResult> =
        variantSequence(image, workSize).toList()

    /** The versions are read one at a time, so a quick read can stop early. */
    private fun variantSequence(image: GreyImage, workSize: Int): Sequence<VariantResult> {
        val small = smooth(resize(image, workSize))
        // Each version: try the slant measured from its strokes and upright digits,
        // and keep the one that reads the most.
        return masks(small).asSequence().map { mask ->
            val options = (measuredSlants(mask, small.width, small.height) + 0.0).distinct()
            options.map { readRuns(mask, small.width, small.height, it) }
                .maxByOrNull { result -> result.digits.sumOf { it.height } }!!
        }
    }

    private class Spot(val digit: Digit, val variant: Int) {
        val cx = (digit.left + digit.right) / 2.0
        val cy = (digit.top + digit.bottom) / 2.0
    }

    /**
     * Combines the versions digit by digit. A digit is kept when at least MIN_VOTES
     * versions saw the same value at the same place and the others mostly agree.
     * A number that has an unsure digit in it or right next to it is dropped,
     * so a missed or disputed digit gives no reading instead of a wrong one.
     */
    private fun combine(variants: List<VariantResult>): List<NumberRun> {
        val clusters = mutableListOf<MutableList<Spot>>()
        variants.forEachIndexed { variant, result ->
            result.digits.forEach { digit ->
                val spot = Spot(digit, variant)
                val home = clusters.firstOrNull { cluster ->
                    val first = cluster.first()
                    val h = max(first.digit.height, digit.height).toDouble()
                    cluster.none { it.variant == variant } &&
                        abs(first.cx - spot.cx) <= h * 0.3 && abs(first.cy - spot.cy) <= h * 0.25 &&
                        min(first.digit.height, digit.height) >= h * 0.75
                }
                if (home != null) home += spot else clusters += mutableListOf(spot)
            }
        }
        val agreed = mutableListOf<Digit>()
        val unsure = mutableListOf<Digit>()
        clusters.forEach { cluster ->
            val counts = cluster.groupingBy { it.digit.value }.eachCount().entries.sortedByDescending { it.value }
            val top = counts.first()
            val second = counts.getOrNull(1)?.value ?: 0
            val spots = cluster.filter { it.digit.value == top.key }
            val merged = Digit(
                top.key,
                spots.map { it.digit.left }.average().roundToInt(),
                spots.map { it.digit.top }.average().roundToInt(),
                spots.map { it.digit.right }.average().roundToInt(),
                spots.map { it.digit.bottom }.average().roundToInt(),
                spots.map { it.digit.error }.average(),
                top.value
            )
            if (top.value >= MIN_VOTES && top.value >= second * 3) agreed += merged else unsure += merged
        }
        // Decimal points seen by at least two versions.
        val dotClusters = mutableListOf<MutableList<kotlin.Pair<Group, Int>>>()
        variants.forEachIndexed { variant, result ->
            result.dots.forEach { dot ->
                val home = dotClusters.firstOrNull { cluster ->
                    val first = cluster.first().first
                    cluster.none { it.second == variant } &&
                        abs((first.left + first.right) - (dot.left + dot.right)) <= max(first.width, dot.width) * 2 &&
                        abs((first.top + first.bottom) - (dot.top + dot.bottom)) <= max(first.height, dot.height) * 2
                }
                if (home != null) home += dot to variant else dotClusters += mutableListOf(dot to variant)
            }
        }
        val dots = dotClusters.filter { it.size >= MIN_VOTES }.map { it.first().first }

        val runs = buildRuns(agreed, dots).filter { run ->
            unsure.none { doubt ->
                val ratio = min(doubt.height, run.height).toDouble() / max(doubt.height, run.height)
                val overlapY = min(doubt.bottom, run.bottom) - max(doubt.top, run.top)
                // Same size and on the same line as the number's digits (a screen border is taller).
                ratio >= 0.6 && overlapY >= min(doubt.height, run.height) * 0.5 &&
                    abs(doubt.top - run.top) <= run.height * 0.2 && abs(doubt.bottom - run.bottom) <= run.height * 0.2 &&
                    // Only right next to the number, where a missed digit would be (not a screen border further away).
                    doubt.right >= run.left - run.height * 0.45 && doubt.left <= run.right + run.height * 0.45
            }
        }
        debugLog?.invoke("  agreed: " + runs.joinToString { it.text } + "  unsure: " + unsure.joinToString { "${it.value}@${it.left}" })
        return runs
    }

    private class Group(var left: Int, var top: Int, var right: Int, var bottom: Int, var pixels: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val members = mutableListOf<Int>()
        /** How the piece leans: change in x for each pixel down (from its pixel positions). */
        var lean = 0.0
        /** True for one straight bar (all rows about equally wide), as opposed to a whole digit. */
        var isBar = false
        /** Top and bottom of each upright piece in this group (used when joining pieces into a digit). */
        val uprights = mutableListOf<IntArray>()
    }

    private fun readRuns(mask: BooleanArray, width: Int, height: Int, slant: Double): VariantResult {
        // Remove borders first, so they do not affect how the slant is measured.
        val firstLabels = IntArray(width * height)
        val firstParts = notBorders(label(mask, width, height, firstLabels), width, height)
        markBars(firstParts, firstLabels, width)
        if (firstParts.isEmpty()) return VariantResult(emptyList(), emptyList(), emptyList())
        val keep = BooleanArray((firstLabels.maxOrNull() ?: 0) + 1)
        firstParts.forEach { part -> part.members.forEach { keep[it] = true } }
        val cleaned = BooleanArray(width * height) { keep[firstLabels[it]] && firstLabels[it] > 0 }

        val (straight, straightWidth) = shear(cleaned, width, height, slant)
        val labels = IntArray(straightWidth * height)
        val parts = notBorders(label(straight, straightWidth, height, labels), straightWidth, height)
        markBars(parts, labels, straightWidth)
        if (parts.isEmpty()) return VariantResult(emptyList(), emptyList(), emptyList())

        val groups = mergeIntoDigits(parts)
        val groupOf = IntArray((labels.maxOrNull() ?: 0) + 1) { -1 }
        groups.forEachIndexed { index, group -> group.members.forEach { groupOf[it] = index } }

        val minDigitHeight = max(10, (height * MIN_DIGIT_HEIGHT).toInt())
        val digits = mutableListOf<Digit>()
        val dots = mutableListOf<Group>()
        groups.forEachIndexed { index, group ->
            var digit = if (group.height >= minDigitHeight) decodeDigit(group, index, labels, groupOf, straightWidth, straight) else null
            if (digit == null && group.height >= minDigitHeight) {
                // A decimal point touching the digit beside it: cut it off and try again.
                splitOffPoint(group, index, labels, groupOf, straightWidth, straight)?.let { (rest, point) ->
                    decodeDigit(rest, index, labels, groupOf, straightWidth, straight)?.let { digit = it; dots += point }
                }
            }
            // Anything that is not a digit may be a decimal point; buildRuns checks its size and place.
            if (digit != null) digits += digit!! else if (group.height >= 2) dots += group
        }
        debugLog?.let { log ->
            log("  slant=%.2f parts=%d groups=%d".format(slant, parts.size, groups.size))
            groups.filter { it.height >= minDigitHeight }.sortedBy { it.left }.forEach { g ->
                val d = digits.firstOrNull { it.left == g.left && it.top == g.top }
                log("    box x=${g.left}-${g.right} y=${g.top}-${g.bottom} -> ${d?.value ?: "?"} err=${d?.error?.let { "%.2f".format(it) } ?: "-"}")            }
        }
        // Back to the positions in the original image, so versions with a different slant can be compared.
        val base = if (slant > 0) 0 else ceil(abs(slant) * height).toInt()
        fun backX(x: Int, y: Int) = x + (slant * (height - 1 - y)).roundToInt() - base
        val originalDigits = digits.map { d ->
            val shift = backX(0, (d.top + d.bottom) / 2)
            d.copy(left = d.left + shift, right = d.right + shift)
        }
        val originalDots = dots.map { g ->
            val shift = backX(0, (g.top + g.bottom) / 2)
            Group(g.left + shift, g.top, g.right + shift, g.bottom, g.pixels)
        }
        debugLog?.invoke("  original digits: " + originalDigits.joinToString { "${it.value}@${it.left}-${it.right},${it.top}-${it.bottom}" })
        return VariantResult(originalDigits, originalDots, buildRuns(digits, dots))
    }

    /** Screen borders and the scale's edge are long lines, not digit bars. */
    private fun notBorders(parts: List<Group>, width: Int, height: Int): List<Group> = parts.filterNot { part ->
        val touchesEdge = part.left == 0 || part.top == 0 || part.right >= width || part.bottom >= height
        // A piece touching the photo edge is the scale's body or a cut-off digit.
        (touchesEdge && part.pixels > width * height * 0.002) ||
        part.width > width * 0.7 || part.height > height * 0.95 ||
            (part.width > width * 0.4 && part.height < part.width * 0.12) || (part.height > height * 0.4 && part.width < part.height * 0.08)
    }

    /**
     * Joins the separate bars of each digit. Bars of one digit are above each other
     * and almost touch. The closest pieces are joined first, so each digit is
     * complete before it could touch the digit in the next row; two complete
     * digits are never joined (SYS above DIA on a blood pressure monitor).
     */
    private fun mergeIntoDigits(parts: List<Group>): List<Group> {
        val count = parts.size
        val parent = IntArray(count) { it }
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var c = i
            while (parent[c] != r) { val n = parent[c]; parent[c] = r; c = n }
            return r
        }
        val boxes = parts.map {
            Group(it.left, it.top, it.right, it.bottom, it.pixels).also { g ->
                g.members += it.members
                g.isBar = it.isBar
                // Everything except a flat (horizontal) bar takes up height: an upright bar or a whole digit.
                if (it.width < it.height * 1.6) g.uprights += intArrayOf(it.top, it.bottom)
            }
        }

        data class Pair(val a: Int, val b: Int, val gap: Double)
        val pairs = mutableListOf<Pair>()
        for (i in 0 until count) for (j in i + 1 until count) {
            val a = parts[i]; val b = parts[j]
            val gapY = max(0, max(a.top, b.top) - min(a.bottom, b.bottom))
            val tallest = max(a.height, b.height)
            if (!closeSideways(a, b, gapY) || gapY > tallest * 0.2 + 1) continue
            pairs += Pair(i, j, gapY.toDouble() / tallest)
        }
        pairs.sortBy { it.gap }

        fun looksComplete(g: Group): Boolean {
            val aspect = g.width.toDouble() / g.height
            // A single solid bar is not a digit, even a short thick one. A fully lit "8" or "0"
            // also has equally wide rows, but it has holes, so it is much less filled than a bar.
            val solidBar = g.members.size == 1 && g.isBar && g.pixels >= g.width * g.height * 0.7
            return !solidBar && (aspect in 0.45..0.9 || (g.members.size >= 3 && aspect in 0.3..0.9))
        }
        /**
         * One connected piece shaped like a whole digit (its bars touch each other), e.g. a fully
         * lit "8". Half of a digit is wider than it is tall, so it is not counted.
         */
        fun wholeDigit(g: Group): Boolean =
            g.members.size == 1 && g.width.toDouble() / g.height in 0.45..0.8 && g.pixels < g.width * g.height * 0.7
        /** b lies above or below a (they share little height). */
        fun aboveOrBelow(a: Group, b: Group): Boolean {
            val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
            return overlapY < min(a.height, b.height) * 0.3
        }
        for (pair in pairs) {
            val ra = root(pair.a); val rb = root(pair.b)
            if (ra == rb) continue
            val a = boxes[ra]; val b = boxes[rb]
            val gapY = max(0, max(a.top, b.top) - min(a.bottom, b.bottom))
            if (gapY > max(2.0, max(a.height, b.height) * 0.2)) continue
            // Two whole digits are never one digit (SYS above DIA, or the small clock above SYS).
            if (looksComplete(a) && looksComplete(b) && min(a.height, b.height) >= max(a.height, b.height) * COMPLETE_RATIO) continue
            // A whole digit takes no extra pieces from above or below it (a different number in
            // the next row, e.g. the clock above SYS or the pulse right under DIA).
            if ((wholeDigit(a) || wholeDigit(b)) && aboveOrBelow(a, b)) continue
            if (!closeSideways(a, b, gapY)) continue
            // A decimal point is small in both directions; keep it apart from the digit next to it.
            if (dotLike(a, b.height) || dotLike(b, a.height)) continue
            // A digit has upright bars at two levels only (upper and lower half). A third level
            // means a different number above or below (e.g. the clock above SYS, or the pulse
            // right under DIA on monitors with close rows).
            if (uprightLevels(a.uprights + b.uprights) > 2) continue
            a.uprights += b.uprights
            a.left = min(a.left, b.left); a.top = min(a.top, b.top)
            a.right = max(a.right, b.right); a.bottom = max(a.bottom, b.bottom)
            a.pixels += b.pixels
            a.members += b.members
            parent[rb] = ra
        }
        return (0 until count).filter { root(it) == it }.map { boxes[it] }
    }

    /**
     * How many separate heights the upright pieces are at. Pieces that overlap (by at least
     * half of the shorter one) are at the same level; a tall piece joins the levels it covers.
     */
    private fun uprightLevels(spans: List<IntArray>): Int {
        val levels = mutableListOf<IntArray>()
        for (span in spans.sortedBy { it[0] }) {
            val home = levels.firstOrNull { level ->
                val overlap = min(level[1], span[1]) - max(level[0], span[0])
                overlap >= min(level[1] - level[0], span[1] - span[0]) * 0.5
            }
            if (home != null) { home[0] = min(home[0], span[0]); home[1] = max(home[1], span[1]) }
            else levels += intArrayOf(span[0], span[1])
        }
        return levels.size
    }

    /** Small and roughly square, compared with a digit of the given height (a bar is long and thin). */
    private fun dotLike(piece: Group, digitHeight: Int): Boolean {
        val size = max(piece.width, piece.height)
        return size <= digitHeight * 0.3 && min(piece.width, piece.height) >= size * 0.45
    }

    /**
     * Above each other (overlapping left-right), or corner to corner: a horizontal bar
     * ends right next to the vertical bar beside it. Digits next to each other are much
     * further apart than this.
     */
    private fun closeSideways(a: Group, b: Group, gapY: Int): Boolean {
        val overlapX = min(a.right, b.right) - max(a.left, b.left)
        if (overlapX >= max(1.0, min(a.width, b.width) * 0.25)) return true
        val gapX = max(0, -overlapX)
        val near = max(2.0, max(a.height, b.height) * 0.08)
        return gapX <= near && gapY <= near
    }

    /**
     * If the left or right edge of a digit box only has pixels at the bottom, that is a
     * decimal point stuck to the digit. Returns the digit box without it, and the point.
     */
    private fun splitOffPoint(group: Group, index: Int, labels: IntArray, groupOf: IntArray, width: Int, strokes: BooleanArray): kotlin.Pair<Group, Group>? {
        val h = group.height
        val upperEnd = group.top + (h * 0.7).toInt()
        fun inGroup(x: Int, y: Int): Boolean {
            val i = y * width + x
            return strokes[i] && labels[i] > 0 && groupOf[labels[i]] == index
        }
        fun onlyLow(x: Int): Boolean {
            var low = false
            for (y in group.top until group.bottom) if (inGroup(x, y)) { if (y < upperEnd) return false else low = true }
            return low
        }
        val limit = (h * 0.3).toInt()
        var left = group.left
        while (left < group.right && left - group.left < limit && onlyLow(left)) left++
        fun bottomOf(x1: Int, x2: Int): Int {
            for (y in group.bottom - 1 downTo group.top) for (x in x1 until x2) if (inGroup(x, y)) return y + 1
            return group.bottom
        }
        if (left > group.left && left - group.left < limit) {
            val rest = Group(left, group.top, group.right, bottomOf(left, group.right), group.pixels)
            val point = Group(group.left, upperEnd, left, group.bottom, ((left - group.left) * (group.bottom - upperEnd)))
            return rest to point
        }
        var right = group.right - 1
        while (right > group.left && group.right - 1 - right < limit && onlyLow(right)) right--
        if (right < group.right - 1 && group.right - 1 - right < limit) {
            val rest = Group(group.left, group.top, right + 1, bottomOf(group.left, right + 1), group.pixels)
            val point = Group(right + 1, upperEnd, group.right, group.bottom, ((group.right - right - 1) * (group.bottom - upperEnd)))
            return rest to point
        }
        return null
    }

    private fun decodeDigit(group: Group, index: Int, labels: IntArray, groupOf: IntArray, width: Int, strokes: BooleanArray): Digit? {
        val w = group.width
        val h = group.height
        val aspect = w.toDouble() / h

        fun lit(x1: Int, y1: Int, x2: Int, y2: Int): Double {
            var on = 0
            var area = 0
            for (y in y1 until y2) for (x in x1 until x2) {
                area++
                val labelId = labels[y * width + x]
                if (strokes[y * width + x] && labelId > 0 && groupOf[labelId] == index) on++
            }
            return if (area == 0) 0.0 else on.toDouble() / area
        }

        if (aspect < 0.34) {
            // A "1" is only the two right bars, so it is much narrower than other digits.
            val upper = lit(group.left, group.top, group.right, group.top + h / 2)
            val lower = lit(group.left, group.top + h / 2, group.right, group.bottom)
            debugLog?.invoke("      one? box ${group.left}-${group.right},${group.top}-${group.bottom} upper %.2f lower %.2f".format(upper, lower))
            return if (upper > 0.25 && lower > 0.25) Digit(1, group.left, group.top, group.right, group.bottom, 0.2) else null
        }
        if (aspect > 1.15) return null

        val fill = DoubleArray(7) { zone ->
            val z = zones[zone]
            val x1 = (group.left + w * z[0]).toInt().coerceIn(group.left, group.right - 1)
            val y1 = (group.top + h * z[1]).toInt().coerceIn(group.top, group.bottom - 1)
            val x2 = (group.left + w * z[2]).roundToInt().coerceIn(x1 + 1, group.right)
            val y2 = (group.top + h * z[3]).roundToInt().coerceIn(y1 + 1, group.bottom)
            lit(x1, y1, x2, y2)
        }
        val strongest = fill.maxOrNull() ?: return null
        if (strongest < 0.15) return null
        // Every digit has two empty holes (above and below the middle bar).
        // A solid blob, a letter or a smudge fails this check.
        val upperHole = lit((group.left + w * 0.36).toInt(), (group.top + h * 0.22).toInt(), (group.left + w * 0.64).toInt().coerceAtLeast((group.left + w * 0.36).toInt() + 1), (group.top + h * 0.36).toInt().coerceAtLeast((group.top + h * 0.22).toInt() + 1))
        val lowerHole = lit((group.left + w * 0.36).toInt(), (group.top + h * 0.64).toInt(), (group.left + w * 0.64).toInt().coerceAtLeast((group.left + w * 0.36).toInt() + 1), (group.top + h * 0.78).toInt().coerceAtLeast((group.top + h * 0.64).toInt() + 1))
        debugLog?.invoke("      zones " + fill.joinToString { "%.2f".format(it) } + " holes %.2f %.2f aspect %.2f".format(upperHole, lowerHole, aspect))
        if (max(upperHole, lowerHole) > strongest * 0.35) return null
        // Compare each bar with the strongest bar, so thin and thick fonts are treated the same.
        val level = DoubleArray(7) { (fill[it] / (strongest * 0.75)).coerceAtMost(1.0) }

        var bestValue = -1
        var bestError = Double.MAX_VALUE
        var secondError = Double.MAX_VALUE
        patterns.forEach { (value, pattern) ->
            var error = 0.0
            for (zone in 0 until 7) error += abs(level[zone] - pattern[zone])
            if (error < bestError) {
                if (value != bestValue) secondError = bestError
                bestError = error; bestValue = value
            } else if (error < secondError && value != bestValue) {
                secondError = error
            }
        }
        if (bestValue < 0 || bestError > 1.5 || secondError - bestError < 0.35) return null
        return Digit(bestValue, group.left, group.top, group.right, group.bottom, bestError)
    }

    /** Puts digits of similar size that sit side by side into one number, and finds decimal points. */
    private fun buildRuns(digits: List<Digit>, dots: List<Group>): List<NumberRun> {
        val runs = mutableListOf<MutableList<Digit>>()
        digits.sortedBy { it.left }.forEach { digit ->
            val home = runs.filter { run ->
                val last = run.last()
                val ratio = min(digit.height, last.height).toDouble() / max(digit.height, last.height)
                val overlapY = min(digit.bottom, last.bottom) - max(digit.top, last.top)
                val gap = digit.left - last.right
                ratio >= 0.65 && overlapY >= min(digit.height, last.height) * 0.6 &&
                    gap <= max(digit.height, last.height) * 0.9 && digit.left > last.left
            }.minByOrNull { digit.left - it.last().right }
            if (home != null) home += digit else runs += mutableListOf(digit)
        }
        // Separate bars of a broken digit look like a row of "1"s; a real reading is never only 1s.
        return runs.filterNot { run -> run.size >= 2 && run.all { it.value == 1 } }.map { run ->
            val height = run.maxOf { it.height }
            val bottom = run.maxOf { it.bottom }
            fun isDot(dot: Group, from: Double, to: Double): Boolean {
                val cx = (dot.left + dot.right) / 2.0
                val cy = (dot.top + dot.bottom) / 2.0
                val size = max(dot.width, dot.height)
                val square = min(dot.width, dot.height) >= size * 0.45
                val solid = dot.pixels >= dot.width * dot.height * 0.45
                return size >= height * 0.06 && size <= height * 0.3 && square && solid &&
                    cx in from..to && cy >= bottom - height * 0.3 && cy <= bottom + height * 0.15
            }
            var decimalAfter: Int? = null
            for (i in 0 until run.size - 1) {
                if (dots.any { isDot(it, run[i].right - height * 0.15, run[i + 1].left + height * 0.15) }) { decimalAfter = i; break }
            }
            NumberRun(run, decimalAfter)
        }
    }

    // -------------------------------------------------------- image helpers

    private fun resize(image: GreyImage, target: Int): GreyImage {
        val longest = max(image.width, image.height)
        if (longest in (target * 3 / 4)..target) return image
        val scale = target.toDouble() / longest
        val newWidth = max(1, (image.width * scale).roundToInt())
        val newHeight = max(1, (image.height * scale).roundToInt())
        val out = IntArray(newWidth * newHeight)
        for (y in 0 until newHeight) {
            val y0 = (y / scale).toInt().coerceIn(0, image.height - 1)
            val y1 = max(y0 + 1, ((y + 1) / scale).toInt().coerceAtMost(image.height))
            for (x in 0 until newWidth) {
                val x0 = (x / scale).toInt().coerceIn(0, image.width - 1)
                val x1 = max(x0 + 1, ((x + 1) / scale).toInt().coerceAtMost(image.width))
                var sum = 0L
                for (yy in y0 until y1) for (xx in x0 until x1) sum += image.pixels[yy * image.width + xx]
                out[y * newWidth + x] = (sum / ((y1 - y0) * (x1 - x0))).toInt()
            }
        }
        return GreyImage(newWidth, newHeight, out)
    }

    /** 3x3 average, to remove camera noise before choosing black or white. */
    private fun smooth(image: GreyImage): GreyImage = boxMean(image, 1)

    private fun boxMean(image: GreyImage, radius: Int): GreyImage {
        val w = image.width; val h = image.height
        val integral = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0L
            for (x in 0 until w) {
                row += image.pixels[y * w + x]
                integral[(y + 1) * (w + 1) + x + 1] = integral[y * (w + 1) + x + 1] + row
            }
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - radius); val y1 = min(h, y + radius + 1)
            for (x in 0 until w) {
                val x0 = max(0, x - radius); val x1 = min(w, x + radius + 1)
                val sum = integral[y1 * (w + 1) + x1] - integral[y0 * (w + 1) + x1] -
                    integral[y1 * (w + 1) + x0] + integral[y0 * (w + 1) + x0]
                out[y * w + x] = (sum / ((y1 - y0) * (x1 - x0))).toInt()
            }
        }
        return GreyImage(w, h, out)
    }

    /**
     * Black-and-white versions: dark digits and light digits, from the plain image
     * and from the image with uneven light (shadows, reflections) removed, each
     * with a normal and a stricter threshold. The stricter one drops the faint
     * "unlit" bars that many LCD screens still show.
     */
    private fun masks(image: GreyImage): List<BooleanArray> {
        val pixels = image.pixels
        val size = image.width * image.height
        val result = mutableListOf<BooleanArray>()

        val global = otsu(histogram(pixels, size))
        result += BooleanArray(size) { pixels[it] < global }
        result += BooleanArray(size) { pixels[it] > global }

        for (radius in listOf(min(image.width, image.height) / 3, min(image.width, image.height) / 6)) {
            val background = boxMean(image, max(6, radius))
            for (darkDigits in listOf(true, false)) {
                val difference = IntArray(size) { index ->
                    val d = if (darkDigits) background.pixels[index] - pixels[index] else pixels[index] - background.pixels[index]
                    d.coerceIn(0, 255)
                }
                val strongest = difference.maxOrNull() ?: 0
                if (strongest < 20) continue
                val base = max(otsu(histogram(difference, size)), max(8, strongest / 6))
                // A lower, normal and higher threshold: faint digits, normal, and digits with faint "unlit" bars.
                for (factor in THRESHOLD_FACTORS) {
                    val threshold = (base * factor).toInt().coerceIn(6, 250)
                    result += BooleanArray(size) { difference[it] > threshold }
                }
            }
        }
        return result
    }

    private fun histogram(values: IntArray, size: Int): IntArray {
        val histogram = IntArray(256)
        for (i in 0 until size) histogram[values[i].coerceIn(0, 255)]++
        return histogram
    }

    private fun otsu(histogram: IntArray): Int {
        val total = histogram.sum()
        if (total == 0) return 128
        var sum = 0.0
        for (v in 0..255) sum += v * histogram[v].toDouble()
        var weightBelow = 0L
        var sumBelow = 0.0
        var bestVariance = -1.0
        var threshold = 128
        for (v in 0..255) {
            weightBelow += histogram[v]
            if (weightBelow == 0L) continue
            val weightAbove = total - weightBelow
            if (weightAbove == 0L) break
            sumBelow += v * histogram[v].toDouble()
            val meanBelow = sumBelow / weightBelow
            val meanAbove = (sum - sumBelow) / weightAbove
            val variance = weightBelow.toDouble() * weightAbove * (meanBelow - meanAbove) * (meanBelow - meanAbove)
            if (variance > bestVariance) { bestVariance = variance; threshold = v }
        }
        return threshold
    }

    /**
     * The slant of the digits from their upright bars: the middle value of how much each
     * tall thin piece leans. Long screen borders are not used. Null if there are too few bars.
     */
    /** Slant measured from the upright bars and from the stroke edges (borders removed first). */
    private fun measuredSlants(mask: BooleanArray, width: Int, height: Int): List<Double> {
        val labels = IntArray(width * height)
        val parts = notBorders(label(mask, width, height, labels), width, height)
        if (parts.isEmpty()) return emptyList()
        markBars(parts, labels, width)
        val keep = BooleanArray((labels.maxOrNull() ?: 0) + 1)
        parts.forEach { part -> part.members.forEach { keep[it] = true } }
        val cleaned = BooleanArray(width * height) { labels[it] > 0 && keep[labels[it]] }
        return listOfNotNull(slantFromBars(parts, height), estimateSlant(cleaned, width, height))
            .map { (it * 40).roundToInt() / 40.0 }
    }

    /** Marks pieces whose rows (or columns) are all about the same width: a single bar. */
    private fun markBars(parts: List<Group>, labels: IntArray, width: Int) {
        parts.forEach { part ->
            val id = part.members.first()
            val tall = part.height >= part.width
            val from = if (tall) part.top + part.height / 5 else part.left + part.width / 5
            val to = if (tall) part.bottom - part.height / 5 else part.right - part.width / 5
            var smallest = Int.MAX_VALUE
            var largest = 0
            for (line in from until to) {
                var first = -1
                var last = -1
                val range = if (tall) part.left until part.right else part.top until part.bottom
                for (i in range) {
                    val index = if (tall) line * width + i else i * width + line
                    if (labels[index] == id) { if (first < 0) first = i; last = i }
                }
                if (first < 0) continue
                val span = last - first + 1
                smallest = min(smallest, span); largest = max(largest, span)
            }
            part.isBar = largest > 0 && largest <= smallest * 1.8
        }
    }

    private fun slantFromBars(parts: List<Group>, height: Int): Double? {
        val leans = parts.filter { part ->
            part.isBar && part.height >= height * 0.05 && part.height <= height * 0.5 &&
                part.height >= part.width * 2.0 && part.pixels >= part.height * 2
        }.map { it.lean.coerceIn(-0.1, 0.35) }.sorted()
        debugLog?.invoke("  bar leans: " + leans.joinToString { "%.2f".format(it) })
        if (leans.size < 3) return null
        val middle = leans[leans.size / 2]
        return if (abs(middle) < 0.03) 0.0 else middle
    }

    /**
     * Finds how much the digits lean (many displays use slanted digits), so they can
     * be straightened. Uses the left and right edges of strokes: when the slant is
     * right, the edges of the upright bars line up in the same columns.
     */
    private fun estimateSlant(mask: BooleanArray, width: Int, height: Int): Double {
        val edgeX = ArrayList<Int>()
        val edgeY = ArrayList<Int>()
        for (y in 0 until height) {
            val row = y * width
            for (x in 1 until width) if (mask[row + x] != mask[row + x - 1]) { edgeX += x; edgeY += y }
        }
        if (edgeX.size < 20) return 0.0
        val shift = ceil(0.35 * height).toInt() + 2
        val columns = IntArray(width + 2 * shift + 2)
        var best = 0.0
        var bestPeak = -1.0
        var step = -4
        while (step <= 14) {
            val slant = step * 0.025
            columns.fill(0)
            for (i in edgeX.indices) {
                val offset = (slant * (height - 1 - edgeY[i])).roundToInt()
                columns[edgeX[i] - offset + shift]++
            }
            var peak = 0.0
            for (c in columns) peak += c.toDouble() * c
            // Small preference for upright, so noise does not tilt an upright font.
            if (step == 0) peak *= 1.03
            debugLog?.invoke("    edge slant %.3f peak %.0f".format(slant, peak))
            if (peak > bestPeak) { bestPeak = peak; best = slant }
            step++
        }
        return best
    }

    private fun shear(mask: BooleanArray, width: Int, height: Int, slant: Double): Pair<BooleanArray, Int> {
        if (abs(slant) < 1e-9) return mask to width
        val extra = ceil(abs(slant) * height).toInt()
        val newWidth = width + extra
        val out = BooleanArray(newWidth * height)
        for (y in 0 until height) {
            val offset = (slant * (height - 1 - y)).roundToInt() // move the top of a leaning digit back
            val base = if (slant > 0) 0 else extra
            for (x in 0 until width) if (mask[y * width + x]) {
                val nx = x - offset + base
                if (nx in 0 until newWidth) out[y * newWidth + nx] = true
            }
        }
        return out to newWidth
    }

    /** Connected pieces (8-neighbour). labels gets the piece number (1, 2, ...) of every pixel. */
    private fun label(mask: BooleanArray, width: Int, height: Int, labels: IntArray): List<Group> {
        val stack = IntArray(mask.size)
        val result = mutableListOf<Group>()
        val minPixels = max(4, (width * height * 0.00008).toInt())
        var next = 1
        for (start in mask.indices) {
            if (!mask[start] || labels[start] != 0) continue
            val id = next++
            var size = 0
            stack[size++] = start
            labels[start] = id
            var left = width; var top = height; var right = 0; var bottom = 0; var count = 0
            var sumX = 0.0; var sumY = 0.0; var sumXY = 0.0; var sumYY = 0.0
            while (size > 0) {
                val point = stack[--size]
                val x = point % width; val y = point / width
                if (x < left) left = x
                if (x + 1 > right) right = x + 1
                if (y < top) top = y
                if (y + 1 > bottom) bottom = y + 1
                count++
                sumX += x; sumY += y; sumXY += x.toDouble() * y; sumYY += y.toDouble() * y
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue
                    val n = ny * width + nx
                    if (mask[n] && labels[n] == 0) { labels[n] = id; stack[size++] = n }
                }
            }
            if (count >= minPixels) {
                val varianceY = sumYY / count - (sumY / count) * (sumY / count)
                val covariance = sumXY / count - (sumX / count) * (sumY / count)
                result += Group(left, top, right, bottom, count).also {
                    it.members += id
                    if (varianceY > 0) it.lean = -covariance / varianceY
                }
            }
        }
        return result
    }
}
