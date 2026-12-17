package com.vitalink.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.vitalink.app.navigation.AppNavHost
import com.vitalink.app.ui.components.InternetConnectionGuard
import com.vitalink.app.reminders.AppointmentReminderWorker
import com.vitalink.app.reminders.DailyLogReminderWorker
import com.vitalink.app.reminders.HealthDeviationWorker
import com.vitalink.app.reminders.MedicationReminderWorker
import com.vitalink.app.reminders.NotificationNavigation
import com.vitalink.app.reminders.PatientPromptWorker
import com.vitalink.app.reminders.LanguageSync
import com.vitalink.app.reminders.PushRegistration
import com.vitalink.app.reminders.AdminNotificationWorker
import com.vitalink.app.reminders.SystemReminderWorker
import com.vitalink.app.reminders.SmartBandBackgroundSyncWorker
import com.vitalink.app.ui.theme.MyHFGuardTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var notificationRoute by mutableStateOf<String?>(null)
    private var miFitnessReminderPending by mutableStateOf(true)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        notificationRoute = extractNotificationRoute(intent)
        com.vitalink.app.ui.screens.Questionnaire.applyDemoIntent(this, intent)
        miFitnessReminderPending = savedInstanceState?.getBoolean(STATE_MI_FITNESS_REMINDER, true) ?: true

        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        DailyLogReminderWorker.schedule(applicationContext)
        MedicationReminderWorker.scheduleNoonAndNight(applicationContext)
        AppointmentReminderWorker.schedule(applicationContext)
        PatientPromptWorker.schedule(applicationContext)
        HealthDeviationWorker.schedule(applicationContext)
        AdminNotificationWorker.schedule(applicationContext)
        SystemReminderWorker.schedule(applicationContext)
        SystemReminderWorker.checkNow(applicationContext)
        SmartBandBackgroundSyncWorker.syncNow(applicationContext)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    withContext(Dispatchers.IO) {
                        AdminNotificationWorker.runCheck(applicationContext)
                        PushRegistration.register(applicationContext)
                        LanguageSync.save(applicationContext)
                    }
                    delay(if (PushRegistration.isRegistered) MESSAGE_CHECK_WITH_PUSH_MS else MESSAGE_CHECK_MS)
                }
            }
        }

        setContent {
            MyHFGuardTheme {
                InternetConnectionGuard(lifecycle = lifecycle) { connectionPromptVisible ->
                    AppNavHost(
                        notificationRoute = notificationRoute,
                        onNotificationRouteHandled = { notificationRoute = null },
                        showMiFitnessReminder = miFitnessReminderPending && !connectionPromptVisible,
                        onMiFitnessReminderHandled = { miFitnessReminderPending = false }
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_MI_FITNESS_REMINDER, miFitnessReminderPending)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationRoute = extractNotificationRoute(intent)
        com.vitalink.app.ui.screens.Questionnaire.applyDemoIntent(this, intent)
    }

    private fun extractNotificationRoute(intent: Intent?): String? {
        val route = intent?.getStringExtra(NotificationNavigation.EXTRA_ROUTE)
            ?.takeIf { it.isNotBlank() }
        intent?.removeExtra(NotificationNavigation.EXTRA_ROUTE)
        return route
    }

    private companion object {
        const val MESSAGE_CHECK_MS = 20_000L
        const val MESSAGE_CHECK_WITH_PUSH_MS = 60_000L
        const val STATE_MI_FITNESS_REMINDER = "state_mi_fitness_reminder"
    }
}
