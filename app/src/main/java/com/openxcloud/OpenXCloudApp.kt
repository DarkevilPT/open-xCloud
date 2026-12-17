package com.openxcloud

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Keeps the last crash on disk so the next launch can show it.
 *
 * A native client that dies mid-session is hard to debug from a phone: this stores the stack trace
 * (or the signal name for a native death) and the device fingerprint, and the settings screen offers
 * to copy it.
 */
class OpenXCloudApp : Application() {

    override fun onCreate() {
        super.onCreate()
        com.openxcloud.diagnostics.Diagnostics.attach(this)
        com.openxcloud.diagnostics.Diagnostics.event(
            "app start on ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}",
        )
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(this, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        private const val PREFS = "openxcloud_crash"
        private const val KEY_LAST = "last"

        fun record(context: Context, thread: Thread, error: Throwable) {
            val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
            val report = buildString {
                appendLine("time=" + System.currentTimeMillis())
                appendLine("thread=" + thread.name)
                appendLine("device=" + Build.MANUFACTURER + " " + Build.MODEL + " / Android " + Build.VERSION.RELEASE)
                appendLine("threads: crash")
                append(trace.take(6000))
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST, report)
                .apply()
        }

        fun last(context: Context): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, "").orEmpty()

        fun clear(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_LAST).apply()
        }
    }
}
