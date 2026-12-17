package com.openxcloud.diagnostics

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * One place that records what the app did and when, so a report can say why a session or a
 * catalogue load failed instead of only what the last screen looked like.
 *
 * The log is written through to disk: a native death (the decoder, libwebrtc, the GPU driver) kills
 * the process without an exception, and the only useful evidence is what happened just before it.
 */
object Diagnostics {

    private const val LIMIT = 400
    private const val PREVIOUS_RUN_LINES = 120
    private const val MAX_FILE_BYTES = 256_000L

    private val events = ConcurrentLinkedDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var logFile: File? = null

    fun attach(context: Context) {
        if (logFile != null) return
        val file = File(context.filesDir, "diagnostics.log")
        logFile = file
        runCatching {
            if (file.length() == 0L) return
            val previous = file.readLines().takeLast(PREVIOUS_RUN_LINES)
            events.addLast("=== previous run ===")
            previous.forEach { events.addLast(it) }
        }
        events.addLast("=== this run ===")
    }

    fun event(message: String) {
        val line = "${clock.format(Date())}  $message"
        events.addLast(line)
        while (events.size > LIMIT) events.pollFirst()
        persist(line)
    }

    fun lines(): List<String> = events.toList()

    private fun persist(line: String) {
        val file = logFile ?: return
        runCatching {
            file.appendText(line + "\n")
            if (file.length() > MAX_FILE_BYTES) {
                file.writeText(file.readLines().takeLast(LIMIT).joinToString("\n") + "\n")
            }
        }
    }

    /** Writes the report into the FileProvider path the share sheet can read. */
    fun export(context: Context, body: String): File {
        val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "open-xcloud-diagnostics-$stamp.txt")
        file.writeText(body)
        return file
    }

    fun shareUri(context: Context, file: File) =
        FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
}
