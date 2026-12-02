package com.vitalink.app.reminders

import android.content.Context
import androidx.datastore.preferences.core.stringPreferencesKey
import com.vitalink.app.data.api.dataStore
import com.vitalink.app.util.AppLanguage
import com.vitalink.app.util.AppLanguageCode
import com.vitalink.app.util.MalaysiaDateTime
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

data class LocalizedNotificationText(
    val en: String,
    val ms: String,
    val zh: String,
    val ta: String
) {
    fun resolve(language: AppLanguageCode = AppLanguage.current): String = when (language) {
        AppLanguageCode.ENGLISH -> en
        AppLanguageCode.MALAY -> ms
        AppLanguageCode.MANDARIN -> zh
        AppLanguageCode.TAMIL -> ta
    }
}

data class NotificationHistoryItem(
    val id: String,
    val title: LocalizedNotificationText,
    val message: LocalizedNotificationText,
    val timestamp: String,
    val route: String,
    val read: Boolean,
    /** Patient the notification belongs to; the bell only shows the signed-in patient's. */
    val owner: String = "",
    /** Same on every phone (the server's dedupe_key), so one reminder is one bell item. */
    val key: String = "",
    /** Kind saved on the server, for example app_reminder. */
    val type: String = APP_REMINDER_TYPE,
    /** True once the item is saved in Supabase. */
    val synced: Boolean = false,
    /** Read on this phone but not yet sent to Supabase. */
    val readPending: Boolean = false,
    /** Deleted on this phone and not yet sent to Supabase; hidden from the bell. */
    val deletePending: Boolean = false
)

const val APP_REMINDER_TYPE = "app_reminder"

object NotificationHistoryStore {
    private const val PREFS = "myhfguard_notification_history"
    private const val KEY_ITEMS = "items"
    private const val KEY_ACTIVE_PATIENT = "active_patient"
    private const val KEY_CLEAR_PENDING = "clear_pending"
    private const val LEGACY_PREFIX = "local:"
    // Kept per patient, so several accounts on one phone each keep their own.
    private const val MAX_ITEMS = 300
    private const val MAX_ITEMS_PER_PATIENT = 100

