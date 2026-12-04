package com.vitalink.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vitalink.app.util.AppLanguage
import com.vitalink.app.util.BpMonitorReader
import com.vitalink.app.util.MachineOcrScanner
import com.vitalink.app.util.SevenSegmentReader
import com.vitalink.app.util.WeightScanCheck
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

/** A reading is accepted when it is seen this many times among the last [RECENT_READINGS] readings. */
private const val FRAMES_TO_AGREE = 3
private const val RECENT_READINGS = 5
/** With this many matching readings the patient may accept the reading with a button (e.g. the scale display went off). */
private const val FRAMES_TO_OFFER = 2
/** Photos taken one after another when the patient presses "Take photo". */
private const val PHOTOS_PER_SHOT = 3
/** Minimum time between two frames that are read, so the phone does not get hot. */
private const val FRAME_INTERVAL_MS = 250L
/** After this long without a result, suggest tilting the phone or taking a photo. */
private const val SLOW_HINT_MS = 20_000L

/**
 * What one kind of machine needs from the live scanner. Weight and blood pressure use the
 * same scanner and the same steps; only the texts, how the number is found and the readers differ.
 */
internal class LiveDisplayKind<T : Any>(
    /** Guide frame width as a part of the screen width, and its height as a part of its width. */
    val frameWidth: Float,
    val frameHeightRatio: Float,
    val title: String,
    val hint: String,
    /** General text OCR (ML Kit, five image versions) for the same frame area. Called on the main thread. */
    val readText: (Bitmap, (T?) -> Unit) -> Unit,
    /** Seven-segment digit reader for the found area of a live frame. Runs on the camera thread; null when not sure. */
    val readDigits: (Bitmap) -> T?,
    /** Digit reader for a full-size photo of the frame area (slower, more careful). Runs on a background thread. */
    val readPhoto: (Bitmap) -> T?,
    /** Text shown while a reading is being confirmed, e.g. "72.5 kg". */
    val label: (T) -> String,
    /** Which part of a reading must match between frames (all of it, unless set). */
    val agreeKey: (T) -> Any = { it },
    /** Joins the matching frames' readings into the one that is filled in. */
    val combine: (List<T>) -> T = { it.last() }
)

