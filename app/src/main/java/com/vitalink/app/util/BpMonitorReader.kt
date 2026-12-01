package com.vitalink.app.util

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reads the team's blood pressure monitor: grey LCD without backlight, SYS / DIA / PUL in one
 * right-aligned column. Each row has a half digit for the hundreds (it can only show "1"),
 * then two full seven-segment digits.
 *
 * Its screen is hard for a general reader: the digits are only a little darker than the
 * screen, the unlit segments are faintly visible, and there is often glare. So this reader
 * uses the known layout instead of looking for digit shapes:
 *
 * 1. Uneven light is removed (each pixel minus the average of its surroundings).
 * 2. The picture is expected to be the screen (the app's guide frame). For many positions
 *    and sizes of the digit block, each segment spot is measured: how much darker it is than
 *    the light gaps inside the digits.
 * 3. Each digit is judged against its own darkest segment, with a screen-wide reference as a
 *    floor, so glare on one digit does not hide it and the faint unlit segments are not counted.
 * 4. The placement that gives a complete, plausible reading with the best contrast wins;
 *    then each row is fine-tuned on its own (photos taken at a slight angle).
 *
 * Plain Kotlin, so it is tested on a computer (tools/BpMonitorReaderSelfTest.kt).
 * Measured on photos of the monitor (layout as parts of the digit block).
 */
internal object BpMonitorReader {
    /** [pulse] is null when the pulse row could not be read clearly. */
    data class Reading(val systolic: Int, val diastolic: Int, val pulse: Int?, val contrast: Double)

    /**
     * For each row (SYS, DIA, PUL), the columns: hundreds half digit, tens, ones. The rows are not
     * exactly lined up on this screen: the pulse digits are a little bigger and further right.
     */
    internal val ROW_COLUMNS = arrayOf(
        arrayOf(doubleArrayOf(0.0, 0.10), doubleArrayOf(0.147, 0.551), doubleArrayOf(0.607, 0.956)),
        arrayOf(doubleArrayOf(0.0, 0.10), doubleArrayOf(0.158, 0.533), doubleArrayOf(0.607, 0.978)),
        arrayOf(doubleArrayOf(0.0, 0.10), doubleArrayOf(0.147, 0.551), doubleArrayOf(0.643, 1.0))
    )
    internal val ROWS = arrayOf(doubleArrayOf(0.0, 0.282), doubleArrayOf(0.343, 0.609), doubleArrayOf(0.699, 1.0))
    /** The digit block inside the screen picture: left, top, width, height (parts of the picture). */
    internal val BLOCK = doubleArrayOf(0.40, 0.10, 0.51, 0.83)

    /** Segment spots inside a full digit (u across, v down, 0..1): a, b, c, d, e, f, g. */
    internal val SEGMENTS = arrayOf(
        doubleArrayOf(0.30, 0.01, 0.70, 0.07),  // a top
        doubleArrayOf(0.76, 0.15, 0.90, 0.37),  // b upper right
        doubleArrayOf(0.76, 0.63, 0.90, 0.85),  // c lower right
        doubleArrayOf(0.30, 0.93, 0.70, 0.99),  // d bottom
        doubleArrayOf(0.10, 0.63, 0.24, 0.85),  // e lower left
        doubleArrayOf(0.10, 0.15, 0.24, 0.37),  // f upper left
        doubleArrayOf(0.30, 0.47, 0.70, 0.53)   // g middle
    )
    /** The hundreds half digit has only an upper and a lower bar. */
    internal val HALF_SEGMENTS = arrayOf(doubleArrayOf(0.20, 0.14, 0.80, 0.38), doubleArrayOf(0.20, 0.62, 0.80, 0.86))
    /** The light gaps inside a full digit (never lit), used as the screen brightness of each row. */
    private val GAPS = arrayOf(doubleArrayOf(0.32, 0.16, 0.68, 0.38), doubleArrayOf(0.32, 0.62, 0.68, 0.84))

    /** Lit segments a..g as bits (a = 1). */
    private val PATTERNS = mapOf(
        0b0111111 to 0, 0b0000110 to 1, 0b1011011 to 2, 0b1001111 to 3, 0b1100110 to 4,
        0b1101101 to 5, 0b1111101 to 6, 0b1111100 to 6, 0b0000111 to 7, 0b0100111 to 7,
        0b1111111 to 8, 0b1101111 to 9, 0b1100111 to 9
    )

    private const val WORK_SIZE = 300
    /** How many of the best positions are fine-tuned before choosing. */
    private const val TOP_CANDIDATES = 40
    /** How cleanly lit and unlit spots must separate (0..1) before a reading is trusted. */
    private const val MIN_SEPARATION = 0.60
    /** Lit segments in a row must be at least this much darker (grey levels) than unlit ones. */
    private const val MIN_ROW_CONTRAST = 15.0
    /** A row's number must be formed at at least this many positions of the search. */
    private const val MIN_ROW_VOTES = 60.0
    private val SLANTS = doubleArrayOf(0.0, 0.06, 0.12)

    /**
     * Reads SYS, DIA and pulse from a picture of the monitor's screen (the area inside the
     * guide frame). Null when the layout does not fit clearly or the numbers are not plausible.
     */
    fun read(image: SevenSegmentReader.GreyImage): Reading? {
        // The grey screen may not fill the frame (white plastic around it): cut it out first.
        val screen = screenArea(image)
        debugLog?.invoke("screen " + (screen?.joinToString() ?: "whole picture"))
        val small = resize(screen?.let { crop(image, it) } ?: image, WORK_SIZE)
        val sums = Integral(flatten(small), small.width, small.height)
        val w = small.width.toDouble(); val h = small.height.toDouble()
        // For each row, how many positions read each number there.
        val votes = Array(3) { HashMap<Int, Double>() }
        // Where the digit block sits on the screen when the frame is on the screen's edges
        // (measured on photos: from 40% across and 10% down, 51% of the width, 83% of the
        // height). Each row is searched on its own in a small window around its place (a photo
        // taken at an angle moves the rows differently), in fine steps; a wider search finds
        // wrong places that happen to form other numbers.
        val left = w * BLOCK[0]; val top = h * BLOCK[1]; val width = w * BLOCK[2]; val height = h * BLOCK[3]
        for (row in 0 until 3) {
            val adjust = DoubleArray(9)
            for (dx in -14..14) for (dy in -12..12) for (ds in -6..6 step 2) for (slant in SLANTS) {
                adjust[row * 3] = dx * 0.01; adjust[row * 3 + 1] = dy * 0.01; adjust[row * 3 + 2] = ds * 0.02
                val p = measure(sums, left, top, width, height, slant, adjust, onlyRow = row) ?: continue
                val number = decodeRow(p.darkness, row)
                // Every position votes for the number this row forms there.
                if (number >= 0) votes[row].merge(number, 1.0, Double::plus)
            }
        }
        // The right number is formed at many neighbouring positions; a wrong one only at a few
        // stray ones. The patient checks the reading before saving.
        val chosen = votes.map { row -> row.maxByOrNull { it.value } }
        debugLog?.invoke("votes " + votes.joinToString(" | ") { row ->
            row.entries.sortedByDescending { it.value }.take(4).joinToString { "%d:%.1f".format(it.key, it.value) } })
        // A row counts only when it wins clearly (not a near tie), was formed at enough positions,
        // and is in that row's range. SYS and DIA are needed; the pulse is left out when unclear
        // (the patient types it). The patient checks every number before saving.
        val ranges = arrayOf(60..260, 30..160, 30..220)
        val clear = votes.indices.map { row ->
            // Numbers outside the row's range (e.g. "11" for SYS, when the hundreds was missed) do not compete.
            val sorted = votes[row].entries.filter { it.key in ranges[row] }.sortedByDescending { it.value }
            val first = sorted.firstOrNull() ?: return@map null
            val second = sorted.getOrNull(1)?.value ?: 0.0
            first.key.takeIf { first.value >= MIN_ROW_VOTES && first.value >= second * 1.3 }
        }
        val (sys, dia, pulse) = clear
        if (sys == null || dia == null || sys - dia < 10) return null
        return Reading(sys, dia, pulse, 0.0)
    }

    /**
     * Each row's number at one position, or -1 where that row does not form a valid number.
     * Null when the spots do not split into lit and unlit at all.
     */
    private fun decodeRows(darkness: DoubleArray): IntArray? {
        val spots = (0 until 3).flatMap { row -> (listOf(0, 1) + (7 until 21).toList()).map { darkness[row * 21 + it] } }
        val overall = splitThreshold(spots) ?: return null
        return IntArray(3) { row ->
            // Each row gets its own cut-off (glare often makes one row lighter or darker), kept
            // near the whole screen's cut-off so a row of all-lit or all-unlit segments still works.
            val rowSpots = (listOf(0, 1) + (7 until 21).toList()).map { darkness[row * 21 + it] }
            val room = kotlin.math.abs(overall) * 0.4 + 2
            val threshold = splitThreshold(rowSpots, minLow = 2, minHigh = 2)
                ?.coerceIn(overall - room, overall + room) ?: overall
            var number = 0; var ok = true
            val upper = darkness[row * 21] > threshold; val lower = darkness[row * 21 + 1] > threshold
            if (upper && lower) number = 1 else if (upper || lower) ok = false
            for (col in 1..2) {
                var bits = 0
                for (s in 0 until 7) if (darkness[row * 21 + col * 7 + s] > threshold) bits = bits or (1 shl s)
                val digit = PATTERNS[bits]
                if (digit == null) ok = false else number = number * 10 + digit
            }
            if (ok) number else -1
        }
    }

    /** The number one row forms (with its own dark/faint cut-off), or -1 if it is not a valid number. */
    private fun decodeRow(darkness: DoubleArray, row: Int): Int {
        val rowSpots = (listOf(0, 1) + (7 until 21).toList()).map { darkness[row * 21 + it] }
        val threshold = splitThreshold(rowSpots, minLow = 2, minHigh = 2) ?: return -1
        // The split must be real: lit segments clearly darker than unlit ones.
        val litValues = rowSpots.filter { it > threshold }.sorted()
        // A faint unlit bar can just pass the cut-off (e.g. the top bar of an unlit "7" turns
        // "1" into "7"), so a segment also has to be at least half as dark as a typical lit one.
        val typicalLit = litValues[litValues.size / 2]
        val cut = max(threshold, typicalLit * 0.5)
        val lit = rowSpots.filter { it > cut }; val unlit = rowSpots.filter { it <= cut }
        if (lit.isEmpty() || unlit.isEmpty() || lit.average() - unlit.average() < MIN_ROW_CONTRAST) return -1
        var number = 0
        val upper = darkness[row * 21] > cut; val lower = darkness[row * 21 + 1] > cut
        if (upper && lower) number = 1 else if (upper || lower) return -1
        for (col in 1..2) {
            var bits = 0
            for (s in 0 until 7) if (darkness[row * 21 + col * 7 + s] > cut) bits = bits or (1 shl s)
            number = number * 10 + (PATTERNS[bits] ?: return -1)
        }
        return number
    }

    /** The darkness that best separates faint and dark spots (Otsu), or null if they do not separate. */
    private fun splitThreshold(spots: List<Double>, minLow: Int = 12, minHigh: Int = 6): Double? {
        val sorted = spots.sorted()
        val total = sorted.sum()
        var bestBetween = 0.0; var threshold: Double? = null; var low = 0.0
        for (i in 0 until sorted.size - 1) {
            low += sorted[i]
            val n0 = i + 1.0; val n1 = sorted.size - n0
            if (n0 < minLow || n1 < minHigh) continue
            val m0 = low / n0; val m1 = (total - low) / n1
            val between = n0 * n1 * (m1 - m0) * (m1 - m0)
            if (between > bestBetween) { bestBetween = between; threshold = (sorted[i] + sorted[i + 1]) / 2 }
        }
        return threshold
    }

    /** The reading stays the same when the whole layout is nudged a little in each direction. */
    private fun stable(sums: Integral, p: Placement, reading: Reading): Boolean {
        val nudges = listOf(
            doubleArrayOf(0.01, 0.0, 0.0), doubleArrayOf(-0.01, 0.0, 0.0), doubleArrayOf(0.0, 0.008, 0.0), doubleArrayOf(0.0, -0.008, 0.0),
            doubleArrayOf(0.0, 0.0, 0.02), doubleArrayOf(0.0, 0.0, -0.02)
        )
        val same = nudges.count { (dx, dy, ds) ->
            val n = measure(sums, p.left + dx * p.width, p.top + dy * p.height, p.width * (1 + ds), p.height * (1 + ds), p.slant, p.adjust)
            n?.reading?.let { it.systolic == reading.systolic && it.diastolic == reading.diastolic && it.pulse == reading.pulse } == true
        }
        return same >= nudges.size - 1
    }

    /** For the computer test: the reading at a given block placement (picture pixels), without searching. */
    internal fun readAt(image: SevenSegmentReader.GreyImage, left: Double, top: Double, width: Double, height: Double, slant: Double): Reading? {
        val small = resize(image, WORK_SIZE)
        val scale = max(small.width, small.height).toDouble() / max(image.width, image.height)
        val sums = Integral(flatten(small), small.width, small.height)
        val start = measure(sums, left * scale, top * scale, width * scale, height * scale, slant) ?: return null
        log(start, 1 / scale)
        val p = refineRows(sums, start)
        log(p, 1 / scale)
        p.reading?.let { debugLog?.invoke("  stable: " + stable(sums, p, it)) }
        return p.reading
    }

    private fun log(p: Placement, scale: Double) {
        val log = debugLog ?: return
        log("block %.0f,%.0f %.0fx%.0f slant %.2f score %.1f rows %s -> %s".format(p.left * scale, p.top * scale, p.width * scale,
            p.height * scale, p.slant, p.score, p.adjust.joinToString(",") { "%.2f".format(it) }, p.reading))
        log("darkness " + p.darkness.toList().chunked(7).joinToString(" | ") { cell -> cell.joinToString(",") { "%.0f".format(it) } })
    }

    /**
     * Where the digit block is. [adjust] fine-tunes each row: shift right, shift down (both as
     * a part of the block width) and size change, three numbers per row.
     */
    private class Placement(val left: Double, val top: Double, val width: Double, val height: Double, val slant: Double,
                            val adjust: DoubleArray, val darkness: DoubleArray, val score: Double, val reading: Reading?)

    private fun refine(sums: Integral, start: Placement): Placement {
        var best = start
        for (dw in -2..2) for (dh in -2..2) for (dx in -3..3) for (dy in -3..3) for (slant in SLANTS) {
            val p = measure(sums, start.left + dx * start.width * 0.01, start.top + dy * start.height * 0.006,
                start.width * (1 + dw * 0.015), start.height * (1 + dh * 0.015), slant) ?: continue
            if (p.score > best.score) best = p
        }
        return best
    }

    /** Moves and resizes each row on its own (two rounds), keeping whatever scores best. */
    private fun refineRows(sums: Integral, start: Placement): Placement {
        var best = start
        repeat(2) {
            for (row in 0 until 3) {
                val base = best.adjust
                for (dx in -4..4) for (dy in -3..3) for (ds in -2..2) {
                    val adjust = base.copyOf()
                    adjust[row * 3] = (base[row * 3] + dx * 0.012).coerceIn(-0.12, 0.12)
                    adjust[row * 3 + 1] = (base[row * 3 + 1] + dy * 0.012).coerceIn(-0.12, 0.12)
                    adjust[row * 3 + 2] = (base[row * 3 + 2] + ds * 0.03).coerceIn(-0.15, 0.15)
                    val p = measure(sums, best.left, best.top, best.width, best.height, best.slant, adjust) ?: continue
                    if (p.score > best.score) best = p
                }
            }
        }
        return best
    }

    /**
     * Darkness of every segment spot: for each row the hundreds half digit (2 values, padded to 7),
     * then tens and ones (7 each), so 63 values in rows of 21.
     */
    private fun measure(sums: Integral, left: Double, top: Double, width: Double, height: Double, slant: Double,
                        adjust: DoubleArray = DoubleArray(9), onlyRow: Int = -1): Placement? {
        val darkness = DoubleArray(63)
        val anchorX = left + width // the rows are right-aligned, so a row grows from its right end
        for (row in 0 until 3) {
            if (onlyRow >= 0 && row != onlyRow) continue
            val rowMid = top + (ROWS[row][0] + ROWS[row][1]) / 2 * height
            val size = 1 + adjust[row * 3 + 2]
            val shiftX = adjust[row * 3] * width; val shiftY = adjust[row * 3 + 1] * width
            fun x(f: Double) = anchorX + (left + f * width - anchorX) * size + shiftX
            fun y(f: Double) = rowMid + (top + f * height - rowMid) * size + shiftY
            val cy0 = y(ROWS[row][0]); val cy1 = y(ROWS[row][1]); val ch = cy1 - cy0
            fun spot(col: Int, s: DoubleArray, dx: Double = 0.0, dy: Double = 0.0): Double? {
                val cx0 = x(ROW_COLUMNS[row][col][0]); val cw = x(ROW_COLUMNS[row][col][1]) - cx0
                val y0 = cy0 + (s[1] + dy) * ch; val y1 = cy0 + (s[3] + dy) * ch
                val shift = slant * (rowMid - (y0 + y1) / 2) // italic digits lean right going up
                return sums.mean(cx0 + (s[0] + dx) * cw + shift, y0, cx0 + (s[2] + dx) * cw + shift, y1)
            }
            /**
             * A segment a few pixels away from where the layout expects it still counts: upright bars
             * are looked for a little to the left and right, flat bars a little up and down, and the
             * darkest place is kept. Unlit (faint) segments stay faint wherever they are measured.
             */
            fun segment(col: Int, s: DoubleArray, upright: Boolean): Double? {
                var darkest: Double? = null
                for (k in -2..2) {
                    val value = if (upright) spot(col, s, dx = k * 0.035) else spot(col, s, dy = k * 0.02)
                    if (value != null && (darkest == null || value < darkest)) darkest = value
                }
                return darkest
            }
            // Screen brightness of this row: the gaps inside the tens and ones digits.
            val gaps = (1..2).flatMap { col -> GAPS.map { spot(col, it) ?: return null } }
            val screen = gaps.sorted().let { (it[1] + it[2]) / 2 } // middle values, so glare in one gap does not matter
            for (s in 0 until 2) darkness[row * 21 + s] = screen - (segment(0, HALF_SEGMENTS[s], upright = true) ?: return null)
            for (col in 1..2) for (s in 0 until 7) {
                val upright = s == 1 || s == 2 || s == 4 || s == 5
                darkness[row * 21 + col * 7 + s] = screen - (segment(col, SEGMENTS[s], upright) ?: return null)
            }
        }
        if (onlyRow >= 0) return Placement(left, top, width, height, slant, adjust, darkness, 0.0, null)
        val (reading, score) = evaluate(darkness)
        return Placement(left, top, width, height, slant, adjust, darkness, score, reading)
    }

    /**
     * Decides which segments are lit and scores the placement. Each full digit is judged against
     * its own darkest segment, with a screen-wide reference (the typical darkness of clearly lit
     * segments) as a floor: a digit whose darkest segment is far below the reference is empty;
     * otherwise a segment is lit when it is at least half as dark as that digit's darkest one.
     * Score: complete plausible readings first, then how many digits are valid, then contrast.
     */
    private fun evaluate(darkness: DoubleArray): kotlin.Pair<Reading?, Double> {
        // The 48 real spots: 2 hundreds bars and 2 x 7 segments in each row.
        val spots = (0 until 3).flatMap { row -> listOf(0, 1) + (7 until 21).toList() }.let { idx ->
            (0 until 3).flatMap { row -> (listOf(0, 1) + (7 until 21).toList()).map { darkness[row * 21 + it] } }
        }
        // Split into faint and dark the way that separates them best (Otsu). How well they separate
        // (0..1) is the score: a correctly placed layout splits cleanly into lit and unlit; a wrong
        // one has many spots half on a segment.
        val sorted = spots.sorted()
        val total = sorted.sum(); val mean = total / sorted.size
        val variance = sorted.sumOf { (it - mean) * (it - mean) } / sorted.size
        if (variance <= 1e-6) return null to 0.0
        var bestBetween = 0.0; var threshold = 0.0; var low = 0.0
        for (i in 0 until sorted.size - 1) {
            low += sorted[i]
            val n0 = i + 1.0; val n1 = sorted.size - n0
            val m0 = low / n0; val m1 = (total - low) / n1
            val between = n0 * n1 / (sorted.size * sorted.size.toDouble()) * (m1 - m0) * (m1 - m0)
            if (between > bestBetween && n0 >= 12 && n1 >= 6) { bestBetween = between; threshold = (sorted[i] + sorted[i + 1]) / 2 }
        }
        val separation = bestBetween / variance
        val litValues = spots.filter { it > threshold }; val unlitValues = spots.filter { it <= threshold }
        val contrast = if (litValues.isEmpty() || unlitValues.isEmpty()) 0.0 else litValues.average() - unlitValues.average()

        val values = IntArray(3); var complete = true
        for (row in 0 until 3) {
            var number = 0
            val upper = darkness[row * 21] > threshold; val lower = darkness[row * 21 + 1] > threshold
            when {
                upper && lower -> number = 1
                !upper && !lower -> Unit
                else -> complete = false
            }
            for (col in 1..2) {
                var bits = 0
                for (s in 0 until 7) if (darkness[row * 21 + col * 7 + s] > threshold) bits = bits or (1 shl s)
                val digit = PATTERNS[bits]
                if (digit == null) complete = false else number = number * 10 + digit
            }
            values[row] = number
        }
        val (sys, dia, pulse) = values.toList()
        val plausible = complete && sys in 60..260 && dia in 30..160 && pulse in 30..220 && sys > dia
        val reading = if (plausible && contrast >= 10 && separation >= MIN_SEPARATION) Reading(sys, dia, pulse, contrast) else null
        return reading to separation * 1000
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Finds the grey screen inside the picture: the screen is clearly darker than the white
     * plastic around it. Returns left, top, right, bottom (pixels, with a small margin), or null
     * when no screen-shaped dark area is found (then the whole picture is taken as the screen).
     */
    internal fun screenArea(image: SevenSegmentReader.GreyImage): IntArray? {
        val small = resize(image, 160)
        val w = small.width; val h = small.height
        val histogram = IntArray(256)
        small.pixels.forEach { histogram[it.coerceIn(0, 255)]++ }
        val threshold = otsu(histogram, w * h)
        val dark = BooleanArray(w * h) { small.pixels[it] < threshold }
        // Connected dark areas; the screen is the biggest one that is shaped like the screen.
        val label = IntArray(w * h)
        var best: IntArray? = null; var bestArea = 0
        var next = 0
        val queue = IntArray(w * h)
        for (start in 0 until w * h) {
            if (!dark[start] || label[start] != 0) continue
            next++
            var head = 0; var tail = 0
            queue[tail++] = start; label[start] = next
            var minX = w; var minY = h; var maxX = 0; var maxY = 0; var area = 0
            while (head < tail) {
                val i = queue[head++]; val x = i % w; val y = i / w
                area++; minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
                fun visit(j: Int) { if (dark[j] && label[j] == 0) { label[j] = next; queue[tail++] = j } }
                if (x > 0) visit(i - 1); if (x < w - 1) visit(i + 1); if (y > 0) visit(i - w); if (y < h - 1) visit(i + w)
            }
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            val ratio = bw.toDouble() / bh
            val filled = area.toDouble() / (bw * bh)
            val touches = listOf(minX == 0, minY == 0, maxX == w - 1, maxY == h - 1).count { it }
            // Screen-shaped (a bit taller than wide), mostly filled, big, and not the background
            // around the monitor (which touches two or more edges of the picture).
            if (ratio in 0.6..1.05 && filled >= 0.7 && bw >= w * 0.35 && bh >= h * 0.35 && touches <= 1 && area > bestArea) {
                best = intArrayOf(minX, minY, maxX + 1, maxY + 1); bestArea = area
            }
        }
        val box = best ?: return null
        if ((box[2] - box[0]) >= w * 0.95 && (box[3] - box[1]) >= h * 0.95) return null
        val scale = image.width.toDouble() / w
        val marginX = (box[2] - box[0]) * 0.03; val marginY = (box[3] - box[1]) * 0.03
        return intArrayOf(
            ((box[0] - marginX) * scale).roundToInt().coerceIn(0, image.width - 1),
            ((box[1] - marginY) * scale).roundToInt().coerceIn(0, image.height - 1),
            ((box[2] + marginX) * scale).roundToInt().coerceIn(1, image.width),
            ((box[3] + marginY) * scale).roundToInt().coerceIn(1, image.height)
        )
    }

    private fun crop(image: SevenSegmentReader.GreyImage, box: IntArray): SevenSegmentReader.GreyImage {
        val w = box[2] - box[0]; val h = box[3] - box[1]
        return SevenSegmentReader.GreyImage(w, h, IntArray(w * h) { i -> image.pixels[(box[1] + i / w) * image.width + box[0] + i % w] })
    }

    private fun otsu(histogram: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in 0 until 256) sum += i * histogram[i].toDouble()
        var sumB = 0.0; var weightB = 0; var best = 0.0; var threshold = 128
        for (i in 0 until 256) {
            weightB += histogram[i]
            if (weightB == 0) continue
            val weightF = total - weightB
            if (weightF == 0) break
            sumB += i * histogram[i].toDouble()
            val meanB = sumB / weightB; val meanF = (sum - sumB) / weightF
            val between = weightB.toDouble() * weightF * (meanB - meanF) * (meanB - meanF)
            if (between > best) { best = between; threshold = i }
        }
        return threshold
    }

    private fun resize(image: SevenSegmentReader.GreyImage, longest: Int): SevenSegmentReader.GreyImage {
        val scale = longest.toDouble() / max(image.width, image.height)
        if (scale >= 1.0) return image
        val w = max(1, (image.width * scale).roundToInt()); val h = max(1, (image.height * scale).roundToInt())
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = (y / scale).toInt(); val y1 = min(image.height, ((y + 1) / scale).toInt().coerceAtLeast(y0 + 1))
            for (x in 0 until w) {
                val x0 = (x / scale).toInt(); val x1 = min(image.width, ((x + 1) / scale).toInt().coerceAtLeast(x0 + 1))
                var total = 0; var n = 0
                for (yy in y0 until y1) for (xx in x0 until x1) { total += image.pixels[yy * image.width + xx]; n++ }
                out[y * w + x] = total / max(1, n)
            }
        }
        return SevenSegmentReader.GreyImage(w, h, out)
    }

    /** Each pixel minus the average around it, so a screen that is lighter at the top reads the same everywhere. */
    private fun flatten(image: SevenSegmentReader.GreyImage): DoubleArray {
        val w = image.width; val h = image.height
        val sums = Integral(DoubleArray(w * h) { image.pixels[it].toDouble() }, w, h)
        val radius = max(w, h) / 5.0
        return DoubleArray(w * h) { i ->
            val x = i % w; val y = i / w
            image.pixels[i] - (sums.mean(x - radius, y - radius, x + radius, y + radius) ?: image.pixels[i].toDouble())
        }
    }

    /** Sums over rectangles in constant time. */
    private class Integral(values: DoubleArray, val width: Int, val height: Int) {
        private val table = DoubleArray((width + 1) * (height + 1))
        init {
            for (y in 0 until height) {
                var row = 0.0
                for (x in 0 until width) {
                    row += values[y * width + x]
                    table[(y + 1) * (width + 1) + x + 1] = table[y * (width + 1) + x + 1] + row
                }
            }
        }
        fun mean(x0: Double, y0: Double, x1: Double, y1: Double): Double? {
            val l = x0.roundToInt().coerceIn(0, width); val r = x1.roundToInt().coerceIn(0, width)
            val t = y0.roundToInt().coerceIn(0, height); val b = y1.roundToInt().coerceIn(0, height)
            if (r <= l || b <= t) return null
            val sum = table[b * (width + 1) + r] - table[t * (width + 1) + r] - table[b * (width + 1) + l] + table[t * (width + 1) + l]
            return sum / ((r - l) * (b - t))
        }
    }

    /** Set only by the computer test, to print where the block was placed and what was seen. */
    internal var debugLog: ((String) -> Unit)? = null
}
