package com.pocketcoder.remote

import java.io.File
import java.util.concurrent.Executors

/** Connection and video events for troubleshooting. Never typed text, clipboard contents or addresses. */
internal class DiagnosticLog(private val folder: File, private val limit: Long = 512 * 1024) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pocketcoder-log").apply { isDaemon = true } }
    private val file get() = File(folder, "diagnostics.log")
    private val previous get() = File(folder, "diagnostics.previous.log")
    fun write(message: String) {
        val line = java.time.Instant.now().toString() + " " + ADDRESS.replace(message, "<address>").replace('\n', ' ') + "\n"
        worker.execute {
            try {
                if (file.length() > limit) { previous.delete(); file.renameTo(previous) }
                file.appendText(line)
            } catch (_: Exception) { }
        }
    }
    /** The most recent lines, small enough for a share sheet. */
    fun recent(maxChars: Int = 60_000): String = worker.submit<String> {
        ((if (previous.exists()) previous.readText() else "") + (if (file.exists()) file.readText() else "")).takeLast(maxChars)
    }.get()
    private companion object { val ADDRESS = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""") }
}
