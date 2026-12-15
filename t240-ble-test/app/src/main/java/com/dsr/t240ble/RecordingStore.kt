package com.dsr.t240ble

import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Recordings on this phone. File names come from the device: `R20261215-101500.opus`.
 * Live captures that are incomplete end in `.live-partial.opus` / `-partial.opus`;
 * `*.part` files are transfers in progress and are not shown.
 */
object RecordingStore {
    /** The device stores audio at 4000 bytes per second (80-byte slots, 20 ms each). */
    const val BYTES_PER_SEC = 4_000L

    private val nameRe = Regex("""^(?:R|LIVE-)(\d{8})-(\d{6})""")

    fun list(dir: File): List<Recording> {
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && it.name.endsWith(".opus", ignoreCase = true) && it.length() > 0 }
            .map { f ->
                Recording(
                    file = f,
                    startedAt = parseTime(f.name),
                    seconds = f.length() / BYTES_PER_SEC,
                    bytes = f.length(),
                    partial = f.name.contains("partial"),
                )
            }
            .sortedByDescending { it.startedAt ?: it.file.lastModified() }
    }

    fun parseTime(name: String): Long? {
        val m = nameRe.find(name) ?: return null
        return try {
            SimpleDateFormat("yyyyMMddHHmmss", Locale.US).parse(m.groupValues[1] + m.groupValues[2])?.time
        } catch (_: Exception) { null }
    }
}
