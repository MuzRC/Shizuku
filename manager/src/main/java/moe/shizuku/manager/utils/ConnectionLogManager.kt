package moe.shizuku.manager.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import moe.shizuku.manager.ShizukuApplication

object ConnectionLogManager {

    private const val TAG = "ConnectionLogManager"
    private const val FILE_NAME = "connection_log.txt"
    private const val PREF_META = "connection_log_meta"
    private const val KEY_LAST_EXIT_TS = "last_exit_ts"
    private const val MAX_LINES = 600

    enum class Category {
        START,
        STOP,
        STATUS,
        ERROR
    }

    data class LogEntry(
        val timestamp: String,
        val category: Category,
        val event: String,
        val source: String,
        val detail: String
    ) {
        fun toLine(): String {
            return listOf(timestamp, category.name, event, source, detail)
                .joinToString("|") { sanitize(it) }
        }

        fun toReadableLine(): String {
            return "[$timestamp] [${category.name}] $event | $source | $detail"
        }

        fun toShortSummary(): String {
            val shortTime = if (timestamp.length >= 19) timestamp.substring(11, 19) else timestamp
            return "$shortTime • $event ($source)"
        }

        fun isStartOrStopRelated(): Boolean {
            return category == Category.START ||
                category == Category.STOP ||
                event == "STOP_CRASHED" ||
                event == "SETTING_CHANGED" ||
                event == "PROCESS_EXIT" ||
                event.startsWith("START_") ||
                event.startsWith("STOP_") ||
                event.startsWith("WATCHDOG_")
        }
    }

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val diagnosticsInitialized = AtomicBoolean(false)
    private val dateFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat {
            return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        }
    }

    @Volatile
    var lastStartTrigger: String = "UNKNOWN"
        private set

    @Volatile
    var lastStopTrigger: String = "UNKNOWN"
        private set

    @Volatile
    private var runningSinceElapsedMs: Long = 0L

    @Volatile
    private var lastAdbEnabled: Int = Int.MIN_VALUE

    @Volatile
    private var lastAdbWifiEnabled: Int = Int.MIN_VALUE

    @Volatile
    private var lastDevOptsEnabled: Int = Int.MIN_VALUE

    private var settingsObserver: ContentObserver? = null

    private fun sanitize(text: String): String {
        return text
            .replace("\r", " ")
            .replace("\n", " ")
            .replace("|", "/")
            .trim()
    }

    private fun getLogFile(): File? {
        return runCatching {
            val context = ShizukuApplication.appContext
            val dir = context.filesDir ?: return null
            if (!dir.exists()) dir.mkdirs()
            File(dir, FILE_NAME)
        }.getOrNull()
    }

    fun ensureDiagnosticsInitialized() {
        if (!diagnosticsInitialized.compareAndSet(false, true)) return
        runCatching {
            val context = ShizukuApplication.appContext
            registerSettingsObserver(context)
            recordHistoricalProcessExits(context)
        }.onFailure {
            diagnosticsInitialized.set(false)
            Log.w(TAG, "Failed to initialize diagnostics: ${it.message}")
        }
    }

    private fun registerSettingsObserver(context: Context) {
        val cr = context.contentResolver
        lastAdbEnabled = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, -1)
        lastAdbWifiEnabled = Settings.Global.getInt(cr, "adb_wifi_enabled", -1)
        lastDevOptsEnabled = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, -1)

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                checkSettingChanges(context)
            }
        }
        settingsObserver = observer

        listOf(
            Settings.Global.getUriFor(Settings.Global.ADB_ENABLED),
            Settings.Global.getUriFor("adb_wifi_enabled"),
            Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
        ).forEach { uri ->
            if (uri != null) {
                runCatching { cr.registerContentObserver(uri, false, observer) }
            }
        }
    }

    private fun checkSettingChanges(context: Context) {
        runCatching {
            val cr = context.contentResolver
            val newAdb = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, -1)
            val newWadb = Settings.Global.getInt(cr, "adb_wifi_enabled", -1)
            val newDev = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, -1)

            val changes = mutableListOf<String>()
            var droppedToZero = false

            if (lastAdbEnabled != Int.MIN_VALUE && newAdb != lastAdbEnabled) {
                changes.add("adb_enabled: $lastAdbEnabled -> $newAdb")
                if (lastAdbEnabled == 1 && newAdb == 0) droppedToZero = true
            }
            if (lastAdbWifiEnabled != Int.MIN_VALUE && newWadb != lastAdbWifiEnabled) {
                changes.add("adb_wifi_enabled: $lastAdbWifiEnabled -> $newWadb")
            }
            if (lastDevOptsEnabled != Int.MIN_VALUE && newDev != lastDevOptsEnabled) {
                changes.add("dev_opts: $lastDevOptsEnabled -> $newDev")
                if (lastDevOptsEnabled == 1 && newDev == 0) droppedToZero = true
            }

            lastAdbEnabled = newAdb
            lastAdbWifiEnabled = newWadb
            lastDevOptsEnabled = newDev

            if (changes.isNotEmpty()) {
                val msg = "${changes.joinToString(", ")} ; ${buildSystemSnapshot()}"
                if (droppedToZero && ShizukuStateMachine.isRunning()) {
                    append(Category.STOP, "SETTING_CHANGED", "SYSTEM_SETTINGS", msg)
                } else {
                    append(Category.STATUS, "SETTING_CHANGED", "SYSTEM_SETTINGS", msg)
                }
            }
        }
    }

    private fun recordHistoricalProcessExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (reasons.isEmpty()) return

            val prefs = context.getSharedPreferences(PREF_META, Context.MODE_PRIVATE)
            val lastSavedTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            var newestTs = lastSavedTs

            val newItems = reasons
                .filter { it.timestamp > lastSavedTs }
                .sortedBy { it.timestamp }

            for (info in newItems) {
                if (info.timestamp > newestTs) newestTs = info.timestamp
                val reasonName = exitReasonName(info.reason)
                val exitTime = dateFormat.get()?.format(Date(info.timestamp)) ?: info.timestamp.toString()
                val desc = info.description?.take(120) ?: "-"
                val detail = "exitAt=$exitTime reason=$reasonName(${info.reason}) status=${info.status} imp=${info.importance} desc=$desc"
                val cat = if (info.reason == ApplicationExitInfo.REASON_USER_REQUESTED ||
                    info.reason == ApplicationExitInfo.REASON_EXIT_SELF
                ) {
                    Category.STATUS
                } else {
                    Category.ERROR
                }
                append(cat, "PROCESS_EXIT", "ANDROID_AM", detail)
            }

            if (newestTs > lastSavedTs) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, newestTs).apply()
            }
        }
    }

    private fun exitReasonName(reason: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "UNKNOWN"
        return when (reason) {
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_OTHER -> "OTHER"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
            else -> "REASON_$reason"
        }
    }

    fun buildSystemSnapshot(): String {
        return runCatching {
            val context = ShizukuApplication.appContext
            val cr = context.contentResolver
            val adb = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, -1)
            val wadb = Settings.Global.getInt(cr, "adb_wifi_enabled", -1)
            val dev = Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, -1)
            val tcp = runCatching { EnvironmentUtils.getAdbTcpPort() }.getOrDefault(-1)

            val wifi = runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) "ON" else "OFF"
                } else {
                    "?"
                }
            }.getOrDefault("?")

            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val scr = if (pm?.isInteractive == true) "ON" else "OFF"
            val psave = if (pm?.isPowerSaveMode == true) "1" else "0"
            val doze = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm?.isDeviceIdleMode == true) "1" else "0"
            val batOpt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm != null) {
                if (pm.isIgnoringBatteryOptimizations(context.packageName)) "ignored" else "restricted"
            } else {
                "?"
            }

            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val lockState = if (km?.isKeyguardLocked == true) "1" else "0"

            "adb=$adb wadb=$wadb dev=$dev tcp=$tcp wifi=$wifi scr=$scr lock=$lockState doze=$doze psave=$psave batOpt=$batOpt"
        }.getOrDefault("snapshot=unavailable")
    }

    fun formatIntentExtras(intent: Intent?): String {
        val extras = intent?.extras ?: return "none"
        val keys = runCatching { extras.keySet() }.getOrNull() ?: return "none"
        if (keys.isEmpty()) return "none"
        return keys.sorted().joinToString(", ") { key ->
            val raw = runCatching { extras.get(key)?.toString() }.getOrNull() ?: "null"
            val masked = if (key.contains("auth", ignoreCase = true) || key.contains("token", ignoreCase = true)) {
                when {
                    raw.isEmpty() || raw == "null" -> "empty"
                    raw.length <= 4 -> "****(len=${raw.length})"
                    else -> "${raw.take(2)}****(len=${raw.length})"
                }
            } else {
                sanitize(raw).take(60)
            }
            "$key=$masked"
        }
    }

    private fun consumeUptimeText(): String {
        val started = runningSinceElapsedMs
        if (started <= 0L) return "n/a"
        val elapsedSec = ((SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)) / 1000L
        val h = elapsedSec / 3600L
        val m = (elapsedSec % 3600L) / 60L
        val s = elapsedSec % 60L
        return when {
            h > 0L -> "${h}h ${m}m ${s}s"
            m > 0L -> "${m}m ${s}s"
            else -> "${s}s"
        }
    }

    fun logStateTransition(oldState: String, newState: String) {
        ensureDiagnosticsInitialized()
        val snap = buildSystemSnapshot()
        when (newState) {
            "STARTING" -> append(Category.STATUS, "STARTING", lastStartTrigger, "$oldState -> STARTING ; $snap")
            "RUNNING" -> {
                runningSinceElapsedMs = SystemClock.elapsedRealtime()
                append(Category.STATUS, "RUNNING", lastStartTrigger, "$oldState -> RUNNING ; $snap")
            }
            "STOPPING" -> {
                val up = consumeUptimeText()
                append(Category.STATUS, "STOPPING", lastStopTrigger, "$oldState -> STOPPING ; uptime=$up ; $snap")
            }
            "STOPPED" -> {
                val up = consumeUptimeText()
                runningSinceElapsedMs = 0L
                append(Category.STATUS, "STOPPED", lastStopTrigger, "$oldState -> STOPPED ; uptime=$up ; $snap")
            }
            "CRASHED" -> {
                val up = consumeUptimeText()
                runningSinceElapsedMs = 0L
                append(
                    Category.ERROR,
                    "STOP_CRASHED",
                    "BINDER_DEAD",
                    "$oldState -> CRASHED (Binder dead without stop trigger) ; uptime=$up ; $snap"
                )
            }
            else -> append(Category.STATUS, newState, "STATE_MACHINE", "$oldState -> $newState ; $snap")
        }
    }

    fun recordStartTrigger(source: String, detail: String) {
        ensureDiagnosticsInitialized()
        val cleanSource = sanitize(source).ifEmpty { "UNKNOWN" }
        lastStartTrigger = cleanSource
        append(Category.START, "START_TRIGGER", cleanSource, "$detail ; ${buildSystemSnapshot()}")
    }

    fun recordStopTrigger(source: String, detail: String) {
        ensureDiagnosticsInitialized()
        val cleanSource = sanitize(source).ifEmpty { "UNKNOWN" }
        lastStopTrigger = cleanSource
        val up = consumeUptimeText()
        append(Category.STOP, "STOP_TRIGGER", cleanSource, "$detail ; uptime=$up ; ${buildSystemSnapshot()}")
    }

    fun logStart(source: String, detail: String, event: String = "START_STEP") {
        ensureDiagnosticsInitialized()
        append(Category.START, event, source.ifBlank { lastStartTrigger }, detail)
    }

    fun logStop(source: String, detail: String, event: String = "STOP_STEP") {
        ensureDiagnosticsInitialized()
        append(Category.STOP, event, source.ifBlank { lastStopTrigger }, detail)
    }

    fun logStatus(event: String, source: String, detail: String) {
        ensureDiagnosticsInitialized()
        append(Category.STATUS, event, source.ifBlank { "SYSTEM" }, detail)
    }

    fun logError(event: String, source: String, detail: String) {
        ensureDiagnosticsInitialized()
        val fullDetail = if (detail.contains("adb=")) detail else "$detail ; ${buildSystemSnapshot()}"
        append(Category.ERROR, event, source.ifBlank { lastStartTrigger }, fullDetail)
    }

    fun logStarterOutput(source: String, rawChunk: String) {
        ensureDiagnosticsInitialized()
        val lines = rawChunk.split('\n', '\r')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return

        val src = source.ifBlank { lastStartTrigger }
        for (line in lines) {
            val clipped = line.take(220)
            val lower = clipped.lowercase(Locale.US)
            val isErr = (lower.contains("error") ||
                lower.contains("fail") ||
                lower.contains("denied") ||
                lower.contains("exception") ||
                lower.contains("cannot") ||
                lower.contains("killed") ||
                (lower.contains("exit with") && !lower.contains("exit with 0")))
            if (isErr) {
                append(Category.ERROR, "STARTER_ERR", src, clipped)
            } else {
                append(Category.START, "STARTER_OUT", src, clipped)
            }
        }
    }

    private fun append(category: Category, event: String, source: String, detail: String) {
        val ts = dateFormat.get()?.format(Date()) ?: ""
        val entry = LogEntry(
            timestamp = ts,
            category = category,
            event = sanitize(event).ifEmpty { category.name },
            source = sanitize(source).ifEmpty { "UNKNOWN" },
            detail = sanitize(detail)
        )

        Log.i(TAG, entry.toReadableLine())

        synchronized(lock) {
            runCatching {
                val file = getLogFile() ?: return@runCatching
                val lines = if (file.exists()) {
                    file.readLines().toMutableList()
                } else {
                    mutableListOf()
                }
                lines.add(entry.toLine())
                if (lines.size > MAX_LINES) {
                    val trimmed = lines.takeLast(MAX_LINES)
                    file.writeText(trimmed.joinToString("\n") + "\n")
                } else {
                    file.appendText(entry.toLine() + "\n")
                }
            }.onFailure {
                Log.w(TAG, "Failed to write connection log: ${it.message}")
            }
        }

        listeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    fun getEntries(): List<LogEntry> {
        synchronized(lock) {
            return runCatching {
                val file = getLogFile() ?: return emptyList()
                if (!file.exists()) return emptyList()
                file.readLines()
                    .asSequence()
                    .mapNotNull { parseLine(it) }
                    .toList()
                    .asReversed()
            }.getOrDefault(emptyList())
        }
    }

    fun getLatestSummaryText(): String {
        val latest = getEntries().firstOrNull() ?: return ""
        return latest.toShortSummary()
    }

    fun clear() {
        synchronized(lock) {
            runCatching {
                val file = getLogFile() ?: return@runCatching
                if (file.exists()) {
                    file.writeText("")
                }
            }
        }
        listeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    fun exportToCacheFile(context: Context, entries: List<LogEntry>): File {
        val outFile = File(context.cacheDir, "shizuku_connection_log.txt")
        val header = "# Shizuku Connection Log\n# Current snapshot: ${buildSystemSnapshot()}\n\n"
        val body = if (entries.isEmpty()) {
            "(empty)\n"
        } else {
            entries.joinToString("\n") { it.toReadableLine() } + "\n"
        }
        outFile.writeText(header + body)
        return outFile
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun parseLine(line: String): LogEntry? {
        if (line.isBlank()) return null
        val parts = line.split("|", limit = 5)
        if (parts.size < 5) return null
        val cat = runCatching { Category.valueOf(parts[1]) }.getOrDefault(Category.STATUS)
        return LogEntry(
            timestamp = parts[0],
            category = cat,
            event = parts[2],
            source = parts[3],
            detail = parts[4]
        )
    }
}
