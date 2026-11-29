package com.solimes.launcher.core

import com.solimes.launcher.nativebridge.NativeBridge
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogCollector(private val logFile: File) {

    private val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    init {
        logFile.parentFile?.mkdirs()
    }

    @Synchronized
    fun append(source: String, line: String) {
        val stamp = formatter.format(Date())
        val entry = "[$stamp][$source] $line"
        logFile.appendText(entry + "\n")
    }

    @Synchronized
    fun flushNativeLogs() {
        val nativeLines = NativeBridge.drainLogs()
        for (line in nativeLines) {
            append("NATIVE", line)
        }
    }

    fun readTail(maxLines: Int = 120): List<String> {
        if (!logFile.exists()) return emptyList()
        return logFile.readLines().takeLast(maxLines)
    }

    fun clear() {
        if (logFile.exists()) {
            logFile.writeText("")
        }
    }
}
