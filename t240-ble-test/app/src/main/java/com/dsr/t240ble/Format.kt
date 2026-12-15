package com.dsr.t240ble

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/** Human-facing formatting, shared by the screens and the notification. */
object Format {
    /** Timer style: 0:07, 12:34, 1:02:03. */
    fun clock(sec: Long): String {
        val s = sec.coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    /** Prose style: 38 sec, 12 min, 1 hr 4 min. */
    fun duration(sec: Long): String = when {
        sec < 60 -> "$sec sec"
        sec < 3600 -> "${sec / 60} min"
        else -> "${sec / 3600} hr" + (sec / 60 % 60).let { if (it > 0) " $it min" else "" }
    }

    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${(bytes / 1024.0).roundToLong()} KB"
        bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
        else -> "%.2f GB".format(bytes / 1024.0 / 1024.0 / 1024.0)
    }

    fun timeOfDay(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

    /** Today / Yesterday / Mon, 14 Dec (adds the year when it isn't this year). */
    fun day(ms: Long, now: Long = System.currentTimeMillis()): String {
        val d = Calendar.getInstance().apply { timeInMillis = ms }
        val n = Calendar.getInstance().apply { timeInMillis = now }
        val days = daysBetween(d, n)
        return when {
            days == 0L -> "Today"
            days == 1L -> "Yesterday"
            d.get(Calendar.YEAR) == n.get(Calendar.YEAR) ->
                SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(Date(ms))
            else -> SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault()).format(Date(ms))
        }
    }

    /** "just now", "5 min ago", "today at 10:42", "yesterday at 18:20", "14 Dec at 09:00". */
    fun relative(ms: Long, now: Long = System.currentTimeMillis()): String {
        val diff = now - ms
        return when {
            diff < 60_000 -> "just now"
            diff < 3_600_000 -> "${diff / 60_000} min ago"
            else -> {
                val day = day(ms, now)
                val prefix = if (day == "Today" || day == "Yesterday") day.lowercase() else day
                "$prefix at ${timeOfDay(ms)}"
            }
        }
    }

    fun eta(remainingBytes: Long, kbPerSec: Double): String? {
        if (kbPerSec < 0.5 || remainingBytes <= 0) return null
        val sec = (remainingBytes / 1024.0 / kbPerSec).roundToLong()
        return when {
            sec < 60 -> "less than a minute left"
            sec < 3600 -> "about ${(sec + 30) / 60} min left"
            else -> "about ${sec / 3600} hr ${sec / 60 % 60} min left"
        }
    }

    private fun daysBetween(a: Calendar, b: Calendar): Long {
        fun midnight(c: Calendar) = (c.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return ((midnight(b) - midnight(a)) / 86_400_000.0).roundToLong()
    }
}
