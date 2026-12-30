package com.mirrorpull.app.core.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure-JVM lightweight ring-buffer + rotating file logger so users can view,
 * copy, and share diagnostics directly inside the app without adb logcat.
 */
object AppLogger {
    private const val MAX_MEMORY_LINES = 600
    private const val MAX_FILE_BYTES = 2L * 1024L * 1024L // 2 MB cap (+ 1 backup)

    private val lock = Any()
    private val ring = ArrayDeque<String>(MAX_MEMORY_LINES)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var crashHandlerInstalled = false

    private val fmt = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun attachFile(file: File) {
        synchronized(lock) {
            runCatching {
                file.parentFile?.mkdirs()
                logFile = file
                // Load tail of existing log file so previous-session errors remain visible
                val loaded = readTailLines(file, 300)
                if (loaded.isNotEmpty()) {
                    ring.clear()
                    loaded.forEach { ring.addLast(it) }
                    _lines.value = ring.toList()
                }
            }
        }
        installCrashHandler()
        i("App", "Diagnostic logger initialized (${file.name})")
    }

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                e("CRASH", "Uncaught exception on thread ${thread.name}: ${throwable.stackTraceToString().take(4000)}")
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    fun i(tag: String, message: String) = append("I", tag, message)
    fun w(tag: String, message: String) = append("W", tag, message)
    fun e(tag: String, message: String, error: Throwable? = null) {
        val full = if (error != null) {
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            "$message ($detail)"
        } else {
            message
        }
        append("E", tag, full)
    }

    private fun append(level: String, tag: String, message: String) {
        val ts = fmt.get()?.format(Date()) ?: ""
        val sanitized = message.replace('\n', ' ').replace('\r', ' ').trim()
        val entry = "$ts [$level/$tag] $sanitized"
        synchronized(lock) {
            if (ring.size >= MAX_MEMORY_LINES) {
                ring.removeFirst()
            }
            ring.addLast(entry)
            _lines.value = ring.toList()

            val file = logFile
            if (file != null) {
                runCatching {
                    if (file.exists() && file.length() >= MAX_FILE_BYTES) {
                        val backup = File(file.parentFile, "${file.name}.1")
                        if (backup.exists()) backup.delete()
                        file.renameTo(backup)
                    }
                    file.appendText(entry + "\n")
                }
            }
        }
    }

    fun exportAllText(): String = synchronized(lock) {
        val file = logFile
        val parts = mutableListOf<String>()
        if (file != null) {
            val backup = File(file.parentFile, "${file.name}.1")
            if (backup.exists()) {
                runCatching { parts += backup.readText() }
            }
            if (file.exists()) {
                runCatching { parts += file.readText() }
            }
        }
        if (parts.isEmpty()) {
            ring.joinToString("\n")
        } else {
            parts.joinToString("\n").trimEnd()
        }
    }

    fun getLogFile(): File? = logFile

    fun clear() {
        synchronized(lock) {
            ring.clear()
            _lines.value = emptyList()
            logFile?.let { f ->
                runCatching { f.delete() }
                runCatching { File(f.parentFile, "${f.name}.1").delete() }
            }
        }
        i("App", "Diagnostic logs cleared")
    }

    private fun readTailLines(file: File, maxLines: Int): List<String> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val lines = file.readLines()
            if (lines.size <= maxLines) lines else lines.takeLast(maxLines)
        }.getOrDefault(emptyList())
    }
}
