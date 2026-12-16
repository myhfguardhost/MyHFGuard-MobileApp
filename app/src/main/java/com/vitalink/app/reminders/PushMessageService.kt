package com.vitalink.app.reminders

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class PushMessageService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val shown = runBlocking {
            withTimeoutOrNull(CHECK_TIMEOUT_MS) { AdminNotificationWorker.runCheck(applicationContext) }
        }
        if (shown != true) AdminNotificationWorker.checkNow(applicationContext)
    }

    override fun onNewToken(token: String) {
        runBlocking {
            withTimeoutOrNull(CHECK_TIMEOUT_MS) { PushRegistration.register(applicationContext, token) }
        }
    }

    private companion object {
        const val CHECK_TIMEOUT_MS = 9_000L
    }
}
