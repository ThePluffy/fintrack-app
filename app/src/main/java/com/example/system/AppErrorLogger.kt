package com.example.system

import android.content.Context
import android.util.Log
import com.example.domain.DateUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.UUID

data class ErrorLogEntry(
    val id: String,
    val timestampMillis: Long,
    val source: String,
    val message: String,
    val details: String = ""
)

/**
 * Local persistent error log so users can inspect, copy, share, and clear errors after fixes.
 * Uses a self-contained app-private log file (max 100 entries) with zero external dependencies
 * so it never requires Room migrations and works cleanly in both Android runtime and JVM unit tests.
 */
object AppErrorLogger {
    private const val TAG = "AppErrorLogger"
    private const val MAX_ENTRIES = 100
    internal const val MAX_MESSAGE_LENGTH = 300
    private const val FILE_NAME = "finanzkompass_error_log.tsv"

    private val lock = Any()
    private var logFile: File? = null
    private var uncaughtHandlerInstalled = false

    private val _logs = MutableStateFlow<List<ErrorLogEntry>>(emptyList())
    val logs: StateFlow<List<ErrorLogEntry>> = _logs.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (logFile == null) {
                logFile = File(context.applicationContext.filesDir, FILE_NAME)
                _logs.value = readEntriesLocked()
            }
            if (!uncaughtHandlerInstalled) {
                uncaughtHandlerInstalled = true
                val previous = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    try {
                        logError(
                            source = "App-Absturz (${thread.name})",
                            message = throwable.localizedMessage ?: throwable.javaClass.simpleName,
                            throwable = throwable
                        )
                    } catch (_: Throwable) {
                        // Never block crash propagation
                    }
                    previous?.uncaughtException(thread, throwable)
                }
            }
        }
    }

    /**
     * Test hook for local JVM unit tests without an Android Context.
     */
    internal fun initForFile(file: File) {
        synchronized(lock) {
            logFile = file
            _logs.value = readEntriesLocked()
        }
    }

    fun logError(
        source: String,
        message: String,
        throwable: Throwable? = null,
        details: String = ""
    ) {
        // Capped like the details: exception texts can carry whole inputs (e.g. org.json quotes the parsed file)
        val cleanMsg = message.trim().ifBlank { throwable?.javaClass?.simpleName ?: "Unbekannter Fehler" }
            .take(MAX_MESSAGE_LENGTH)
        val detailText = buildString {
            if (details.isNotBlank()) {
                appendLine(details.trim())
            }
            if (throwable != null) {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stackLines = sw.toString().lines().take(12).joinToString("\n")
                append(stackLines)
            }
        }.trim().take(1800)

        runCatching { Log.e(TAG, "[$source] $cleanMsg", throwable) }

        val entry = ErrorLogEntry(
            id = UUID.randomUUID().toString(),
            timestampMillis = System.currentTimeMillis(),
            source = source.trim().ifBlank { "App" },
            message = cleanMsg,
            details = detailText
        )

        synchronized(lock) {
            val updated = (listOf(entry) + _logs.value).take(MAX_ENTRIES)
            _logs.value = updated
            writeEntriesLocked(updated)
        }
    }

    fun removeEntry(id: String) {
        synchronized(lock) {
            val updated = _logs.value.filterNot { it.id == id }
            _logs.value = updated
            writeEntriesLocked(updated)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            _logs.value = emptyList()
            writeEntriesLocked(emptyList())
        }
    }

    fun formatAllForClipboard(): String {
        val current = _logs.value
        if (current.isEmpty()) return "FinTrack Fehler-Protokoll: Keine Einträge vorhanden."
        return buildString {
            appendLine("=== FinTrack Fehler-Protokoll (${current.size} Einträge, Berliner Zeit) ===")
            current.forEachIndexed { idx, e ->
                appendLine()
                appendLine("#${idx + 1} [${DateUtils.formatDateTimeGerman(e.timestampMillis)}] ${e.source}")
                appendLine("Meldung: ${e.message}")
                if (e.details.isNotBlank()) {
                    appendLine("Details:")
                    appendLine(e.details)
                }
            }
        }.trim()
    }

    private fun readEntriesLocked(): List<ErrorLogEntry> {
        val f = logFile ?: return emptyList()
        if (!f.exists()) return emptyList()
        return runCatching {
            f.readLines(Charsets.UTF_8)
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 4) return@mapNotNull null
                    ErrorLogEntry(
                        id = unescapeField(parts[0]),
                        timestampMillis = parts[1].toLongOrNull() ?: 0L,
                        source = unescapeField(parts[2]),
                        message = unescapeField(parts[3]),
                        details = parts.getOrNull(4)?.let { unescapeField(it) }.orEmpty()
                    )
                }
        }.getOrDefault(emptyList())
    }

    private fun writeEntriesLocked(entries: List<ErrorLogEntry>) {
        val f = logFile ?: return
        runCatching {
            val payload = entries.joinToString("\n") { e ->
                listOf(
                    escapeField(e.id),
                    e.timestampMillis.toString(),
                    escapeField(e.source),
                    escapeField(e.message),
                    escapeField(e.details)
                ).joinToString("\t")
            }
            f.writeText(payload, Charsets.UTF_8)
        }
    }

    private fun escapeField(raw: String): String {
        return raw
            .replace("\\", "\\\\")
            .replace("\t", "\\t")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
    }

    private fun unescapeField(escaped: String): String {
        val sb = StringBuilder(escaped.length)
        var i = 0
        while (i < escaped.length) {
            val c = escaped[i]
            if (c == '\\' && i + 1 < escaped.length) {
                when (escaped[i + 1]) {
                    '\\' -> sb.append('\\')
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    else -> {
                        sb.append('\\')
                        sb.append(escaped[i + 1])
                    }
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
