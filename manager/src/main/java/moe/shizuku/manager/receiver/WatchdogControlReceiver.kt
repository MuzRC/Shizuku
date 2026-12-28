package moe.shizuku.manager.receiver

import android.content.Context
import android.content.Intent
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.utils.ConnectionLogManager

class WatchdogControlReceiver : AuthenticatedReceiver() {

    override fun onAuthenticated(context: Context, intent: Intent) {
        val applicationId = BuildConfig.APPLICATION_ID
        val caller = intent.getStringExtra("source")?.takeIf { it.isNotBlank() } ?: "EXTERNAL_CONTROL"
        val extrasSummary = ConnectionLogManager.formatIntentExtras(intent)

        when (intent.action) {
            "${applicationId}.WATCHDOG_PAUSE" -> {
                val defaultDurationMs = 30L * 60L * 1000L
                val rawDurationMs = when {
                    intent.hasExtra("duration_ms") -> readLongExtra(intent, "duration_ms") ?: defaultDurationMs
                    intent.hasExtra("duration_sec") -> (readLongExtra(intent, "duration_sec") ?: 1800L) * 1000L
                    intent.hasExtra("duration_min") -> (readLongExtra(intent, "duration_min") ?: 30L) * 60_000L
                    else -> defaultDurationMs
                }
                val durationMs = if (rawDurationMs <= 0L) {
                    defaultDurationMs
                } else {
                    rawDurationMs.coerceIn(5_000L, 24L * 60L * 60L * 1000L)
                }
                val until = System.currentTimeMillis() + durationMs
                val reason = intent.getStringExtra("reason")?.takeIf { it.isNotBlank() }
                    ?: "paused by external intent"

                ShizukuSettings.setWatchdogPausedUntil(until, caller)
                ConnectionLogManager.logStatus(
                    "WATCHDOG_PAUSED",
                    caller,
                    "$reason (duration=${durationMs / 1000L}s) ; extras=$extrasSummary ; ${ConnectionLogManager.buildSystemSnapshot()}"
                )
                WatchdogService.onPauseStateChanged()
                WatchdogService.emitWatchdogEvent(context.applicationContext, "PAUSED", reason)
            }

            "${applicationId}.WATCHDOG_RESUME" -> {
                val autoStart = readBooleanExtra(intent, "auto_start", false)
                val reason = intent.getStringExtra("reason")?.takeIf { it.isNotBlank() }
                    ?: "resumed by external intent"

                ShizukuSettings.clearWatchdogPause()
                ConnectionLogManager.logStatus(
                    "WATCHDOG_RESUMED",
                    caller,
                    "$reason (auto_start=$autoStart) ; extras=$extrasSummary ; ${ConnectionLogManager.buildSystemSnapshot()}"
                )
                WatchdogService.onPauseStateChanged()
                WatchdogService.emitWatchdogEvent(context.applicationContext, "RESUMED", reason)

                if (autoStart) {
                    WatchdogService.evaluateAndTriggerSmartRestart(
                        context = context.applicationContext,
                        triggerTag = caller,
                        fromResume = true
                    )
                }
            }
        }
    }

    private fun readLongExtra(intent: Intent, key: String): Long? {
        val value = runCatching { intent.extras?.get(key) }.getOrNull() ?: return null
        return when (value) {
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }
    }

    private fun readBooleanExtra(intent: Intent, key: String, defaultValue: Boolean): Boolean {
        val value = runCatching { intent.extras?.get(key) }.getOrNull() ?: return defaultValue
        return when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            is String -> {
                val s = value.trim().lowercase()
                s == "true" || s == "1" || s == "yes"
            }
            else -> defaultValue
        }
    }
}
