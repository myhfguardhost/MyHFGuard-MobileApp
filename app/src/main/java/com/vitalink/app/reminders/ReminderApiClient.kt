package com.vitalink.app.reminders

import com.vitalink.app.data.api.SignInRefresher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import com.vitalink.app.BuildConfig
import com.vitalink.app.data.api.ApiService
import com.vitalink.app.data.api.SessionManager
import com.vitalink.app.data.api.dataStore
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** Keeps reminder workers authenticated even when the app has been closed for several hours. */
object ReminderApiClient {
    data class AuthenticatedApi(val patientId: String, val api: ApiService)

    private val httpClient = OkHttpClient()

    suspend fun open(context: Context): AuthenticatedApi? {
        val preferences = context.dataStore.data.first()
        val patientId = preferences[SessionManager.KEY_PATIENT].orEmpty()
        var accessToken = preferences[SessionManager.KEY_TOKEN].orEmpty()
        if (patientId.isBlank() || accessToken.isBlank()) return null

        if (tokenNeedsRefresh(accessToken)) {
            accessToken = withContext(Dispatchers.IO) { renewToken(context, patientId) } ?: return null
        }

        return AuthenticatedApi(patientId, createApi(accessToken))
    }

    /** Waits for a renewal by the app itself, then uses that token instead of renewing again. */
    private fun renewToken(context: Context, patientId: String): String? = synchronized(SignInRefresher.RENEWAL_LOCK) {
        val now = runBlocking { context.dataStore.data.first() }
        if (now[SessionManager.KEY_PATIENT] != patientId) return null
        val accessToken = now[SessionManager.KEY_TOKEN].orEmpty()
        if (accessToken.isBlank()) return null
        if (!tokenNeedsRefresh(accessToken)) return accessToken

        val refreshToken = now[SessionManager.KEY_REFRESH].orEmpty()
        if (refreshToken.isBlank()) return null
        val refreshed = refreshAccessToken(refreshToken) ?: return null
        var saved = false
        runBlocking {
            context.dataStore.edit { store ->
                // Do not bring a sign-in back when the patient signed out meanwhile.
                saved = store[SessionManager.KEY_TOKEN] == accessToken
                if (saved) {
                    store[SessionManager.KEY_TOKEN] = refreshed.first
                    store[SessionManager.KEY_REFRESH] = refreshed.second ?: refreshToken
                }
            }
        }
        if (saved) refreshed.first else null
    }

    private fun tokenNeedsRefresh(token: String): Boolean {
        val payload = token.split('.').getOrNull(1) ?: return true
        return runCatching {
            val decoded = String(
                Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            )
            val expirySeconds = JSONObject(decoded).optLong("exp", 0L)
            expirySeconds == 0L || expirySeconds <= (System.currentTimeMillis() / 1000L) + 300L
        }.getOrDefault(true)
    }

    private fun refreshAccessToken(refreshToken: String): Pair<String, String?>? {
        return try {
            val body = JSONObject()
                .put("refresh_token", refreshToken)
                .toString()
                .toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(BuildConfig.SUPABASE_URL.trimEnd('/') + "/auth/v1/token?grant_type=refresh_token")
                .post(body)
                .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
                .header("Content-Type", "application/json")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val json = JSONObject(response.body?.string().orEmpty())
                val access = json.optString("access_token").takeIf { it.isNotBlank() } ?: return null
                access to json.optString("refresh_token").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun createApi(accessToken: String): ApiService {
        val client = httpClient.newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
                        .header("Authorization", "Bearer $accessToken")
                        .header("Content-Type", "application/json")
                        .build()
                )
            }
            .build()

        return Retrofit.Builder()
            .baseUrl(BuildConfig.SUPABASE_URL.trimEnd('/') + "/rest/v1/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
}
