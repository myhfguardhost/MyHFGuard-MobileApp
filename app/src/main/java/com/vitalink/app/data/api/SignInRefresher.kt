package com.vitalink.app.data.api

import okhttp3.Response
import java.io.IOException

/** What Supabase answered when the app asked for a new access token. */
sealed class RefreshResult {
    data class Renewed(val accessToken: String, val refreshToken: String?) : RefreshResult()

    /** Supabase no longer accepts this sign-in, so the patient must sign in again. */
    object Rejected : RefreshResult()

    /** No internet or a busy server. The sign-in may still be good. */
    object Unavailable : RefreshResult()
}

/**
 * Sends a request with the patient's access token. When the token has expired it
 * is renewed and the request is sent once more. Requests that expire together
 * share one renewal, and a bad connection never signs the patient out.
 */
class SignInRefresher(
    private val stored: () -> StoredSession,
    private val save: (access: String, refresh: String) -> Unit,
    private val signOut: () -> Unit,
    private val requestNewToken: (refreshToken: String) -> RefreshResult
) {
    fun send(request: (accessToken: String?) -> Response): Response {
        val used = stored().accessToken?.takeIf { it.isNotBlank() }
        val first = request(used)
        if (first.code != 401 || used == null) return first

        val renewed = try {
            synchronized(RENEWAL_LOCK) { renew(used) }
        } catch (error: IOException) {
            first.close()
            throw error
        } ?: return first

        first.close()
        val retry = request(renewed)
        // A new token should always be accepted. If not, the saved sign-in is no longer valid.
        if (retry.code == 401 && stored().accessToken == renewed) signOut()
        return retry
    }

    /** The token to use now, or null when the patient is signed out. */
    private fun renew(used: String): String? {
        val now = stored()
        if (!now.hasAccessToken) return null
        // Another request already renewed it while this one was waiting.
        if (now.accessToken != used) return now.accessToken

        val refreshToken = now.refreshToken?.takeIf { it.isNotBlank() }
        if (refreshToken == null) {
            signOut()
            return null
        }
        val result = requestNewToken(refreshToken)
        val latest = stored()
        // Signed out, or renewed by the background reminders, in the meantime.
        if (latest.accessToken != used) return latest.accessToken?.takeIf { it.isNotBlank() }
        return when (result) {
            is RefreshResult.Renewed -> {
                save(result.accessToken, result.refreshToken ?: refreshToken)
                result.accessToken
            }
            RefreshResult.Rejected -> {
                signOut()
                null
            }
            RefreshResult.Unavailable -> throw IOException("The sign-in could not be renewed now")
        }
    }

    companion object {
        /**
         * Held while a sign-in is renewed, also by the background reminders. Supabase accepts
         * each refresh token once, so two renewals at the same time could end the sign-in.
         */
        val RENEWAL_LOCK = Any()
    }
}
