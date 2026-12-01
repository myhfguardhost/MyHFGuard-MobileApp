package com.vitalink.app.util

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Tests SevenSegmentReader on a computer (no phone needed).
 *
 *   sh tools/run_seven_segment_reader_self_test.sh            # fake displays + the sample photo
 *   sh tools/run_seven_segment_reader_self_test.sh <folder>   # also real photos in <folder>
 *
 * Real photos must be named with the right answer, e.g.
 *   weight_72.5_bathroom.jpg      bp_128_82_80_omron.jpg
 *
 * Reports how many readings are correct, how many give no reading (the app
 * then falls back to the old method or asks to try again) and how many are
 * WRONG. Wrong readings are the dangerous kind, so the test fails if more
 * than 1 in 100 fake displays are read wrongly.
 */
fun main(args: Array<String>) {
    val out = File(System.getProperty("java.io.tmpdir"), "seven-seg-failures").apply { deleteRecursively(); mkdirs() }
    var failed = false

    // 1. The real monitor photo kept in the project.
    val sample = File("app/src/test/resources/vital_ocr_128_82_80.png")
    if (sample.exists()) {
        val bp = SevenSegmentReader.readBloodPressure(toGrey(ImageIO.read(sample)))
        val ok = bp != null && bp.systolic == 128 && bp.diastolic == 82 && bp.pulse == 80
        // No reading is allowed (the app then uses the old method); a wrong reading is not.
        println("Sample BP photo 128/82/80: " + when { ok -> "correct"; bp == null -> "no reading"; else -> "WRONG $bp" })
        if (bp != null && !ok) failed = true
    }

    // 2. Fake displays.
    val random = Random(20261129)
    if (System.getenv("SEG_STATS") != null) {
        // For tuning: how often each black-and-white version reads the right text.
        val hits = IntArray(8); var n = 0
        val r = Random(7)
        repeat(150) {
            val kg = r.nextInt(350, 1500) / 10.0
            val picture = drawWeight(kg, r)
            val variants = SevenSegmentReader.readAllVariants(toGrey(picture))
            if (variants.none { runs -> runs.any { it.text == "%.1f".format(kg) } }) ImageIO.write(picture, "png", File(out, "stats_weight_${n}_want$kg.png"))
            n++
            variants.forEachIndexed { i, runs -> if (runs.any { it.text == "%.1f".format(kg) }) hits[i]++ }
        }
        println("weight variants right: " + hits.joinToString { "%.0f%%".format(it * 100.0 / n) })
        val bpHits = IntArray(8); var m = 0
        repeat(100) {
            val sys = r.nextInt(90, 200); val dia = r.nextInt(50, (sys - 20).coerceAtMost(115)); val pulse = r.nextInt(48, 125)
            val variants = SevenSegmentReader.readAllVariants(toGrey(drawBloodPressure(sys, dia, pulse, r)))
            m++
            variants.forEachIndexed { i, runs -> val t = runs.map { it.text }; if ("$sys" in t && "$dia" in t && "$pulse" in t) bpHits[i]++ }
        }
        println("bp variants all three numbers seen: " + bpHits.joinToString { "%.0f%%".format(it * 100.0 / m) })
        return
    }
    val weight = Score("Fake weight displays")
    repeat(400) { index ->
        val kg = (random.nextInt(350, 1500)) / 10.0
        val image = drawWeight(kg, random)
        val read = SevenSegmentReader.readWeight(toGrey(image))?.kg
        weight.add(read == null, read != null && kotlin.math.abs(read - kg) < 0.01)
        if (read != null && kotlin.math.abs(read - kg) >= 0.01) ImageIO.write(image, "png", File(out, "weight_${index}_want${kg}_got$read.png"))
        else if (read == null && index < 400) ImageIO.write(image, "png", File(out, "none_weight_${index}_want$kg.png"))
    }
    val bloodPressure = Score("Fake BP displays")
    repeat(300) { index ->
        val sys = random.nextInt(90, 200)
        val dia = random.nextInt(50, (sys - 20).coerceAtMost(115))
        val pulse = random.nextInt(48, 125)
        val image = drawBloodPressure(sys, dia, pulse, random)
        val read = SevenSegmentReader.readBloodPressure(toGrey(image))
        val right = read != null && read.systolic == sys && read.diastolic == dia && read.pulse == pulse
        bloodPressure.add(read == null, right)
        if (read != null && !right) ImageIO.write(image, "png", File(out, "bp_${index}_want${sys}_${dia}_${pulse}_got${read.systolic}_${read.diastolic}_${read.pulse}.png"))
        else if (read == null) ImageIO.write(image, "png", File(out, "none_bp_${index}_want${sys}_${dia}_$pulse.png"))
    }
    // The older layout-based BP reader, used as a second try when the new one gives nothing.
    val older = Score("Older BP reader on the same fake displays")
    val olderRandom = Random(20261130)
    repeat(300) {
        val sys = olderRandom.nextInt(90, 200)
        val dia = olderRandom.nextInt(50, (sys - 20).coerceAtMost(115))
        val pulse = olderRandom.nextInt(48, 125)
        val grey = toGrey(drawBloodPressure(sys, dia, pulse, olderRandom))
        val read = SevenSegmentBpRecognizerCore.recognize(SevenSegmentBpRecognizerCore.GreyImage(grey.width, grey.height, grey.pixels))
        older.add(read == null, read != null && read.systolic == sys && read.diastolic == dia && read.pulse == pulse)
    }
    weight.print(); bloodPressure.print(); older.print()

    // Live weight frames: smaller picture and early stop (quick = true), as the app uses on
    // every frame. Compared with the full reading on the same pictures, for speed and safety.
    // (Blood pressure frames are read fully at the normal size: the early stop saved little
    // time there and gave slightly more wrong readings.)
    val liveRandom = Random(20261201)
    val liveWeight = Score("Live weight (360 px, quick)"); val fullWeight = Score("Full weight on the same pictures")
    var liveMs = 0L; var fullMs = 0L
    repeat(200) {
        val kg = liveRandom.nextInt(350, 1500) / 10.0
        val grey = toGrey(drawWeight(kg, liveRandom))
        var t = System.nanoTime()
        val quick = SevenSegmentReader.readWeight(grey, 360, quick = true)?.kg
        liveMs += (System.nanoTime() - t) / 1_000_000
        t = System.nanoTime()
        val full = SevenSegmentReader.readWeight(grey, 360)?.kg
        fullMs += (System.nanoTime() - t) / 1_000_000
        liveWeight.add(quick == null, quick != null && kotlin.math.abs(quick - kg) < 0.01)
        fullWeight.add(full == null, full != null && kotlin.math.abs(full - kg) < 0.01)
    }
    liveWeight.print(); fullWeight.print()
    println("  time per picture: quick ${liveMs / 200} ms, full ${fullMs / 200} ms")
    // Same limit as above; the live scanner also needs 3 matching frames on top of this.
    if (liveWeight.wrong * 100 > liveWeight.total) failed = true
    // Allowed: at most 1 wrong reading in 100. In the app a wrong weight is also compared with
    // the last weight (WeightScanCheck) and every reading is shown to the patient before saving.
    if (weight.wrong * 100 > weight.total || bloodPressure.wrong * 100 > bloodPressure.total) failed = true

    // Scales with two decimals in steps of 0.05 kg (e.g. 53.95, Swiss Thomas body-fat scale).
    val twoRandom = Random(20261202)
    val twoDecimals = Score("Fake weight displays with 2 decimals")
    repeat(200) { index ->
        val kg = twoRandom.nextInt(700, 3000) * 0.05
        val image = drawWeight(kg, twoRandom, decimals = 2)
        val read = SevenSegmentReader.readWeight(toGrey(image))?.kg
        val right = read != null && kotlin.math.abs(read - kg) < 0.001
        twoDecimals.add(read == null, right)
        if (read != null && !right) ImageIO.write(image, "png", File(out, "weight2_${index}_want${"%.2f".format(kg)}_got$read.png"))
    }
    twoDecimals.print()
    if (twoDecimals.wrong * 100 > twoDecimals.total) failed = true

    // 3. Real photos, if a folder is given.
    args.firstOrNull()?.let { folder ->
        val photos = Score("Real photos")
        File(folder).listFiles()?.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png") }?.sorted()?.forEach { file ->
            val parts = file.nameWithoutExtension.split("_")
            val grey = toGrey(ImageIO.read(file))
            when (parts.firstOrNull()?.lowercase()) {
                "weight" -> {
                    val want = parts.getOrNull(1)?.toDoubleOrNull() ?: return@forEach
                    val read = SevenSegmentReader.readWeight(grey)
                    photos.add(read == null, read != null && kotlin.math.abs(read.kg - want) < 0.01)
                    println("  ${file.name}: want $want, read ${read?.kg ?: "nothing"}")
                }
                "bp" -> {
                    val want = parts.drop(1).take(3).mapNotNull { it.toIntOrNull() }
                    if (want.size < 3) return@forEach
                    val read = SevenSegmentReader.readBloodPressure(grey)
                    val got = read?.let { listOf(it.systolic, it.diastolic, it.pulse) }
                    photos.add(read == null, got == want)
                    println("  ${file.name}: want ${want.joinToString("/")}, read ${got?.joinToString("/") ?: "nothing"}")
                }
            }
        }
        photos.print()
    }

    println("Pictures of wrong / unread fake displays: ${out.path}")
    if (failed) {
        println("FAIL")
        kotlin.system.exitProcess(1)
    }
    println("PASS")
}

