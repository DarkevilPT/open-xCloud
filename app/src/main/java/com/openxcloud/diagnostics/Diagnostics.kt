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
 */
object Diagnostics {

    private const val LIMIT = 400
    private val events = ConcurrentLinkedDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun event(message: String) {
        val line = "${clock.format(Date())}  $message"
        events.addLast(line)
        while (events.size > LIMIT) events.pollFirst()
    }

    fun lines(): List<String> = events.toList()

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
