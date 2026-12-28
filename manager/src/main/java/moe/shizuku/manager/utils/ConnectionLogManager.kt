package moe.shizuku.manager.utils

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import moe.shizuku.manager.ShizukuApplication

object ConnectionLogManager {

    private const val TAG = "ConnectionLogManager"
    private const val FILE_NAME = "connection_log.txt"
    private const val MAX_LINES = 400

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
                event.startsWith("START_") ||
                event.startsWith("STOP_")
        }
    }

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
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

    fun recordStartTrigger(source: String, detail: String) {
        val cleanSource = sanitize(source).ifEmpty { "UNKNOWN" }
        lastStartTrigger = cleanSource
        append(Category.START, "START_TRIGGER", cleanSource, detail)
    }

    fun recordStopTrigger(source: String, detail: String) {
        val cleanSource = sanitize(source).ifEmpty { "UNKNOWN" }
        lastStopTrigger = cleanSource
        append(Category.STOP, "STOP_TRIGGER", cleanSource, detail)
    }

    fun logStart(source: String, detail: String, event: String = "START_STEP") {
        append(Category.START, event, source.ifBlank { lastStartTrigger }, detail)
    }

    fun logStop(source: String, detail: String, event: String = "STOP_STEP") {
        append(Category.STOP, event, source.ifBlank { lastStopTrigger }, detail)
    }

    fun logStatus(event: String, source: String, detail: String) {
        append(Category.STATUS, event, source.ifBlank { "SYSTEM" }, detail)
    }

    fun logError(event: String, source: String, detail: String) {
        append(Category.ERROR, event, source.ifBlank { lastStartTrigger }, detail)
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
        val content = if (entries.isEmpty()) {
            "(empty)\n"
        } else {
            entries.joinToString("\n") { it.toReadableLine() } + "\n"
        }
        outFile.writeText(content)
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
