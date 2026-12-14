package com.vitalink.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vitalink.app.util.AppLanguage
import kotlinx.coroutines.delay
import org.json.JSONArray

/**
 * The client's education videos, stored in the app (res/raw/edu_en_NN.mp4 and edu_ms_NN.mp4).
 * Malay plays the Malay video; English, Chinese and Tamil play the English video
 * (the client only made English and Malay versions).
 *
 * Captions shown under the video: assets/education/edu_NN_<lang>.json
 * (en and ms from each video's own narration; zh and ta translated from the English).
 * Chinese and Tamil can also play a translated voice, res/raw/edu_NN_zh.mp3 / edu_NN_ta.mp3,
 * with the English video muted. All of these are made by tools/make_video_captions_azure.py.
 */
fun educationCatalogue(context: Context): List<EducationVideoUi> {
    val language = AppLanguage.current.storageValue
    val videoLanguage = if (language == "ms") "ms" else "en"
    val desc = AppLanguage.text(
        "Offline video • Watch to earn 10 coins",
        "Video luar talian • Tonton untuk mendapat 10 syiling",
        "离线视频（英语）• 观看可获得10枚金币",
        "இணையமில்லா காணொளி (ஆங்கிலம்) • பார்த்து 10 நாணயங்கள் பெறுங்கள்"
    )
    return educationTopicsWithVideo().map { topic ->
        val resource = "edu_${videoLanguage}_${topic.file}"
        EducationVideoUi(
            key = topic.id,
            title = topic.title,
            desc = desc,
            url = "",
            localRawResId = context.resources.getIdentifier(resource, "raw", context.packageName),
            captionResource = "edu_${topic.file}"
        )
    }
}

