package com.vitalink.app.reminders

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

object PushRegistration {
    private const val PREFS = "push_registration"
    private const val KEY_OWNER = "owner"
    private const val KEY_SAVED_AT = "saved_at"
    private val RENEW_AFTER_MS = TimeUnit.DAYS.toMillis(7)
    private val RETRY_AFTER_MS = TimeUnit.MINUTES.toMillis(10)

    @Volatile
    private var lastFailureAt = 0L

    @Volatile
    var isRegistered = false
        private set

    suspend fun register(context: Context, newToken: String? = null) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        val now = System.currentTimeMillis()
        if (newToken == null && now - lastFailureAt < RETRY_AFTER_MS) return

        try {
            val auth = ReminderApiClient.open(context) ?: return
            val token = newToken ?: FirebaseMessaging.getInstance().token.await()
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val owner = "${auth.patientId}|${token.hashCode()}"
            val savedAt = prefs.getLong(KEY_SAVED_AT, 0L)
            if (prefs.getString(KEY_OWNER, null) == owner && now - savedAt in 0 until RENEW_AFTER_MS) {
                isRegistered = true
                return
            }

            if (auth.api.registerPushToken(mapOf("p_token" to token)).isSuccessful) {
                prefs.edit().putString(KEY_OWNER, owner).putLong(KEY_SAVED_AT, now).apply()
                lastFailureAt = 0L
                isRegistered = true
            } else {
                isRegistered = false
                lastFailureAt = now
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            lastFailureAt = now
        }
    }
}