private class Score(val name: String) {
    var total = 0; var right = 0; var none = 0; var wrong = 0
    fun add(isNone: Boolean, isRight: Boolean) {
        total++
        when { isRight -> right++; isNone -> none++; else -> wrong++ }
    }
    fun print() {
        if (total == 0) return
        fun pct(n: Int) = "%.1f%%".format(n * 100.0 / total)
        println("$name: $total tested -> correct $right (${pct(right)}), no reading $none (${pct(none)}), WRONG $wrong (${pct(wrong)})")
    }
}

/** For tuning: SEG_OFF=slant,rotate,ghost,shade,glare,blur,noise turns those effects off. */
private val off: Set<String> = (System.getenv("SEG_OFF") ?: "").split(",").toSet()
private fun on(effect: String) = effect !in off

private fun toGrey(image: BufferedImage): SevenSegmentReader.GreyImage {
    val pixels = IntArray(image.width * image.height)
    for (y in 0 until image.height) for (x in 0 until image.width) {
        val rgb = image.getRGB(x, y)
        pixels[y * image.width + x] = (((rgb shr 16) and 255) * 0.299 + ((rgb shr 8) and 255) * 0.587 + (rgb and 255) * 0.114).toInt()
    }
    return SevenSegmentReader.GreyImage(image.width, image.height, pixels)
}