private data class Caption(val start: Int, val end: Int, val text: String)

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun clock(ms: Int): String { val s = ms.coerceAtLeast(0) / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun OfflineEducationPlayer(video: EducationVideoUi, watchKey: String, onDismiss: () -> Unit, onCompleted: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val language = AppLanguage.current.storageValue
    // Chinese and Tamil watch the English video, so they get a translated voice.
    val translatedLanguage = language == "zh" || language == "ta"
    fun read(lang: String): List<Caption> = runCatching {
        val data = JSONArray(context.assets.open("education/${video.captionResource}_$lang.json").bufferedReader().use { it.readText() })
        (0 until data.length()).map { i -> data.getJSONObject(i).let { Caption(it.getInt("start"), it.getInt("end"), it.getString("text")) } }
    }.getOrDefault(emptyList())
    val englishCaptions = remember(video.key) { read("en") }
    val captions = remember(video.key, language) {
        val chosen = read(language)
        if (chosen.isNotEmpty()) language to chosen else "en" to englishCaptions
    }
    val narrationId = remember(video.key, language) {
        if (translatedLanguage) context.resources.getIdentifier("${video.captionResource}_$language", "raw", context.packageName) else 0
    }
    val narration = remember(video.key, language) {
        if (narrationId != 0) android.media.MediaPlayer.create(context, narrationId) else null
    }
    DisposableEffect(narration) { onDispose { narration?.release() } }
    // Without a voice file, the phone's own text-to-speech reads the translated captions.
    var ttsReady by remember(video.key, language) { mutableStateOf(false) }
    var speech by remember { mutableStateOf<android.speech.tts.TextToSpeech?>(null) }
    DisposableEffect(video.key, language) {
        val engine = if (translatedLanguage) android.speech.tts.TextToSpeech(context) { result ->
            if (result == android.speech.tts.TextToSpeech.SUCCESS) {
                val locale = java.util.Locale.forLanguageTag(if (language == "zh") "zh-CN" else "ta-IN")
                ttsReady = (speech?.setLanguage(locale) ?: android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) >= 0
            }
        } else null
        speech = engine
        onDispose { engine?.stop(); engine?.shutdown(); speech = null }
    }
    var translatedAudio by remember(video.key, language) { mutableStateOf(translatedLanguage) }
    val useSpeech = translatedAudio && narration == null && ttsReady && captions.first == language
    var videoAudio by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    LaunchedEffect(videoAudio, translatedAudio, narration, useSpeech) {
        val volume = if (translatedAudio && (narration != null || useSpeech)) 0f else 1f
        runCatching { videoAudio?.setVolume(volume, volume) }
        if (!translatedAudio) runCatching { narration?.pause() }
    }
    // Original (English) audio shows the English captions, so the words match what is heard.
    val shownCaptions = remember(captions, englishCaptions, translatedAudio) {
        if (translatedLanguage && !translatedAudio) "en" to englishCaptions else captions
    }
    var caption by remember { mutableStateOf("") }
    var positionMs by remember { mutableStateOf(0) }
    // The video view that has finished loading; a new one is made each time the phone turns.
    var readyView by remember { mutableStateOf<VideoView?>(null) }
    var durationMs by remember { mutableStateOf(0) }
    var dragMs by remember { mutableStateOf<Float?>(null) }
    // Full screen turns the phone sideways; closing the video puts it back.
    val activity = remember(context) { context.findActivity() }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(activity) { onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
    // Shown for a few seconds when someone tries to drag past the part already watched.
    var skipWarning by remember { mutableStateOf(false) }
    LaunchedEffect(skipWarning) { if (skipWarning) { delay(2000); skipWarning = false } }
    fun setFullScreen(on: Boolean) {
        activity?.requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    val skipMessage = AppLanguage.text(
        "Skipping ahead is not allowed. Please keep watching.",
        "Tidak boleh melangkau ke hadapan. Sila teruskan menonton.",
        "不能快进，请继续观看。",
        "முன்னோக்கித் தவிர்க்க முடியாது. தொடர்ந்து பார்க்கவும்."
    )
    var lastSpoken by remember(video.key, language) { mutableStateOf("") }
    val prefs = remember { context.getSharedPreferences("education_watch_coverage", Context.MODE_PRIVATE) }
    val coverage = remember(watchKey) { WatchCoverage(prefs.getStringSet(watchKey, emptySet()).orEmpty().mapNotNull(String::toIntOrNull).toSet()) }
    // The furthest point already watched. The seek bar can go back to anything before it but not past it,
    // so the video cannot be skipped to collect coins (same rule as the website).
    var furthestMs by remember(watchKey) { mutableStateOf(((coverage.seconds.maxOrNull() ?: -1) + 1) * 1000) }
    var isPlaying by remember { mutableStateOf(false) }
    // True when the person paused (or left the app). The video stays paused until they press play,
    // even when the phone turns or the video reloads.
    var userPaused by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<VideoView?>(null) }
    var status by remember { mutableStateOf("") }
    var awarded by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    val completed by rememberUpdatedState(onCompleted)
    fun save() { prefs.edit().putStringSet(watchKey, coverage.seconds.map(Int::toString).toSet()).apply() }
    DisposableEffect(owner, video.key) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                foreground = false
                player?.pause()
                userPaused = true
                // The video reloads when the app comes back; keep the last position until then.
                readyView = null
                save()
            }
            if (event == Lifecycle.Event.ON_START) foreground = true
        }
        owner.lifecycle.addObserver(observer)
        onDispose { save(); owner.lifecycle.removeObserver(observer); player?.stopPlayback(); player = null }
    }
    LaunchedEffect(player, foreground, narration, translatedAudio, useSpeech, shownCaptions) {
        var ticks = 0
        while (true) {
            // Save watch progress every 5 seconds, so it is not lost if the app is closed suddenly.
            if (++ticks % 20 == 0) save()
            val view = player
            if (view != null) {
                val position = view.currentPosition
                if (view.duration > 0) durationMs = view.duration
                if (readyView === view) {
                    if (userPaused && view.isPlaying) view.pause()
                    positionMs = position
                    val playing = foreground && view.isPlaying
                    isPlaying = playing
                    coverage.sample(position, playing)
                    if (playing && position > furthestMs) furthestMs = position
                    runCatching {
                        narration?.let { audio ->
                            if (translatedAudio && playing) {
                                if (kotlin.math.abs(audio.currentPosition - position) > 650) audio.seekTo(position)
                                if (!audio.isPlaying) audio.start()
                            } else if (audio.isPlaying) audio.pause()
                        }
                    }
                    caption = shownCaptions.second.lastOrNull { position >= it.start && position < it.end }?.text.orEmpty()
                    if (useSpeech && playing && caption.isNotBlank() && caption != lastSpoken) {
                        speech?.speak(caption, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "video-caption")
                        lastSpoken = caption
                    } else if (!playing || !useSpeech) {
                        speech?.stop()
                        lastSpoken = ""
                    }
                }
            }
            delay(250)
        }
    }
    fun togglePlay() {
        if (player?.isPlaying == true) { userPaused = true; player?.pause(); narration?.pause(); speech?.stop(); isPlaying = false }
        else { userPaused = false; player?.start(); isPlaying = true }
    }
    // In full screen the status message (e.g. "Completed") shows on the video for 4 seconds only.
    var statusVisible by remember { mutableStateOf(false) }
    LaunchedEffect(status) { if (status.isNotEmpty()) { statusVisible = true; delay(4000); statusVisible = false } }
    // Long captions (mostly Tamil) use a smaller font so the whole sentence fits.
    @Composable fun captionStyle(text: String) =
        when {
            text.length > 170 -> MaterialTheme.typography.bodySmall
            text.length > 110 -> MaterialTheme.typography.bodyMedium
            else -> MaterialTheme.typography.bodyLarge
        }
    // Full screen hides the controls so they don't cover the video; one tap shows them.
    var controlsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(landscape) { controlsVisible = !landscape || !isPlaying }
    LaunchedEffect(controlsVisible, dragMs == null, isPlaying, landscape) {
        // Hide again after 3 seconds, unless paused or the seek bar is being dragged.
        if (landscape && controlsVisible && dragMs == null && isPlaying) { delay(3000); controlsVisible = false }
    }
    // The dialog window is rebuilt when the phone turns, so it fills the new screen size;
    // the video carries on from the same point.
    key(landscape) { Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Full screen: hide the status and navigation bars while the phone is sideways.
        val dialogView = LocalView.current
        LaunchedEffect(landscape) {
            val window = ((dialogView as? DialogWindowProvider) ?: (dialogView.parent as? DialogWindowProvider))?.window ?: return@LaunchedEffect
            val bars = WindowCompat.getInsetsController(window, dialogView)
            if (landscape) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
            } else bars.show(WindowInsetsCompat.Type.systemBars())
            // Compose keeps the dialog clear of the notch and bars, so black out the
            // thin strips around it to make it look like true full screen.
            window.setDimAmount(if (landscape) 1f else 0.6f)
        }
        Surface(Modifier.fillMaxSize().padding(if (landscape) 0.dp else 12.dp), color = if (landscape) Color.Black else MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(if (landscape) 4.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (landscape) 2.dp else 8.dp)) {
                if (!landscape) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("🎥 ${video.title}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = AppLanguage.text("Close", "Tutup", "关闭", "மூடு"))
                        }
                    }
                }
                // Seek bar and buttons. In portrait they sit under the video; in full screen they
                // float over the bottom of the video and only show after a tap.
                val controls: @Composable (Modifier) -> Unit = { rowModifier ->
                    val total = durationMs.coerceAtLeast(1)
                    Row(rowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val controlColor = if (landscape) Color.White else MaterialTheme.colorScheme.onSurface
                        TextButton(onClick = { togglePlay() }) {
                            Text(if (isPlaying) "⏸" else "▶", color = controlColor, style = MaterialTheme.typography.titleLarge)
                        }
                        Text(clock(dragMs?.toInt() ?: positionMs), color = controlColor, style = MaterialTheme.typography.labelMedium)
                        // Drag back to anything already watched, but not past the furthest point watched.
                        Slider(
                            value = (dragMs ?: positionMs.toFloat()).coerceIn(0f, total.toFloat()),
                            onValueChange = { wanted ->
                                val limit = maxOf(furthestMs, positionMs).coerceAtMost(total).toFloat()
                                if (wanted > limit + 1000) skipWarning = true
                                dragMs = wanted.coerceAtMost(limit)
                            },
                            onValueChangeFinished = {
                                dragMs?.let { target -> player?.seekTo(target.toInt()); positionMs = target.toInt() }
                                dragMs = null
                            },
                            valueRange = 0f..total.toFloat(),
                            modifier = Modifier.weight(1f)
                        )
                        Text(clock(durationMs), color = controlColor, style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { setFullScreen(!landscape) }) {
                            Text(if (landscape) AppLanguage.text("Exit", "Keluar", "退出全屏", "வெளியேறு") else "⛶", color = controlColor)
                        }
                        if (landscape && translatedLanguage && (narration != null || ttsReady)) {
                            TextButton(onClick = { translatedAudio = !translatedAudio }) {
                                Text(
                                    if (translatedAudio) AppLanguage.text("🔊 Translated", "🔊 Terjemahan", "🔊 译配", "🔊 மொழிபெயர்ப்பு")
                                    else AppLanguage.text("🔊 Original", "🔊 Asal", "🔊 原声", "🔊 அசல்"),
                                    color = Color.White
                                )
                            }
                        }
                        if (landscape) {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Default.Close, contentDescription = AppLanguage.text("Close", "Tutup", "关闭", "மூடு"), tint = Color.White)
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
                        VideoView(ctx).also { view ->
                            player = view
                            view.setVideoURI(Uri.parse("android.resource://${ctx.packageName}/${video.localRawResId}"))
                            view.setOnPreparedListener {
                                videoAudio = it
                                it.isLooping = false
                                if (translatedAudio && narration != null) it.setVolume(0f, 0f)
                                durationMs = view.duration
                                if (positionMs > 0) {
                                    if (android.os.Build.VERSION.SDK_INT >= 26) it.seekTo(positionMs.toLong(), android.media.MediaPlayer.SEEK_CLOSEST)
                                    else view.seekTo(positionMs)
                                }
                                // Play on first open; after turning the phone or coming back to the app,
                                // keep it paused if it was paused.
                                if (!userPaused) view.start()
                                readyView = view
                            }
                            view.setOnCompletionListener {
                                coverage.sample(view.duration, true)
                                save()
                                if (coverage.complete(view.duration)) {
                                    if (!awarded) { awarded = true; completed() }
                                    status = AppLanguage.text("Completed — collect your coins after closing the video.", "Selesai — kutip syiling selepas menutup video.", "已完成，请关闭视频领取金币。", "முடிந்தது — காணொளியை மூடிய பின் நாணயங்களைப் பெறுங்கள்.")
                                } else {
                                    status = AppLanguage.text("Please watch the skipped parts to unlock coins.", "Sila tonton bahagian yang dilangkau untuk membuka syiling.", "请观看跳过的部分以解锁金币。", "நாணயங்களைப் பெற தவறவிட்ட பகுதிகளைப் பார்க்கவும்.")
                                }
                            }
                            view.setOnErrorListener { _, _, _ ->
                                status = AppLanguage.text("This video could not be played. Please reopen it.", "Video ini tidak dapat dimainkan. Sila buka semula.", "无法播放此视频，请重新打开。", "காணொளியை இயக்க முடியவில்லை. மீண்டும் திறக்கவும்.")
                                true
                            }
                        }
                    })
                    // Double-tap pauses or plays. In full screen a single tap shows or hides the controls.
                    Box(Modifier.fillMaxSize().pointerInput(landscape) {
                        detectTapGestures(
                            onTap = { if (landscape) controlsVisible = !controlsVisible },
                            onDoubleTap = { togglePlay(); if (landscape) controlsVisible = true }
                        )
                    })
                    if (landscape && statusVisible && status.isNotEmpty()) {
                        Text(status, color = Color.White, modifier = Modifier.align(Alignment.TopCenter).background(Color.Black.copy(alpha = 0.6f)).padding(6.dp))
                    }
                    // Skip warning: a small red pop-up on the video for 2 seconds, in both portrait and full screen.
                    androidx.compose.animation.AnimatedVisibility(
                        visible = skipWarning,
                        enter = androidx.compose.animation.fadeIn(),
                        exit = androidx.compose.animation.fadeOut(),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = if (landscape && statusVisible && status.isNotEmpty()) 40.dp else 10.dp)
                    ) {
                        Text(
                            skipMessage,
                            color = Color(0xFFFF4D4D),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.75f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    if (landscape) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = controlsVisible,
                            enter = androidx.compose.animation.fadeIn(),
                            exit = androidx.compose.animation.fadeOut(),
                            modifier = Modifier.align(Alignment.BottomCenter)
                        ) {
                            controls(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 8.dp))
                        }
                    }
                }
                if (landscape) {
                    // Full screen captions sit in their own strip under the video, so they never cover it.
                    Text(
                        caption.ifBlank { " " },
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        style = captionStyle(caption),
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 24.dp)
                    )
                } else {
                    controls(Modifier.fillMaxWidth())
                }
                if (!landscape && translatedLanguage && (narration != null || ttsReady)) {
                    TextButton(onClick = { translatedAudio = !translatedAudio }) {
                        Text(
                            if (translatedAudio) AppLanguage.text("🔊 Translated audio • Switch to original", "🔊 Audio terjemahan • Tukar kepada asal", "🔊 译配音频 · 切换原声", "🔊 ஒலி: மொழிபெயர்ப்பு • அசலுக்கு மாற்றவும்")
                            else AppLanguage.text("🔊 Original audio • Switch to translation", "🔊 Audio asal • Tukar kepada terjemahan", "🔊 原声音频 · 切换译配", "🔊 ஒலி: அசல் • மொழிபெயர்ப்புக்கு மாற்றவும்"),
                            color = if (landscape) Color.White else Color.Unspecified
                        )
                    }
                }
                if (!landscape) {
                    // Fixed heights so the video and seek bar do not jump as captions change.
                    if (shownCaptions.second.isNotEmpty()) {
                        Text(
                            caption.ifBlank { " " },
                            style = captionStyle(caption),
                            maxLines = 7,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().height(150.dp)
                        )
                        Text(
                            AppLanguage.text("Captions", "Sari kata", "字幕", "வசன வரிகள்") + ": " +
                                when (shownCaptions.first) { "ms" -> "Bahasa Melayu"; "zh" -> "中文"; "ta" -> "தமிழ்"; else -> "English" },
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    }
}