/** A part of a picture, as fractions (0..1) of its width and height. */
private data class Region(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Weights are compared to 0.01 kg, so 53.95 and 53.950 count as the same. */
private fun roundKg(kg: Double) = (kg * 100).roundToInt() / 100.0

/** Weight scale: the tallest number on the display. */
internal fun weightLiveKind() = LiveDisplayKind(
    frameWidth = 0.84f,
    frameHeightRatio = 0.5f,
    title = AppLanguage.text(
        "Point the camera at the scale display",
        "Halakan kamera ke paparan penimbang",
        "把相机对准体重秤的屏幕",
        "கேமராவை எடை அளவியின் திரையை நோக்கிக் காட்டவும்"
    ),
    hint = AppLanguage.text(
        "Put only the number display inside the frame, close enough to fill it, and hold still.",
        "Letakkan paparan nombor sahaja di dalam bingkai, cukup dekat untuk memenuhinya, dan jangan bergerak.",
        "只把数字屏幕放进框里，靠近一点让它填满框，手机保持不动。",
        "எண் திரையை மட்டும் சட்டத்தின் உள்ளே வைத்து, அதை நிரப்பும் அளவுக்கு அருகில் வந்து, அசையாமல் பிடிக்கவும்."
    ),
    readText = { bitmap, done -> MachineOcrScanner.scanWeightFrame(bitmap) { kg -> done(kg?.let(::roundKg)) } },
    // Live frames: smaller picture and early stop (tested in tools/SevenSegmentReaderSelfTest.kt).
    readDigits = { bitmap -> SevenSegmentReader.readWeight(MachineOcrScanner.greyOf(bitmap), 360, quick = true)?.let { roundKg(it.kg) } },
    readPhoto = { bitmap -> SevenSegmentReader.readWeight(MachineOcrScanner.greyOf(bitmap))?.let { roundKg(it.kg) } },
    label = { kg -> "${WeightScanCheck.format(kg)} kg" }
)

/** Blood pressure monitor: SYS, DIA and pulse in one column. */
internal fun bloodPressureLiveKind() = LiveDisplayKind(
    frameWidth = 0.72f,
    frameHeightRatio = 1.2f,
    title = AppLanguage.text(
        "Point the camera at the blood pressure monitor",
        "Halakan kamera ke monitor tekanan darah",
        "把相机对准血压计的屏幕",
        "கேமராவை இரத்த அழுத்த அளவியின் திரையை நோக்கிக் காட்டவும்"
    ),
    hint = AppLanguage.text(
        "Put only the grey number screen inside the frame, close enough to fill it, and hold still.",
        "Letakkan skrin nombor kelabu sahaja di dalam bingkai, cukup dekat untuk memenuhinya, dan jangan bergerak.",
        "只把灰色的数字屏幕放进框里，靠近一点让它填满框，手机保持不动。",
        "சாம்பல் நிற எண் திரையை மட்டும் சட்டத்தின் உள்ளே வைத்து, அதை நிரப்பும் அளவுக்கு அருகில் வந்து, அசையாமல் பிடிக்கவும்."
    ),
    readText = { bitmap, done ->
        MachineOcrScanner.scanBloodPressureFrame(bitmap) { done(it?.let { bp -> BpScan(bp.systolic, bp.diastolic, bp.pulse) }) }
    },
    readDigits = ::readBloodPressureDigits,
    readPhoto = ::readBloodPressureDigits,
    label = { bp -> "${bp.systolic}/${bp.diastolic}  ♥ ${bp.pulse ?: "?"}" },
    // SYS and DIA must match between frames. The pulse is harder to read on the grey-screen
    // monitor and changes between frames, so it is filled in only when the same pulse was read
    // at least twice; otherwise it is left for the patient to type.
    agreeKey = { bp -> bp.systolic to bp.diastolic },
    combine = { scans ->
        val pulse = scans.mapNotNull { it.pulse }.groupingBy { it }.eachCount()
            .filter { it.value >= 2 }.maxByOrNull { it.value }?.key
        BpScan(scans.first().systolic, scans.first().diastolic, pulse)
    }
)

/** A blood pressure scan. [pulse] is null when only SYS and DIA could be read (the patient types the pulse). */
internal data class BpScan(val systolic: Int, val diastolic: Int, val pulse: Int?)

private fun readBloodPressureDigits(bitmap: Bitmap): BpScan? {
    val grey = MachineOcrScanner.greyOf(bitmap)
    // The team's grey-screen monitor first (the other readers rarely read it and take time),
    // then the general seven-segment reader for other monitors.
    BpMonitorReader.read(grey)?.let { return BpScan(it.systolic, it.diastolic, it.pulse) }
    return SevenSegmentReader.readBloodPressure(grey)?.let { BpScan(it.systolic, it.diastolic, it.pulse) }
}

/** The guide frame on the screen (pixels of the preview). Shared by the drawing and the crop. */
private fun guideFrame(view: IntSize, kind: LiveDisplayKind<*>): FloatArray {
    val width = view.width * kind.frameWidth
    val height = (width * kind.frameHeightRatio).coerceAtMost(view.height * 0.55f)
    val left = (view.width - width) / 2f
    val top = view.height * 0.40f - height / 2f
    return floatArrayOf(left, top, left + width, top + height)
}

/**
 * The guide frame as a part (fractions) of an upright camera picture of [pictureWidth] x
 * [pictureHeight], with a small margin so digits touching the frame edge are not cut.
 * The preview fills the screen and cuts off the picture's edges (FILL_CENTER), so the same
 * scaling is undone here. Photos have the same view as the preview (both 4:3).
 */
private fun guideRegion(view: IntSize, pictureWidth: Int, pictureHeight: Int, kind: LiveDisplayKind<*>): Region? {
    if (view.width <= 0 || view.height <= 0 || pictureWidth <= 0 || pictureHeight <= 0) return null
    val scale = max(view.width.toFloat() / pictureWidth, view.height.toFloat() / pictureHeight)
    val offsetX = (pictureWidth * scale - view.width) / 2f
    val offsetY = (pictureHeight * scale - view.height) / 2f
    val (left, top, right, bottom) = guideFrame(view, kind).toList()
    val marginX = (right - left) * 0.04f
    val marginY = (bottom - top) * 0.06f
    return Region(
        ((left - marginX + offsetX) / scale / pictureWidth).coerceIn(0f, 1f),
        ((top - marginY + offsetY) / scale / pictureHeight).coerceIn(0f, 1f),
        ((right + marginX + offsetX) / scale / pictureWidth).coerceIn(0f, 1f),
        ((bottom + marginY + offsetY) / scale / pictureHeight).coerceIn(0f, 1f)
    )
}

/**
 * Live camera screen for a machine display (weight scale or blood pressure monitor).
 * The patient aims the display at the frame; the app reads only what is inside the frame
 * and fills in the reading once the same reading is seen in 3 of the last 5 readings.
 *
 * Each frame: the seven-segment digit reader reads the frame area. On every third frame
 * it is not sure about, general text OCR (ML Kit) reads the same area instead (slower).
 * Every reading is still checked by the patient before saving.
 *
 * "Take photo" takes [PHOTOS_PER_SHOT] photos with the same camera, keeps only the frame area,
 * and reads them carefully. If they agree, that is the reading; otherwise the middle photo goes
 * to [onPhotoNotRead] (ML Kit, then the server). [onSystemCamera] is used only when the in-app
 * photo cannot be taken.
 */
@Composable
internal fun <T : Any> LiveDisplayScanner(
    kind: LiveDisplayKind<T>,
    onDismiss: () -> Unit,
    onDetected: (T) -> Unit,
    onPhotoNotRead: (Bitmap) -> Unit,
    onSystemCamera: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView mode works inside a Compose dialog.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val viewSizeNow = remember { AtomicReference(IntSize.Zero) }
    val busy = remember { AtomicBoolean(false) }
    val finished = remember { AtomicBoolean(false) }
    val lastFrameAt = remember { AtomicLong(0L) }
    val savedFrames = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    // The last few readings (frames with no reading are skipped, so a blinking or
    // blank display does not throw away what was already read).
    var recent by remember { mutableStateOf(listOf<T>()) }
    val bestKey = recent.groupingBy { kind.agreeKey(it) }.eachCount().maxByOrNull { it.value }
    val candidate = bestKey?.let { key -> kind.combine(recent.filter { kind.agreeKey(it) == key.key }) }
    val agreeCount = bestKey?.value ?: 0
    var showSlowHint by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }
    var takingPhoto by remember { mutableStateOf(false) }
    val photoBusy = remember { AtomicBoolean(false) }

    LaunchedEffect(Unit) {
        delay(SLOW_HINT_MS)
        showSlowHint = true
    }

    fun accept(value: T) {
        if (finished.compareAndSet(false, true)) onDetected(value)
    }

    val onFrameResult: (T?) -> Unit = { value ->
        busy.set(false)
        if (value != null && !finished.get()) {
            recent = (recent + value).takeLast(RECENT_READINGS)
            val same = recent.filter { kind.agreeKey(it) == kind.agreeKey(value) }
            if (same.size >= FRAMES_TO_AGREE) accept(kind.combine(same))
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    fun fourByThree(width: Int, height: Int) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(android.util.Size(width, height), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
        .build()
    val analysis = remember {
        // Large enough for small display digits; the text OCR and digit reader shrink it further.
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(fourByThree(1280, 960))
            .build()
    }
    val imageCapture = remember {
        // About 2 megapixels: sharp enough for the digits, small enough for 3 photos in memory.
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(fourByThree(1600, 1200))
            .build()
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var photoBound by remember { mutableStateOf(false) }

    /** Takes [PHOTOS_PER_SHOT] photos, keeps the frame area and reads them together. */
    fun takePhotos() {
        if (takingPhoto || finished.get()) return
        if (!photoBound) { finished.set(true); onSystemCamera(); return }
        takingPhoto = true
        photoBusy.set(true)
        val main = Handler(Looper.getMainLooper())
        val crops = mutableListOf<Bitmap>()
        fun done() {
            analysisExecutor.execute {
                val readings = crops.map { crop -> try { kind.readPhoto(crop) } catch (_: Throwable) { null } }
                val read = readings.filterNotNull()
                val agreed = read.groupingBy { kind.agreeKey(it) }.eachCount()
                    .filter { it.value >= 2 }.maxByOrNull { it.value }?.key
                    ?.let { key -> kind.combine(read.filter { kind.agreeKey(it) == key }) }
                main.post {
                    takingPhoto = false
                    photoBusy.set(false)
                    when {
                        finished.get() -> Unit
                        agreed != null -> accept(agreed)
                        crops.isNotEmpty() -> { finished.set(true); onPhotoNotRead(crops[crops.size / 2]) }
                        else -> { finished.set(true); onSystemCamera() }
                    }
                }
            }
        }
        fun shoot(left: Int) {
            if (left == 0) { done(); return }
            imageCapture.takePicture(analysisExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val photo = upright(image.toBitmap(), image.imageInfo.rotationDegrees)
                        guideRegion(viewSizeNow.get(), photo.width, photo.height, kind)
                            ?.let { cropRegion(photo, it) }?.let { crops += it }
                    } catch (_: Exception) {
                    } finally {
                        image.close()
                    }
                    shoot(left - 1)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (crops.isEmpty()) main.post { takingPhoto = false; photoBusy.set(false); finished.set(true); onSystemCamera() } else done()
                }
            })
        }
        shoot(PHOTOS_PER_SHOT)
    }

    LaunchedEffect(lifecycleOwner) {
        val main = Handler(Looper.getMainLooper())
        analysis.setAnalyzer(analysisExecutor) { proxy ->
            val now = SystemClock.elapsedRealtime()
            if (finished.get() || photoBusy.get() || now - lastFrameAt.get() < FRAME_INTERVAL_MS || !busy.compareAndSet(false, true)) {
                proxy.close()
                return@setAnalyzer
            }
            lastFrameAt.set(now)
            val frame = try {
                upright(proxy.toBitmap(), proxy.imageInfo.rotationDegrees)
            } catch (_: Exception) {
                null
            } finally {
                proxy.close()
            }
            val crop = frame?.let { picture ->
                guideRegion(viewSizeNow.get(), picture.width, picture.height, kind)?.let { cropRegion(picture, it) }
            }
            if (crop == null) { busy.set(false); return@setAnalyzer }
            saveTestFrame(context, kind, crop, savedFrames)

            // The seven-segment digit reader first; when it is not sure, general text OCR
            // (five image versions) reads the same frame. Slower, but every frame gets both tries.
            val digits = try { kind.readDigits(crop) } catch (_: Throwable) { null }
            if (digits != null) main.post { onFrameResult(digits) }
            else main.post { kind.readText(crop, onFrameResult) }
        }
        try {
            val cameraProvider = ProcessCameraProvider.awaitInstance(context)
            provider = cameraProvider
            val preview = Preview.Builder().setResolutionSelector(fourByThree(1280, 960)).build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }
            cameraProvider.unbindAll()
            photoBound = try {
                cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, imageCapture)
                true
            } catch (_: IllegalArgumentException) {
                // A few phones cannot run preview, live reading and photos together:
                // keep live reading; "Take photo" then opens the normal camera app.
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                false
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            cameraError = true
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            finished.set(true)
            analysis.clearAnalyzer()
            provider?.unbindAll()
            analysisExecutor.shutdown()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize().onSizeChanged { viewSize = it; viewSizeNow.set(it) }
            )
            // Darken everything outside the frame so the patient knows where to aim.
            Canvas(Modifier.fillMaxSize()) {
                val (left, top, right, bottom) = guideFrame(IntSize(size.width.toInt(), size.height.toInt()), kind).toList()
                val frame = androidx.compose.ui.geometry.RoundRect(left, top, right, bottom, CornerRadius(24f, 24f))
                clipPath(Path().apply { addRoundRect(frame) }, clipOp = ClipOp.Difference) {
                    drawRect(Color.Black.copy(alpha = 0.55f))
                }
                drawRoundRect(
                    color = if (agreeCount > 0) Color(0xFF4ADE80) else Color.White,
                    topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top),
                    cornerRadius = CornerRadius(24f, 24f),
                    style = Stroke(width = 6f)
                )
            }
            Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.45f)) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(kind.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(4.dp))
                        Text(kind.hint, color = Color.White.copy(alpha = 0.9f), fontSize = 15.sp, textAlign = TextAlign.Center)
                    }
                }
                Spacer(Modifier.weight(1f))
                val reading = candidate
                val status = when {
                    takingPhoto -> AppLanguage.text("Taking photos… hold still", "Mengambil gambar… jangan bergerak", "正在拍照……请保持不动", "படம் எடுக்கிறது… அசையாமல் பிடிக்கவும்")
                    cameraError -> AppLanguage.text(
                        "The camera could not start. Please take a photo instead.",
                        "Kamera tidak dapat dimulakan. Sila ambil gambar.",
                        "相机无法启动，请改用拍照。",
                        "கேமராவைத் தொடங்க முடியவில்லை. படம் எடுக்கவும்."
                    )
                    reading != null -> AppLanguage.text("Reading", "Membaca", "正在读取", "படிக்கிறது") +
                        " ${kind.label(reading)} " + "●".repeat(agreeCount.coerceAtMost(FRAMES_TO_AGREE)) +
                        "○".repeat((FRAMES_TO_AGREE - agreeCount).coerceAtLeast(0))
                    else -> AppLanguage.text("Looking for the number…", "Mencari nombor…", "正在寻找数字……", "எண்ணைத் தேடுகிறது…")
                }
                Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.6f)) {
                    Text(
                        status,
                        Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                }
                // Read twice the same but the display went off before the third time:
                // let the patient accept it (it is checked again before saving).
                if (reading != null && agreeCount >= FRAMES_TO_OFFER && !takingPhoto) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { accept(reading) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A))
                    ) {
                        Text(AppLanguage.text("Use", "Guna", "使用", "பயன்படுத்து") + " ${kind.label(reading)}?", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (showSlowHint && !cameraError) {
                    Spacer(Modifier.height(10.dp))
                    Surface(shape = RoundedCornerShape(16.dp), color = Color(0xFFFFF4E5)) {
                        Text(
                            AppLanguage.text(
                                "Can't read it? Tilt the phone a little to avoid reflections, move closer, or take a photo instead.",
                                "Tidak dapat dibaca? Condongkan telefon sedikit untuk elak pantulan, dekatkan, atau ambil gambar.",
                                "读不到？手机稍微斜一点避开反光、再靠近一点，或者改用拍照。",
                                "படிக்க முடியவில்லையா? பிரதிபலிப்பைத் தவிர்க்கத் தொலைபேசியைச் சற்றுச் சாய்க்கவும், அருகில் வரவும், அல்லது படம் எடுக்கவும்."
                            ),
                            Modifier.padding(12.dp),
                            color = Color(0xFF8A4B00),
                            textAlign = TextAlign.Center
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                    ) {
                        Text(AppLanguage.text("Cancel", "Batal", "取消", "ரத்து"), fontSize = 17.sp)
                    }
                    Button(
                        onClick = { if (cameraError) { finished.set(true); onSystemCamera() } else takePhotos() },
                        enabled = !takingPhoto,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                    ) {
                        Text(AppLanguage.text("Take photo", "Ambil gambar", "改用拍照", "படம் எடு"), fontSize = 17.sp)
                    }
                }
            }
        }
    }
}

