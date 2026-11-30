package com.vitalink.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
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
import androidx.compose.ui.geometry.Rect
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

/** Same reading needed in this many frames in a row before it is accepted. */
private const val FRAMES_TO_AGREE = 3
/** Minimum time between two OCR attempts, so the phone does not get hot. */
private const val FRAME_INTERVAL_MS = 250L
/** Smaller picture for the digit reader on live frames, so it keeps up with the camera. */
private const val LIVE_WORK_SIZE = 360
/** After this long without a result, suggest tilting the phone or taking a photo. */
private const val SLOW_HINT_MS = 20_000L

/** The guide frame, as a part of the preview size. Shared by the drawing and the crop. */
private fun guideFrame(size: Size): Rect {
    val width = size.width * 0.84f
    val height = width * 0.5f
    val left = (size.width - width) / 2f
    val top = size.height * 0.38f - height / 2f
    return Rect(left, top, left + width, top + height)
}

/**
 * Live camera screen for the weight scale. The patient aims the scale display at the
 * frame; the app reads only what is inside the frame and fills in the weight once the
 * same number is read in several frames in a row. No photo or corner dragging needed.
 */
@Composable
internal fun WeightLiveScanner(
    onDismiss: () -> Unit,
    onDetected: (Double) -> Unit,
    onTakePhotoInstead: () -> Unit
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
    val viewSize = remember { AtomicReference(IntSize.Zero) }
    val busy = remember { AtomicBoolean(false) }
    val finished = remember { AtomicBoolean(false) }
    val lastFrameAt = remember { AtomicLong(0L) }
    var candidateKey by remember { mutableStateOf<Int?>(null) }
    var candidateValue by remember { mutableStateOf<Double?>(null) }
    var agreeCount by remember { mutableIntStateOf(0) }
    var showSlowHint by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(SLOW_HINT_MS)
        showSlowHint = true
    }

    val onFrameResult: (Double?) -> Unit = { value ->
        busy.set(false)
        if (value != null && !finished.get()) {
            val key = (value * 10).roundToInt()
            if (key == candidateKey) agreeCount += 1 else {
                candidateKey = key
                candidateValue = value
                agreeCount = 1
            }
            if (agreeCount >= FRAMES_TO_AGREE) {
                finished.set(true)
                onDetected(value)
            }
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
    }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    LaunchedEffect(lifecycleOwner) {
        val main = Handler(Looper.getMainLooper())
        analysis.setAnalyzer(analysisExecutor) { proxy ->
            val now = SystemClock.elapsedRealtime()
            if (finished.get() || now - lastFrameAt.get() < FRAME_INTERVAL_MS || !busy.compareAndSet(false, true)) {
                proxy.close()
                return@setAnalyzer
            }
            lastFrameAt.set(now)
            val cropped = try {
                val rotation = proxy.imageInfo.rotationDegrees
                val frame = proxy.toBitmap()
                cropToGuide(frame, rotation, viewSize.get())
            } catch (_: Exception) {
                null
            } finally {
                proxy.close()
            }
            if (cropped == null) {
                busy.set(false)
            } else {
                // The seven-segment digit reader first (already on a background thread);
                // general text OCR only when it is not sure.
                val digits = try {
                    SevenSegmentReader.readWeight(MachineOcrScanner.greyOf(cropped), LIVE_WORK_SIZE)
                } catch (_: Throwable) { null }
                if (digits != null) main.post { onFrameResult(digits.kg) }
                else main.post { MachineOcrScanner.scanWeightFrame(cropped, onFrameResult) }
            }
        }
        try {
            val cameraProvider = ProcessCameraProvider.awaitInstance(context)
            provider = cameraProvider
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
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
                modifier = Modifier.fillMaxSize().onSizeChanged { viewSize.set(it) }
            )
            // Darken everything outside the frame so the patient knows where to aim.
            Canvas(Modifier.fillMaxSize()) {
                val frame = guideFrame(size)
                val hole = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(frame, CornerRadius(24f, 24f))) }
                clipPath(hole, clipOp = ClipOp.Difference) {
                    drawRect(Color.Black.copy(alpha = 0.55f))
                }
                drawRoundRect(
                    color = if (agreeCount > 0) Color(0xFF4ADE80) else Color.White,
                    topLeft = Offset(frame.left, frame.top),
                    size = frame.size,
                    cornerRadius = CornerRadius(24f, 24f),
                    style = Stroke(width = 6f)
                )
            }
            Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    AppLanguage.text(
                        "Point the camera at the scale display",
                        "Halakan kamera ke paparan penimbang",
                        "把相机对准体重秤的屏幕",
                        "கேமராவை எடை அளவியின் திரையை நோக்கிக் காட்டவும்"
                    ),
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    AppLanguage.text(
                        "Keep the number inside the frame and hold still.",
                        "Pastikan nombor di dalam bingkai dan jangan bergerak.",
                        "让数字在框里面，手机保持不动。",
                        "எண் சட்டத்தின் உள்ளே இருக்கட்டும், அசையாமல் பிடிக்கவும்."
                    ),
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.weight(1f))
                val status = when {
                    cameraError -> AppLanguage.text(
                        "The camera could not start. Please take a photo instead.",
                        "Kamera tidak dapat dimulakan. Sila ambil gambar.",
                        "相机无法启动，请改用拍照。",
                        "கேமராவைத் தொடங்க முடியவில்லை. படம் எடுக்கவும்."
                    )
                    candidateValue != null -> AppLanguage.text("Reading", "Membaca", "正在读取", "படிக்கிறது") +
                        " ${WeightScanCheck.format(candidateValue!!)} kg " + "●".repeat(agreeCount.coerceAtMost(FRAMES_TO_AGREE)) +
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
                        onClick = onTakePhotoInstead,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                    ) {
                        Text(AppLanguage.text("Take photo", "Ambil gambar", "改用拍照", "படம் எடு"), fontSize = 17.sp)
                    }
                }
            }
        }
    }
}

/**
 * Crops a camera frame to the part shown inside the guide frame. The preview fills the
 * screen and cuts off the frame's edges (FILL_CENTER), so the same scaling is undone here.
 */
private fun cropToGuide(frame: Bitmap, rotationDegrees: Int, view: IntSize): Bitmap? {
    if (view.width <= 0 || view.height <= 0) return null
    val upright = if (rotationDegrees == 0) frame else
        Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, Matrix().apply { postRotate(rotationDegrees.toFloat()) }, true)
    val scale = max(view.width.toFloat() / upright.width, view.height.toFloat() / upright.height)
    val offsetX = (upright.width * scale - view.width) / 2f
    val offsetY = (upright.height * scale - view.height) / 2f
    val guide = guideFrame(Size(view.width.toFloat(), view.height.toFloat()))
    // A small margin so digits touching the frame edge are not cut.
    val marginX = guide.width * 0.04f
    val marginY = guide.height * 0.06f
    val left = ((guide.left - marginX + offsetX) / scale).roundToInt().coerceIn(0, upright.width - 1)
    val top = ((guide.top - marginY + offsetY) / scale).roundToInt().coerceIn(0, upright.height - 1)
    val right = ((guide.right + marginX + offsetX) / scale).roundToInt().coerceIn(left + 1, upright.width)
    val bottom = ((guide.bottom + marginY + offsetY) / scale).roundToInt().coerceIn(top + 1, upright.height)
    if (right - left < 40 || bottom - top < 20) return null
    return Bitmap.createBitmap(upright, left, top, right - left, bottom - top)
}
