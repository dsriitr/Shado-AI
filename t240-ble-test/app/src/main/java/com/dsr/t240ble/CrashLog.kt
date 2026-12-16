package com.dsr.t240ble

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Error reports. An uncaught crash is written to a file and shown on the next launch;
 * errors the engine contains ([record]) are shown straight away. Either way the report
 * appears on screen and goes out with Share log — Android's own crash dialog shows nothing.
 */
object CrashLog {
    private const val FILE = "last-crash.txt"

    fun install(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { File(ctx.filesDir, FILE).writeText(format(ctx, "crashed", t.name, e)) } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
    }

    /** A contained error: keep running, but keep the report. Returns its text. */
    fun record(ctx: Context, where: String, e: Throwable): String {
        val text = format(ctx, "hit an error in $where", Thread.currentThread().name, e)
        try { File(ctx.filesDir, FILE).writeText(text) } catch (_: Throwable) {}
        return text
    }

    /** The saved report, if any; reading it clears it. */
    fun takePrevious(ctx: Context): String? {
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return null
        return try { f.readText().also { f.delete() } } catch (_: Exception) { null }
    }

    private fun format(ctx: Context, what: String, thread: String, e: Throwable): String {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "?" }
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return "Shado $v $what at $stamp on thread \"$thread\"\n\n$sw"
    }
}