// ------------------------------------------------------------ drawing fake displays

private class Style(val background: Color, val digit: Color, val ghost: Color?, val body: Color)

private fun randomStyle(random: Random): Style {
    fun c(r: Int, g: Int, b: Int) = Color(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    val body = if (random.nextBoolean()) c(225 + random.nextInt(25), 225 + random.nextInt(25), 225 + random.nextInt(25)) else c(30 + random.nextInt(40), 30 + random.nextInt(40), 35 + random.nextInt(40))
    return when (random.nextInt(4)) {
        0, 1 -> { // grey-green LCD, dark digits
            val base = 160 + random.nextInt(55)
            val bg = c(base - 10, base, base - 15)
            val digit = c(25 + random.nextInt(40), 30 + random.nextInt(40), 30 + random.nextInt(40))
            val ghost = if (random.nextInt(3) == 0 && on("ghost")) mix(bg, digit, 0.10 + random.nextDouble() * 0.12) else null
            Style(bg, digit, ghost, body)
        }
        2 -> { // blue backlight, dark digits
            val bg = c(50 + random.nextInt(50), 130 + random.nextInt(50), 210 + random.nextInt(40))
            val digit = c(10 + random.nextInt(30), 20 + random.nextInt(30), 50 + random.nextInt(40))
            val ghost = if (random.nextInt(3) == 0 && on("ghost")) mix(bg, digit, 0.10 + random.nextDouble() * 0.12) else null
            Style(bg, digit, ghost, body)
        }
        else -> { // dark screen, bright red/white/blue digits
            val bg = c(10 + random.nextInt(25), 10 + random.nextInt(25), 12 + random.nextInt(25))
            val digit = listOf(c(240, 50, 40), c(235, 235, 230), c(90, 200, 255))[random.nextInt(3)]
            val ghost = if (random.nextInt(4) == 0 && on("ghost")) mix(bg, digit, 0.08 + random.nextDouble() * 0.08) else null
            Style(bg, digit, ghost, body)
        }
    }
}

private fun mix(a: Color, b: Color, t: Double) = Color(
    (a.red + (b.red - a.red) * t).toInt(), (a.green + (b.green - a.green) * t).toInt(), (a.blue + (b.blue - a.blue) * t).toInt()
)

private val SEGMENTS = mapOf(
    0 to "1110111", 1 to "0010010", 2 to "1011101", 3 to "1011011", 4 to "0111010",
    5 to "1101011", 6 to "1101111", 7 to "1010010", 8 to "1111111", 9 to "1111011"
)

/** Draws one seven-segment digit. Bars that are off are drawn in the ghost colour (if any). */
private fun java.awt.Graphics2D.digit(value: Int, x0: Double, y0: Double, w: Double, h: Double, t: Double, gap: Double, slant: Double, on: Color, ghost: Color?) {
    val bars = SEGMENTS.getValue(value)
    val half = t / 2
    fun lean(x: Double, y: Double) = doubleArrayOf(x + slant * (y0 + h - y), y)
    fun horizontal(x1: Double, x2: Double, y: Double): Path2D.Double {
        val a = x1 + gap; val b = x2 - gap
        return poly(listOf(lean(a, y), lean(a + half, y - half), lean(b - half, y - half), lean(b, y), lean(b - half, y + half), lean(a + half, y + half)))
    }
    fun vertical(x: Double, y1: Double, y2: Double): Path2D.Double {
        val a = y1 + gap; val b = y2 - gap
        return poly(listOf(lean(x, a), lean(x + half, a + half), lean(x + half, b - half), lean(x, b), lean(x - half, b - half), lean(x - half, a + half)))
    }
    val left = x0 + half; val right = x0 + w - half
    val top = y0 + half; val middle = y0 + h / 2; val bottom = y0 + h - half
    val shapes = listOf(
        horizontal(left, right, top), vertical(left, top, middle), vertical(right, top, middle), horizontal(left, right, middle),
        vertical(left, middle, bottom), vertical(right, middle, bottom), horizontal(left, right, bottom)
    )
    shapes.forEachIndexed { index, shape ->
        val lit = bars[index] == '1'
        if (lit) { color = on; fill(shape) } else if (ghost != null) { color = ghost; fill(shape) }
    }
}

private fun poly(points: List<DoubleArray>) = Path2D.Double().apply {
    moveTo(points[0][0], points[0][1]); points.drop(1).forEach { lineTo(it[0], it[1]) }; closePath()
}

private fun java.awt.Graphics2D.number(text: String, x: Double, y: Double, h: Double, style: Style, slant: Double, random: Random, w: Double = h * 0.55): Double {
    var cursor = x
    val t = h * (0.11 + random.nextDouble() * 0.05)
    val gap = h * random.nextDouble() * 0.025
    text.forEach { ch ->
        if (ch == '.') {
            color = style.digit
            val dot = t * 1.1
            fill(java.awt.geom.Rectangle2D.Double(cursor - w * 0.12, y + h - dot, dot, dot))
            cursor += w * 0.18
        } else {
            digit(ch - '0', cursor, y, w, h, t, gap, slant, style.digit, style.ghost)
            cursor += w * 1.32
        }
    }
    return cursor
}

private fun newCanvas(width: Int, height: Int): Pair<BufferedImage, java.awt.Graphics2D> {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    return image to g
}

/** Weight display as the live scanner sees it (only the guide frame) or as a closer/further photo. */
private fun drawWeight(kg: Double, random: Random, decimals: Int = 1): BufferedImage {
    val style = randomStyle(random)
    val width = 600 + random.nextInt(400)
    val height = (width * (0.45 + random.nextDouble() * 0.3)).toInt()
    val (image, g) = newCanvas(width, height)
    g.color = style.body; g.fillRect(0, 0, width, height)
    // The display is most of the frame, with some of the scale around it.
    val marginX = width * (0.02 + random.nextDouble() * 0.12)
    val marginY = height * (0.04 + random.nextDouble() * 0.15)
    val dx = marginX; val dy = marginY; val dw = width - 2 * marginX; val dh = height - 2 * marginY
    g.color = style.background
    g.fill(java.awt.geom.RoundRectangle2D.Double(dx, dy, dw, dh, 20.0, 20.0))
    val rotate = (random.nextDouble() - 0.5) * Math.toRadians(6.0) * (if (on("rotate")) 1 else 0)
    g.rotate(rotate, width / 2.0, height / 2.0)

    val text = "%.${decimals}f".format(kg)
    val slant = if (random.nextInt(3) == 0 || !on("slant")) 0.0 else 0.05 + random.nextDouble() * 0.15
    val ratio = 0.48 + random.nextDouble() * 0.14
    val digitCount = text.length - 1
    val widthPerHeight = ratio * (1.32 * digitCount - 0.14) + slant
    val digitHeight = min(dh * (0.45 + random.nextDouble() * 0.3), dw * 0.82 / widthPerHeight)
    val digitWidth = digitHeight * ratio
    val textWidth = digitHeight * widthPerHeight
    val startX = dx + (dw - textWidth) / 2
    val startY = dy + (dh - digitHeight) / 2
    val end = g.number(text, startX, startY, digitHeight, style, slant, random, digitWidth)
    if (random.nextBoolean()) { // "kg" label
        g.color = style.digit
        g.font = Font("SansSerif", Font.BOLD, (digitHeight * 0.22).toInt().coerceAtLeast(8))
        g.drawString("kg", (end + digitWidth * 0.1).toFloat(), (startY + digitHeight).toFloat())
    }
    if (random.nextInt(3) == 0) { // small icons above the number
        g.color = style.digit
        g.fillRect((dx + dw * 0.1).toInt(), (dy + dh * 0.06).toInt(), (dh * 0.08).toInt(), (dh * 0.06).toInt())
    }
    g.rotate(-rotate, width / 2.0, height / 2.0)
    return finish(image, g, random)
}

private fun drawBloodPressure(sys: Int, dia: Int, pulse: Int, random: Random): BufferedImage {
    val style = randomStyle(random)
    val width = 380 + random.nextInt(300)
    val height = (width * (1.0 + random.nextDouble() * 0.25)).toInt()
    val (image, g) = newCanvas(width, height)
    g.color = style.body; g.fillRect(0, 0, width, height)
    val dx = width * (0.04 + random.nextDouble() * 0.1); val dy = height * (0.04 + random.nextDouble() * 0.1)
    val dw = width - 2 * dx; val dh = height - 2 * dy
    g.color = style.background
    g.fill(java.awt.geom.RoundRectangle2D.Double(dx, dy, dw, dh, 24.0, 24.0))
    val rotate = (random.nextDouble() - 0.5) * Math.toRadians(5.0) * (if (on("rotate")) 1 else 0)
    g.rotate(rotate, width / 2.0, height / 2.0)

    val slant = if (random.nextInt(3) == 0 || !on("slant")) 0.0 else 0.05 + random.nextDouble() * 0.15
    val big = dh * (0.20 + random.nextDouble() * 0.06)
    val small = big * (0.55 + random.nextDouble() * 0.35)
    val rowGap = dh * (0.03 + random.nextDouble() * 0.05)
    val clock = dh * 0.07
    val right = dx + dw * 0.80
    fun rightAligned(value: Int, h: Double, y: Double) {
        val w = h * 0.55
        val text = value.toString()
        val x = right - (text.length * w * 1.32 - w * 0.32)
        g.number(text, x, y, h, style, slant, random, w)
    }
    var y = dy + dh * 0.05
    if (random.nextBoolean()) { // clock and memory digits, small, at the top
        g.number("${random.nextInt(1, 10)}", dx + dw * 0.45, y, clock, style, slant, random)
        g.number("%02d".format(random.nextInt(60)), dx + dw * 0.62, y, clock, style, slant, random)
    }
    y += clock + rowGap
    rightAligned(sys, big, y); y += big + rowGap
    rightAligned(dia, big, y); y += big + rowGap
    rightAligned(pulse, small, y)
    if (random.nextBoolean()) { // memory number "M 12" at the bottom left, smaller than pulse
        g.number("%02d".format(random.nextInt(1, 99)), dx + dw * 0.12, y + small * 0.35, small * 0.6, style, slant, random)
    }
    g.color = style.digit
    g.font = Font("SansSerif", Font.BOLD, (big * 0.16).toInt().coerceAtLeast(7))
    listOf("SYS" to 0.0, "DIA" to 1.0, "PUL" to 2.0).forEach { (label, row) ->
        g.drawString(label, (right + dw * 0.03).toFloat(), (dy + dh * 0.05 + clock + rowGap * (row + 1) + big * row + big * 0.3).toFloat())
    }
    if (random.nextBoolean()) { g.stroke = BasicStroke(2f); g.drawLine((dx + dw * 0.05).toInt(), (dy + dh * 0.05 + clock + rowGap / 2).toInt(), (dx + dw * 0.95).toInt(), (dy + dh * 0.05 + clock + rowGap / 2).toInt()) }
    g.rotate(-rotate, width / 2.0, height / 2.0)
    return finish(image, g, random)
}

/** Adds what real photos have: uneven light, a reflection, blur and camera noise. */
private fun finish(image: BufferedImage, g: java.awt.Graphics2D, random: Random): BufferedImage {
    val width = image.width; val height = image.height
    if (random.nextBoolean() && on("shade")) {
        val dark = Color(0, 0, 0, 40 + random.nextInt(60))
        g.paint = GradientPaint(0f, 0f, Color(0, 0, 0, 0), width.toFloat(), height * random.nextFloat(), dark)
        g.fillRect(0, 0, width, height)
    }
    if (random.nextInt(5) < 2 && on("glare")) { // reflection
        val radius = width * (0.12f + random.nextFloat() * 0.18f)
        val cx = width * random.nextFloat(); val cy = height * random.nextFloat()
        g.paint = RadialGradientPaint(cx, cy, radius, floatArrayOf(0f, 1f),
            arrayOf(Color(255, 255, 255, 60 + random.nextInt(80)), Color(255, 255, 255, 0)))
        g.fillRect(0, 0, width, height)
    }
    g.dispose()
    var result = image
    val blur = if (on("blur")) random.nextInt(3) else 0
    if (blur > 0) {
        val size = blur * 2 + 1
        result = ConvolveOp(Kernel(size, size, FloatArray(size * size) { 1f / (size * size) }), ConvolveOp.EDGE_NO_OP, null).filter(result, null)
    }
    val noise = if (on("noise")) 2.0 + random.nextDouble() * 7 else 0.0
    for (y in 0 until height) for (x in 0 until width) {
        val rgb = result.getRGB(x, y)
        val n = (java.util.Random(random.nextLong()).nextGaussian() * noise).toInt()
        fun ch(v: Int) = (v + n).coerceIn(0, 255)
        result.setRGB(x, y, (ch((rgb shr 16) and 255) shl 16) or (ch((rgb shr 8) and 255) shl 8) or ch(rgb and 255))
    }
    return result
}

@Suppress("unused")
private fun keep() = max(1, 2)
