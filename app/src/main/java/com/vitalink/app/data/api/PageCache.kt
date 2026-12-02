package com.vitalink.app.data.api

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import androidx.lifecycle.viewModelScope
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Makes pages open instantly. Every Supabase record list a page reads is kept
 * on the phone. The next time the page asks for it, the saved copy is returned
 * at once and a fresh copy is downloaded in the background; if anything
 * changed, [updates] tells the open page to read again (it then gets the new
 * copy). Saving, editing or deleting a record drops the saved copies of that
 * table, so the page reloads it from Supabase. Logging out deletes everything.
 */
object PageCache {
    private const val BYPASS = "X-MyHFGuard-Refresh"
    // Skip a second background download of the same list within this time.
    private const val REFRESH_GAP_MS = 5_000L

    private lateinit var dir: File
    private var client: OkHttpClient? = null
    private val lastRefresh = ConcurrentHashMap<String, Long>()
    // Goes up on logout, so a download that started before it is thrown away.
    @Volatile private var generation = 0
    private val background = Executors.newFixedThreadPool(3)
    private val _updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when fresh records replaced what a page is showing. */
    val updates: SharedFlow<Unit> = _updates.asSharedFlow()

    fun init(context: Context) {
        dir = File(context.filesDir, "page_cache").apply { mkdirs() }
    }

    /** Called once the client is built, for the background downloads. */
    fun attach(okHttpClient: OkHttpClient) {
        client = okHttpClient
    }

    /** Removes every saved record, so the next account starts clean. */
    fun clear() {
        generation++
        if (::dir.isInitialized) dir.listFiles()?.forEach { it.deleteRecursively() }
        lastRefresh.clear()
    }

    val interceptor = Interceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val table = path.substringAfter("/rest/v1/", "").substringBefore('/')
        if (table.isBlank() || !::dir.isInitialized) return@Interceptor chain.proceed(request)

        if (request.method != "GET") {
            // The table changed: its saved lists are out of date.
            val response = chain.proceed(request)
            File(dir, table).deleteRecursively()
            return@Interceptor response
        }

        val file = File(File(dir, table), hash(request.url.toString()))
        if (request.header(BYPASS) != null) {
            return@Interceptor chain.proceed(request.newBuilder().removeHeader(BYPASS).build())
        }

        val saved = file.takeIf { it.exists() }?.let { runCatching { it.readBytes() }.getOrNull() }
        if (saved == null) {
            val response = chain.proceed(request)
            if (!response.isSuccessful) return@Interceptor response
            val bytes = response.body?.bytes() ?: return@Interceptor response
            write(file, bytes)
            lastRefresh[file.path] = System.currentTimeMillis()
            return@Interceptor response.newBuilder()
                .body(bytes.toResponseBody(response.body?.contentType()))
                .build()
        }

        refreshLater(request, file, saved)
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK (saved on phone)")
            .body(saved.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun refreshLater(request: okhttp3.Request, file: File, saved: ByteArray) {
        val http = client ?: return
        val now = System.currentTimeMillis()
        if (now - (lastRefresh[file.path] ?: 0L) < REFRESH_GAP_MS) return
        lastRefresh[file.path] = now
        val startedIn = generation
        background.execute {
            runCatching {
                http.newCall(request.newBuilder().header(BYPASS, "1").build()).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val fresh = response.body?.bytes() ?: return@use
                    // Logged out meanwhile: do not bring the old records back.
                    if (startedIn != generation) return@use
                    if (!fresh.contentEquals(saved)) {
                        write(file, fresh)
                        lastRefresh[file.path] = System.currentTimeMillis()
                        _updates.tryEmit(Unit)
                    }
                }
            }
        }
    }

    private fun write(file: File, bytes: ByteArray) {
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeBytes(bytes)
            temp.renameTo(file)
        }
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

/** Reloads a page when newer records arrived in the background. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
fun androidx.lifecycle.ViewModel.reloadOnFreshData(reload: () -> Unit) {
    viewModelScope.launch {
        PageCache.updates.debounce(400).collect { reload() }
    }
}
