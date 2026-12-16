package com.vitalink.app.reminders

import android.content.Context
import com.google.gson.JsonObject
import com.vitalink.app.data.model.PatientNotification
import com.vitalink.app.navigation.Route
import com.vitalink.app.util.MalaysiaDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * Keeps the bell the same on every phone: reminders shown here are saved to
 * Supabase (patient_notifications), and the bell is rebuilt from that table,
 * including which items were read or cleared on another phone.
 */
object NotificationCloudSync {
    /** Daily reminders the server creates by itself; the app sends its own step reminder. */
    private val SERVER_DUPLICATE_TYPES = setOf("low_steps")
    private const val CLOCK_TOLERANCE_SECONDS = 300L
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Sync in the background, for example right after a tap in the bell. */
    fun requestSync(context: Context) {
        val app = context.applicationContext
        scope.launch { runCatching { sync(app) } }
    }

    /**
     * Uploads what this phone has, then downloads the patient's notifications
     * and rebuilds the bell. Returns the server rows, or null if offline.
     */
    suspend fun sync(context: Context): List<PatientNotification>? = lock.withLock {
        val auth = ReminderApiClient.open(context) ?: return@withLock null
        val owner = auth.patientId
        if (owner != NotificationHistoryStore.owner(context)) return@withLock null
        val api = auth.api

        if (NotificationHistoryStore.clearRequested(context, owner)) {
            val now = Instant.now().toString()
            val cleared = runCatching {
                api.markPatientNotifications(
                    mapOf("patient_id" to "eq.$owner", "cleared_at" to "is.null"),
                    mapOf("cleared_at" to now, "read_at" to now)
                ).isSuccessful
            }.getOrDefault(false)
            if (cleared) NotificationHistoryStore.clearSent(context, owner)
        }

        val pending = NotificationHistoryStore.pending(context)
        val uploaded = mutableSetOf<String>()
        // A reminder deleted before it was uploaded is saved already deleted, so
        // another phone that shows the same reminder does not bring it back.
        val newRows = pending.filter { !it.synced }
        if (newRows.isNotEmpty()) {
            val ok = runCatching {
                api.saveAppNotifications(newRows.map { row(owner, it) }).isSuccessful
            }.getOrDefault(false)
            if (ok) uploaded += newRows.map { it.key }
        }
        val readSent = mutableSetOf<String>()
        pending.filter { it.readPending && (it.synced || it.key in uploaded) }.forEach { item ->
            val ok = runCatching {
                api.markPatientNotifications(
                    mapOf("dedupe_key" to "eq.${encode(item.key)}", "read_at" to "is.null"),
                    mapOf("read_at" to Instant.now().toString())
                ).isSuccessful
            }.getOrDefault(false)
            if (ok) readSent += item.key
        }
        val deleteSent = mutableSetOf<String>()
        pending.filter { it.deletePending && (it.synced || it.key in uploaded) }.forEach { item ->
            val now = Instant.now().toString()
            val ok = runCatching {
                api.markPatientNotifications(
                    mapOf("dedupe_key" to "eq.${encode(item.key)}"),
                    mapOf("cleared_at" to now, "read_at" to now)
                ).isSuccessful
            }.getOrDefault(false)
            if (ok) deleteSent += item.key
        }
        NotificationHistoryStore.markSynced(context, owner, uploaded, readSent, deleteSent)

        val response = runCatching { api.getPatientNotifications("eq.$owner") }.getOrNull()
        if (response == null || !response.isSuccessful) return@withLock null
        val rows = response.body().orEmpty()
        // Rows are only replaced once any clear from this phone has reached the server.
        if (!NotificationHistoryStore.clearRequested(context, owner)) {
            NotificationHistoryStore.mergeServer(
                context, owner,
                rows.filter { it.cleared_at == null && it.notification_type !in SERVER_DUPLICATE_TYPES && isDue(it) }
                    .map { toItem(owner, it) }
            )
        }
        rows
    }

    /** When the server meant the message to appear. */
    fun originalTime(row: PatientNotification): Instant? =
        (MalaysiaDateTime.parseTimestamp(row.scheduled_for)
            ?: MalaysiaDateTime.parseTimestamp(row.sent_at)
            ?: MalaysiaDateTime.parseTimestamp(row.created_at))
            ?.atZone(MalaysiaDateTime.zoneId)?.toInstant()

    fun isDue(row: PatientNotification): Boolean {
        val scheduled = originalTime(row) ?: return true
        return !scheduled.isAfter(Instant.now().plusSeconds(CLOCK_TOLERANCE_SECONDS))
    }

    /** Reminders made by the app (on this or another phone), not by the care team. */
    fun isAppReminder(row: PatientNotification): Boolean =
        row.notification_type.orEmpty().startsWith("app_")

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")

    private fun row(owner: String, item: NotificationHistoryItem): Map<String, Any?> {
        val at = runCatching { Instant.parse(item.timestamp) }.getOrDefault(Instant.now())
        return mapOf(
            "patient_id" to owner,
            "notification_type" to item.type,
            "dedupe_key" to item.key,
            "title" to item.title.en.take(120),
            "message" to item.message.en.take(500),
            "notification_date" to at.atZone(MalaysiaDateTime.zoneId).toLocalDate().toString(),
            "scheduled_for" to at.toString(),
            "read_at" to if (item.read || item.deletePending) Instant.now().toString() else null,
            "cleared_at" to if (item.deletePending) Instant.now().toString() else null,
            "metadata" to mapOf(
                "source" to "app",
                "route" to item.route,
                "title_i18n" to texts(item.title),
                "message_i18n" to texts(item.message)
            )
        )
    }

    private fun texts(text: LocalizedNotificationText) =
        mapOf("en" to text.en, "ms" to text.ms, "zh" to text.zh, "ta" to text.ta)

    private fun toItem(owner: String, row: PatientNotification): NotificationHistoryItem {
        val meta = row.metadata
        val title = localized(meta, "title_i18n", row.title?.trim().takeUnless { it.isNullOrBlank() } ?: "Message from your care team")
        val message = localized(meta, "message_i18n", row.message?.trim().orEmpty())
        return NotificationHistoryItem(
            id = row.id,
            title = title,
            message = message,
            timestamp = (originalTime(row) ?: Instant.now()).toString(),
            route = meta?.string("route") ?: Route.Dashboard.path,
            read = row.read_at != null,
            owner = owner,
            key = row.dedupe_key?.takeIf { it.isNotBlank() } ?: row.id,
            type = row.notification_type ?: APP_REMINDER_TYPE,
            synced = true,
            readPending = false
        )
    }

    private fun localized(meta: JsonObject?, field: String, fallback: String): LocalizedNotificationText {
        val texts = runCatching { meta?.getAsJsonObject(field) }.getOrNull()
        fun pick(lang: String) = texts?.string(lang)?.takeIf { it.isNotBlank() } ?: fallback
        return LocalizedNotificationText(pick("en"), pick("ms"), pick("zh"), pick("ta"))
    }

    private fun JsonObject.string(name: String): String? =
        runCatching { get(name)?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull()
}
