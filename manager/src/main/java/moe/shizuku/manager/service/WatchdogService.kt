package moe.shizuku.manager.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.LaunchMethod
import moe.shizuku.manager.log.ConnectionLogActivity
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.utils.ConnectionLogManager
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.SettingsPage
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku

class WatchdogService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingCrashCheck: Runnable? = null
    private var pendingFailureNotice: Runnable? = null
    private var pendingPauseExpiry: Runnable? = null
    private var unlockReceiverRegistered = false

    private val stateListener: (ShizukuStateMachine.State) -> Unit = { state ->
        mainHandler.post {
            when (state) {
                ShizukuStateMachine.State.RUNNING -> {
                    crashPendingRecovery = false
                    cancelPendingRecovery()
                    clearCrashNotification(applicationContext)
                    val prevAttempts = consecutiveAttempts
                    consecutiveAttempts = 0
                    if (prevAttempts > 0) {
                        ConnectionLogManager.logStatus(
                            "WATCHDOG_RECOVERED",
                            "WATCHDOG",
                            "Recovered to RUNNING after $prevAttempts attempt(s) ; ${ConnectionLogManager.buildSystemSnapshot()}"
                        )
                        emitWatchdogEvent(applicationContext, "RECOVERED", "ok")
                    }
                }

                ShizukuStateMachine.State.STOPPING -> {
                    crashPendingRecovery = false
                    cancelPendingRecovery()
                }

                ShizukuStateMachine.State.STOPPED -> {
                    if (!crashPendingRecovery) {
                        cancelPendingRecovery()
                    }
                }

                ShizukuStateMachine.State.CRASHED -> {
                    crashPendingRecovery = true
                    emitWatchdogEvent(applicationContext, "CRASHED", "binder_dead")
                    scheduleCrashEvaluation("WATCHDOG", CRASH_CONFIRM_DELAY_MS)
                }

                else -> Unit
            }
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            mainHandler.post {
                if (needsCrashRecovery()) {
                    scheduleCrashEvaluation("WATCHDOG_UNLOCK", 1_000L)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ConnectionLogManager.ensureDiagnosticsInitialized()
        activeInstance = this
        isRunning.set(true)
        ConnectionLogManager.logStatus(
            "WATCHDOG_ON",
            "WATCHDOG",
            "Smart WatchdogService started ; ${ConnectionLogManager.buildSystemSnapshot()}"
        )
        ShizukuStateMachine.addListener(stateListener)
        runCatching {
            ContextCompat.registerReceiver(
                this,
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_EXPORTED
            )
            unlockReceiverRegistered = true
        }.onFailure {
            Log.w(TAG, "Failed to register unlock receiver: ${it.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                ConnectionLogManager.logStatus(
                    "WATCHDOG_USER_STOP",
                    "WATCHDOG",
                    "User tapped Turn Off in notification"
                )
                ShizukuSettings.setWatchdog(applicationContext, false)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RESUME_WATCHDOG -> {
                ShizukuSettings.clearWatchdogPause()
                ConnectionLogManager.logStatus(
                    "WATCHDOG_RESUMED",
                    "WATCHDOG_NOTIF",
                    "User tapped Resume in notification ; ${ConnectionLogManager.buildSystemSnapshot()}"
                )
                refreshForegroundNotification()
                emitWatchdogEvent(applicationContext, "RESUMED", "notification_action")
                if (needsCrashRecovery()) {
                    scheduleCrashEvaluation("WATCHDOG_RESUME", 500L)
                }
                return START_STICKY
            }
        }

        startOrUpdateForeground()
        schedulePauseExpiryRefresh()
        return START_STICKY
    }

    override fun onDestroy() {
        cancelPendingRecovery()
        cancelPauseExpiryRefresh()
        if (unlockReceiverRegistered) {
            runCatching { unregisterReceiver(unlockReceiver) }
            unlockReceiverRegistered = false
        }
        ShizukuStateMachine.removeListener(stateListener)
        if (activeInstance === this) {
            activeInstance = null
        }
        isRunning.set(false)
        ConnectionLogManager.logStatus(
            "WATCHDOG_OFF",
            "WATCHDOG",
            "WatchdogService destroyed (prefEnabled=${ShizukuSettings.getWatchdog()})"
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startOrUpdateForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID_WATCHDOG,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(
                NOTIFICATION_ID_WATCHDOG,
                notification
            )
        }
    }

    private fun refreshForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID_WATCHDOG, buildNotification())
        schedulePauseExpiryRefresh()
    }

    private fun cancelPendingRecovery() {
        pendingCrashCheck?.let { mainHandler.removeCallbacks(it) }
        pendingCrashCheck = null
        pendingFailureNotice?.let { mainHandler.removeCallbacks(it) }
        pendingFailureNotice = null
    }

    private fun cancelPauseExpiryRefresh() {
        pendingPauseExpiry?.let { mainHandler.removeCallbacks(it) }
        pendingPauseExpiry = null
    }

    private fun schedulePauseExpiryRefresh() {
        cancelPauseExpiryRefresh()
        val remMs = ShizukuSettings.getWatchdogPauseRemainingMs()
        if (remMs <= 0L) return
        val runnable = Runnable {
            pendingPauseExpiry = null
            if (!ShizukuSettings.isWatchdogPaused()) {
                ConnectionLogManager.logStatus(
                    "WATCHDOG_RESUMED",
                    "WATCHDOG_TIMER",
                    "Pause timer expired automatically ; ${ConnectionLogManager.buildSystemSnapshot()}"
                )
                refreshForegroundNotification()
                emitWatchdogEvent(applicationContext, "RESUMED", "timer_expired")
                if (needsCrashRecovery()) {
                    scheduleCrashEvaluation("WATCHDOG_TIMER", 1_000L)
                }
            } else {
                refreshForegroundNotification()
            }
        }
        pendingPauseExpiry = runnable
        val delayMs = remMs.coerceAtMost(60_000L) + 500L
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun scheduleCrashEvaluation(triggerTag: String, delayMs: Long) {
        pendingCrashCheck?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingCrashCheck = null
            val outcome = evaluateAndTriggerSmartRestart(
                context = applicationContext,
                triggerTag = triggerTag,
                fromResume = false
            )
            when (outcome) {
                RestartOutcome.TRIGGERED -> scheduleRecoveryVerification()
                RestartOutcome.MAX_ATTEMPTS -> showCrashNotification(applicationContext)
                RestartOutcome.SKIPPED -> Unit
            }
        }
        pendingCrashCheck = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun scheduleRecoveryVerification() {
        pendingFailureNotice?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingFailureNotice = null
            val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false) || ShizukuStateMachine.isRunning()
            if (!alive && !ShizukuSettings.isWatchdogPaused()) {
                showCrashNotification(applicationContext)
            }
        }
        pendingFailureNotice = runnable
        mainHandler.postDelayed(runnable, RECOVERY_VERIFY_DELAY_MS)
    }

    private fun buildNotification(): Notification {
        val channelId = "shizuku_watchdog"
        val channelName = "Watchdog"

        val channel = NotificationChannel(
            channelId,
            channelName,
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val launchPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WatchdogService::class.java).apply {
            action = ACTION_STOP_SERVICE
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pausedRemMs = ShizukuSettings.getWatchdogPauseRemainingMs()
        val isPaused = pausedRemMs > 0L

        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentIntent(launchPendingIntent)
            .setOngoing(true)

        if (isPaused) {
            val mins = ((pausedRemMs + 59_999L) / 60_000L).coerceAtLeast(1L).toInt()
            val pauseSource = ShizukuSettings.getWatchdogPauseSource()
            val resumeIntent = Intent(this, WatchdogService::class.java).apply {
                action = ACTION_RESUME_WATCHDOG
            }
            val resumePendingIntent = PendingIntent.getService(
                this,
                2,
                resumeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder
                .setContentTitle(getString(R.string.watchdog_paused_title))
                .setContentText(getString(R.string.watchdog_paused_text, pauseSource, mins))
                .addAction(
                    R.drawable.ic_outline_play_arrow_24,
                    getString(R.string.watchdog_resume_action),
                    resumePendingIntent
                )
                .addAction(
                    R.drawable.ic_close_24,
                    getString(R.string.watchdog_turn_off),
                    stopPendingIntent
                )
        } else {
            builder
                .setContentTitle(getString(R.string.watchdog_running_smart))
                .setContentText(getString(R.string.watchdog_running_smart_text))
                .addAction(
                    R.drawable.ic_close_24,
                    getString(R.string.watchdog_turn_off),
                    stopPendingIntent
                )
        }

        return builder.build()
    }

    enum class RestartOutcome {
        TRIGGERED,
        SKIPPED,
        MAX_ATTEMPTS
    }

    companion object {
        private const val TAG = "ShizukuWatchdog"
        private const val NOTIFICATION_ID_WATCHDOG = 1001
        private const val NOTIFICATION_ID_CRASH = 1002
        const val CRASH_CHANNEL_ID = "crash_reports"

        private const val ACTION_STOP_SERVICE = "ACTION_STOP_SERVICE"
        private const val ACTION_RESUME_WATCHDOG = "ACTION_RESUME_WATCHDOG"

        private const val CRASH_CONFIRM_DELAY_MS = 2_000L
        private const val RECOVERY_VERIFY_DELAY_MS = 10_000L
        private const val COOLDOWN_MS = 60_000L
        private const val MAX_CONSECUTIVE_ATTEMPTS = 3

        private val isRunning = AtomicBoolean(false)

        @Volatile
        private var activeInstance: WatchdogService? = null

        @Volatile
        private var consecutiveAttempts: Int = 0

        @Volatile
        private var lastAttemptElapsedMs: Long = 0L

        @Volatile
        private var crashPendingRecovery: Boolean = false

        @JvmStatic
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, WatchdogService::class.java))
            } catch (e: Exception) {
                Log.e("ShizukuApplication", "Failed to start WatchdogService: ${e.message}")
            }
        }

        @JvmStatic
        fun stop(context: Context) {
            context.stopService(Intent(context, WatchdogService::class.java))
        }

        @JvmStatic
        fun isRunning(): Boolean = isRunning.get()

        fun onPauseStateChanged() {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                if (ShizukuSettings.isWatchdogPaused()) {
                    svc.cancelPendingRecovery()
                }
                svc.refreshForegroundNotification()
            }
        }

        private fun needsCrashRecovery(): Boolean {
            if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                crashPendingRecovery = false
                if (ShizukuStateMachine.get() != ShizukuStateMachine.State.RUNNING) {
                    ShizukuStateMachine.set(ShizukuStateMachine.State.RUNNING)
                }
                return false
            }
            val state = ShizukuStateMachine.get()
            if (state == ShizukuStateMachine.State.STARTING || state == ShizukuStateMachine.State.STOPPING) {
                return false
            }
            return crashPendingRecovery || state == ShizukuStateMachine.State.CRASHED
        }

        fun evaluateAndTriggerSmartRestart(
            context: Context,
            triggerTag: String,
            fromResume: Boolean
        ): RestartOutcome {
            if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
                crashPendingRecovery = false
                if (ShizukuStateMachine.get() != ShizukuStateMachine.State.RUNNING) {
                    ShizukuStateMachine.set(ShizukuStateMachine.State.RUNNING)
                }
                return RestartOutcome.SKIPPED
            }
            val currentState = ShizukuStateMachine.get()
            if (currentState == ShizukuStateMachine.State.RUNNING ||
                currentState == ShizukuStateMachine.State.STARTING ||
                currentState == ShizukuStateMachine.State.STOPPING
            ) {
                return RestartOutcome.SKIPPED
            }
            if (!fromResume && currentState != ShizukuStateMachine.State.CRASHED && !crashPendingRecovery) {
                return RestartOutcome.SKIPPED
            }

            if (ShizukuSettings.isWatchdogPaused()) {
                val remSec = (ShizukuSettings.getWatchdogPauseRemainingMs() / 1000L).coerceAtLeast(1L)
                val pauseSrc = ShizukuSettings.getWatchdogPauseSource()
                ConnectionLogManager.logStatus(
                    "WATCHDOG_SKIPPED",
                    triggerTag,
                    "Skipped: paused by $pauseSrc (${remSec}s left) ; ${ConnectionLogManager.buildSystemSnapshot()}"
                )
                emitWatchdogEvent(context, "SKIPPED", "paused")
                return RestartOutcome.SKIPPED
            }

            val cr = context.contentResolver
            val adbEnabled = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0)
            val devOpts = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
            val tcpPort = runCatching { EnvironmentUtils.getAdbTcpPort() }.getOrDefault(-1)
            val wifiOn = isWifiConnected(context)
            val launchMode = ShizukuSettings.getLastLaunchMode()

            if (launchMode != LaunchMethod.ROOT) {
                if (adbEnabled != 1) {
                    ConnectionLogManager.logStatus(
                        "WATCHDOG_SKIPPED",
                        triggerTag,
                        "Skipped: adb_enabled=$adbEnabled (respecting DevGuard/user off) ; ${ConnectionLogManager.buildSystemSnapshot()}"
                    )
                    emitWatchdogEvent(context, "SKIPPED", "adb_disabled")
                    return RestartOutcome.SKIPPED
                }
                if (devOpts != 1) {
                    ConnectionLogManager.logStatus(
                        "WATCHDOG_SKIPPED",
                        triggerTag,
                        "Skipped: dev_opts=$devOpts (respecting DevGuard/user off) ; ${ConnectionLogManager.buildSystemSnapshot()}"
                    )
                    emitWatchdogEvent(context, "SKIPPED", "dev_opts_disabled")
                    return RestartOutcome.SKIPPED
                }
                if (tcpPort <= 0 && !wifiOn) {
                    ConnectionLogManager.logStatus(
                        "WATCHDOG_SKIPPED",
                        triggerTag,
                        "Skipped: no TCP port (tcp=$tcpPort) and Wi-Fi is OFF ; ${ConnectionLogManager.buildSystemSnapshot()}"
                    )
                    emitWatchdogEvent(context, "SKIPPED", "no_tcp_no_wifi")
                    return RestartOutcome.SKIPPED
                }
            }

            val now = SystemClock.elapsedRealtime()
            if (fromResume) {
                consecutiveAttempts = 0
            } else {
                if (consecutiveAttempts >= MAX_CONSECUTIVE_ATTEMPTS) {
                    ConnectionLogManager.logError(
                        "WATCHDOG_SKIPPED",
                        triggerTag,
                        "Stopped auto-restart: reached max attempts ($consecutiveAttempts/$MAX_CONSECUTIVE_ATTEMPTS)"
                    )
                    emitWatchdogEvent(context, "SKIPPED", "max_attempts")
                    return RestartOutcome.MAX_ATTEMPTS
                }
                if (lastAttemptElapsedMs > 0L && (now - lastAttemptElapsedMs) < COOLDOWN_MS) {
                    val waitSec = ((COOLDOWN_MS - (now - lastAttemptElapsedMs)) / 1000L).coerceAtLeast(1L)
                    ConnectionLogManager.logStatus(
                        "WATCHDOG_SKIPPED",
                        triggerTag,
                        "Skipped: cooldown active (${waitSec}s remaining)"
                    )
                    emitWatchdogEvent(context, "SKIPPED", "cooldown")
                    return RestartOutcome.SKIPPED
                }
            }

            consecutiveAttempts += 1
            lastAttemptElapsedMs = now

            ConnectionLogManager.recordStartTrigger(
                triggerTag,
                "Smart Watchdog auto-restart (attempt $consecutiveAttempts/$MAX_CONSECUTIVE_ATTEMPTS, tcp=$tcpPort, wifi=$wifiOn)"
            )
            emitWatchdogEvent(context, "AUTO_RESTART", "ok")
            ShizukuReceiverStarter.start(context)
            return RestartOutcome.TRIGGERED
        }

        fun emitWatchdogEvent(context: Context, event: String, reason: String) {
            runCatching {
                val cr = context.contentResolver
                val adb = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, -1)
                val dev = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, -1)
                val tcpPort = runCatching { EnvironmentUtils.getAdbTcpPort() }.getOrDefault(-1)
                val wifi = isWifiConnected(context)
                val paused = ShizukuSettings.isWatchdogPaused()

                val broadcast = Intent("${BuildConfig.APPLICATION_ID}.WATCHDOG_EVENT").apply {
                    putExtra("event", event)
                    putExtra("reason", reason)
                    putExtra("adb", adb)
                    putExtra("dev", dev)
                    putExtra("tcpPort", tcpPort)
                    putExtra("wifi", wifi)
                    putExtra("paused", paused)
                    putExtra("attempts", consecutiveAttempts)
                    putExtra("timestamp", System.currentTimeMillis())
                }
                context.sendBroadcast(broadcast)
            }.onFailure {
                Log.w(TAG, "Failed to emit WATCHDOG_EVENT: ${it.message}")
            }
        }

        private fun isWifiConnected(context: Context): Boolean {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                } else {
                    false
                }
            }.getOrDefault(false)
        }

        private fun showCrashNotification(context: Context) {
            val channelId = CRASH_CHANNEL_ID
            val channelName = "Crash Reports"

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                channelId,
                channelName,
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(channel)

            val openLogIntent = Intent(context, ConnectionLogActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openLogPendingIntent = PendingIntent.getActivity(
                context,
                0,
                openLogIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val disableIntent = SettingsPage.Notifications.NotificationChannel.buildIntent(context)
            val disablePendingIntent = PendingIntent.getActivity(
                context,
                1,
                disableIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(context, channelId)
                .setContentTitle(context.getString(R.string.watchdog_shizuku_crashed_title))
                .setContentText(context.getString(R.string.watchdog_shizuku_restart_failed_text))
                .setSmallIcon(R.drawable.ic_system_icon)
                .setContentIntent(openLogPendingIntent)
                .setAutoCancel(true)
                .addAction(
                    0,
                    context.getString(R.string.watchdog_shizuku_crashed_action_turn_off_alerts),
                    disablePendingIntent
                )
                .build()

            nm.notify(NOTIFICATION_ID_CRASH, notification)
        }

        private fun clearCrashNotification(context: Context) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIFICATION_ID_CRASH)
            }
        }
    }
}
