package com.vitalink.app.reminders

import android.content.Context
import com.vitalink.app.util.AppLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object LanguageSync {
    private const val PREFS = "language_sync"
    private const val KEY_SAVED = "saved"
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun requestSave(context: Context) {
        val app = context.applicationContext
        scope.launch { save(app) }
    }

    suspend fun save(context: Context) = lock.withLock {
        try {
            val auth = ReminderApiClient.open(context) ?: return@withLock
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val language = AppLanguage.current.storageValue
            val choice = "${auth.patientId}|$language"
            if (prefs.getString(KEY_SAVED, null) == choice) return@withLock
            val response = auth.api.updateProfile("eq.${auth.patientId}", mapOf("language" to language))
            if (response.isSuccessful) prefs.edit().putString(KEY_SAVED, choice).apply()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }
}