/** The camera picture turned upright. */
private fun upright(frame: Bitmap, rotationDegrees: Int): Bitmap =
    if (rotationDegrees % 360 == 0) frame
    else Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, Matrix().apply { postRotate(rotationDegrees.toFloat()) }, true)

/** The part of an upright picture inside [region] (fractions of its size). */
private fun cropRegion(picture: Bitmap, region: Region): Bitmap? {
    val left = (region.left * picture.width).roundToInt().coerceIn(0, picture.width - 1)
    val top = (region.top * picture.height).roundToInt().coerceIn(0, picture.height - 1)
    val right = (region.right * picture.width).roundToInt().coerceIn(left + 1, picture.width)
    val bottom = (region.bottom * picture.height).roundToInt().coerceIn(top + 1, picture.height)
    if (right - left < 40 || bottom - top < 20) return null
    return Bitmap.createBitmap(picture, left, top, right - left, bottom - top)
}

/**
 * Only in a build made with -PsaveOcrFrames=true (never in an APK given out): keeps up to [TEST_FRAMES] of the framed pictures of
 * one scan in the app's own folder on the phone (Android/data/<app>/files/ocr_frames), so the
 * readers can be checked on a computer with exactly what the camera saw. Only the machine
 * screen inside the frame is kept; older pictures are replaced by each new scan.
 */
private fun saveTestFrame(context: android.content.Context, kind: LiveDisplayKind<*>, crop: Bitmap, saved: java.util.concurrent.atomic.AtomicInteger) {
    if (!com.vitalink.app.BuildConfig.SAVE_OCR_FRAMES) return
    val index = saved.getAndIncrement()
    if (index >= TEST_FRAMES || index % 2 != 0) return
    try {
        val folder = java.io.File(context.getExternalFilesDir(null), "ocr_frames").apply { mkdirs() }
        if (index == 0) folder.listFiles()?.forEach { it.delete() }
        val name = (if (kind.frameHeightRatio > 1f) "bp" else "weight") + "_%02d.jpg".format(index / 2)
        java.io.FileOutputStream(java.io.File(folder, name)).use { crop.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    } catch (_: Exception) {
    }
}

private const val TEST_FRAMES = 40