    /**
     * Called on login and logout. Each account on the phone sees only its own
     * history; switching back to an account shows its history again.
     */
    @Synchronized
    fun setActivePatient(context: Context, patientId: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ACTIVE_PATIENT, patientId.orEmpty())
            .apply()
    }

    /** The signed-in patient. Falls back to the saved session for users signed in before this update. */
    private fun activePatient(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_ACTIVE_PATIENT)) return prefs.getString(KEY_ACTIVE_PATIENT, "").orEmpty()
        val fromSession = runCatching {
            runBlocking { context.dataStore.data.first()[stringPreferencesKey("patient_id")] }
        }.getOrNull().orEmpty()
        prefs.edit().putString(KEY_ACTIVE_PATIENT, fromSession).apply()
        return fromSession
    }

    /**
     * Backward-compatible method for older callers. The same text is stored for
     * all languages, while new notification producers should use the localized overload.
     */
    @Synchronized
    fun record(context: Context, title: String, message: String, route: String, at: Instant = Instant.now(), key: String? = null, type: String = APP_REMINDER_TYPE) {
        record(
            context = context,
            title = LocalizedNotificationText(title, title, title, title),
            message = LocalizedNotificationText(message, message, message, message),
            route = route,
            at = at,
            key = key,
            type = type
        )
    }

    @Synchronized
    fun record(
        context: Context,
        title: LocalizedNotificationText,
        message: LocalizedNotificationText,
        route: String,
        at: Instant = Instant.now(),
        key: String? = null,
        type: String = APP_REMINDER_TYPE
    ) {
        val owner = activePatient(context)
        // Nobody is signed in: do not create a history item that no account owns.
        if (owner.isBlank()) return
        // Without a key, the same text on the same day is one item on every phone.
        val itemKey = key?.let { "app:$owner:$it" } ?: defaultKey(owner, title, message, route, at)
        val items = readAll(context).toMutableList()
        if (items.any { it.owner == owner && it.key == itemKey }) return
        val duplicate = items.firstOrNull {
            it.owner == owner && it.title.en == title.en && it.message.en == message.en && it.route == route &&
                runCatching {
                    Instant.parse(it.timestamp).isAfter(at.minusSeconds(120))
                }.getOrDefault(false)
        }
        if (duplicate != null) return

        items.add(
            0,
            NotificationHistoryItem(
                id = UUID.randomUUID().toString(),
                title = title,
                message = message,
                // The time it was meant for, so a late delivery keeps its real time.
                timestamp = at.toString(),
                route = route,
                read = false,
                owner = owner,
                key = itemKey,
                type = type
            )
        )
        // Newest first, even when an older message arrives late.
        write(context, trim(items))
        NotificationCloudSync.requestSync(context)
    }

    private fun defaultKey(owner: String, title: LocalizedNotificationText, message: LocalizedNotificationText, route: String, at: Instant): String {
        val day = at.atZone(MalaysiaDateTime.zoneId).toLocalDate()
        val hash = Integer.toHexString("${title.en}|${message.en}|$route".hashCode())
        return "app:$owner:$day:$hash"
    }

    private fun trim(items: List<NotificationHistoryItem>): List<NotificationHistoryItem> {
        val sorted = items.sortedByDescending {
            runCatching { Instant.parse(it.timestamp) }.getOrDefault(Instant.EPOCH)
        }
        val perPatient = mutableMapOf<String, Int>()
        return sorted.filter { item ->
            val count = (perPatient[item.owner] ?: 0) + 1
            perPatient[item.owner] = count
            count <= MAX_ITEMS_PER_PATIENT
        }.take(MAX_ITEMS)
    }

    /** Signed-in patient's items not yet saved in Supabase, and read marks not yet sent. */
    @Synchronized
    internal fun pending(context: Context): List<NotificationHistoryItem> {
        val owner = activePatient(context)
        return readAll(context).filter { it.owner == owner && !it.key.startsWith(LEGACY_PREFIX) && (!it.synced || it.readPending || it.deletePending) }
    }

    @Synchronized
    internal fun markSynced(context: Context, owner: String, keys: Set<String>, readSent: Set<String>, deleteSent: Set<String> = emptySet()) {
        write(context, readAll(context).filterNot { it.owner == owner && it.key in deleteSent }.map {
            if (it.owner != owner) it
            else it.copy(
                synced = it.synced || it.key in keys,
                readPending = it.readPending && it.key !in readSent
            )
        })
    }

    /**
     * Deletes the chosen items from the bell on every phone. They are hidden at
     * once here and removed in Supabase on the next sync.
     */
    @Synchronized
    fun delete(context: Context, ids: Set<String>) {
        val owner = activePatient(context)
        if (owner.isBlank() || ids.isEmpty()) return
        write(context, readAll(context).mapNotNull {
            when {
                it.owner != owner || it.id !in ids -> it
                // Saved before the shared bell: only on this phone, so just remove it.
                it.key.startsWith(LEGACY_PREFIX) -> null
                else -> it.copy(deletePending = true)
            }
        })
        NotificationCloudSync.requestSync(context)
    }

    @Synchronized
    internal fun clearRequested(context: Context, owner: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("$KEY_CLEAR_PENDING|$owner", false)

    @Synchronized
    internal fun clearSent(context: Context, owner: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("$KEY_CLEAR_PENDING|$owner").apply()
    }

    /**
     * Replaces this patient's bell with what Supabase holds, so every phone shows
     * the same items and read state. Items this phone has not uploaded yet stay.
     */
    @Synchronized
    internal fun mergeServer(context: Context, owner: String, server: List<NotificationHistoryItem>) {
        if (owner.isBlank() || owner != activePatient(context)) return
        val all = readAll(context)
        val local = all.filter { it.owner == owner }.associateBy { it.key }
        val serverKeys = server.map { it.key }.toSet()
        val deleting = all.filter { it.owner == owner && it.deletePending }
        val deletingKeys = deleting.map { it.key }.toSet()
        val merged = server.filter { it.key !in deletingKeys }.map { remote ->
            val mine = local[remote.key]
            // A read mark made here and not yet sent keeps the item read.
            remote.copy(
                read = remote.read || mine?.read == true,
                readPending = !remote.read && mine?.readPending == true
            )
        // Items saved before the shared bell are replaced by what Supabase holds.
        } + all.filter { it.owner == owner && !it.synced && !it.deletePending && it.key !in serverKeys && !it.key.startsWith(LEGACY_PREFIX) } + deleting
        write(context, trim(all.filter { it.owner != owner } + merged))
    }

    /** The signed-in patient's history only. */
    @Synchronized
    fun read(context: Context): List<NotificationHistoryItem> {
        val owner = activePatient(context)
        if (owner.isBlank()) return emptyList()
        return readAll(context).filter { it.owner == owner && !it.deletePending }
    }

    @Synchronized
    private fun readAll(context: Context): List<NotificationHistoryItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, null) ?: return emptyList()

        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    // Older builds stored only the language active when the notification
                    // was created. Hide those legacy rows so every visible history item
                    // can switch immediately with the app language.
                    if (!item.has("title_en") || !item.has("message_en")) continue
                    // Items saved before histories were split per account cannot be
                    // matched to a patient, so they are hidden rather than shown to everyone.
                    val owner = item.optString("owner")
                    if (owner.isBlank()) continue
                    val legacyTitle = item.optString("title")
                    val legacyMessage = item.optString("message")
                    add(
                        NotificationHistoryItem(
                            id = item.optString("id"),
                            title = LocalizedNotificationText(
                                en = item.optString("title_en", legacyTitle),
                                ms = item.optString("title_ms", legacyTitle),
                                zh = item.optString("title_zh", legacyTitle),
                                ta = item.optString("title_ta", legacyTitle)
                            ),
                            message = LocalizedNotificationText(
                                en = item.optString("message_en", legacyMessage),
                                ms = item.optString("message_ms", legacyMessage),
                                zh = item.optString("message_zh", legacyMessage),
                                ta = item.optString("message_ta", legacyMessage)
                            ),
                            timestamp = item.optString("timestamp"),
                            route = item.optString("route"),
                            read = item.optBoolean("read", false),
                            owner = owner,
                            // Items from before the shared bell get a key of their own.
                            key = item.optString("key").ifBlank { LEGACY_PREFIX + item.optString("id") },
                            type = item.optString("type").ifBlank { APP_REMINDER_TYPE },
                            synced = item.optBoolean("synced", false),
                            readPending = item.optBoolean("read_pending", false),
                            deletePending = item.optBoolean("delete_pending", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun markRead(context: Context, id: String) {
        val owner = activePatient(context)
        write(context, readAll(context).map {
            if (it.id == id && it.owner == owner && !it.read) it.copy(read = true, readPending = true) else it
        })
        NotificationCloudSync.requestSync(context)
    }

    @Synchronized
    fun markAllRead(context: Context) {
        val owner = activePatient(context)
        write(context, readAll(context).map {
            if (it.owner == owner && !it.read) it.copy(read = true, readPending = true) else it
        })
        NotificationCloudSync.requestSync(context)
    }

    /**
     * Clears the signed-in patient's history on every phone; other accounts on
     * this phone keep theirs.
     */
    @Synchronized
    fun clear(context: Context) {
        val owner = activePatient(context)
        if (owner.isBlank()) return
        write(context, readAll(context).filterNot { it.owner == owner })
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("$KEY_CLEAR_PENDING|$owner", true).apply()
        NotificationCloudSync.requestSync(context)
    }

    /** The patient whose bell is shown, for the cloud sync. */
    @Synchronized
    internal fun owner(context: Context): String = activePatient(context)

    private fun write(context: Context, items: List<NotificationHistoryItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("title_en", item.title.en)
                    .put("title_ms", item.title.ms)
                    .put("title_zh", item.title.zh)
                    .put("title_ta", item.title.ta)
                    .put("message_en", item.message.en)
                    .put("message_ms", item.message.ms)
                    .put("message_zh", item.message.zh)
                    .put("message_ta", item.message.ta)
                    .put("timestamp", item.timestamp)
                    .put("route", item.route)
                    .put("read", item.read)
                    .put("owner", item.owner)
                    .put("key", item.key)
                    .put("type", item.type)
                    .put("synced", item.synced)
                    .put("read_pending", item.readPending)
                    .put("delete_pending", item.deletePending)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ITEMS, array.toString())
            .apply()
    }
}
