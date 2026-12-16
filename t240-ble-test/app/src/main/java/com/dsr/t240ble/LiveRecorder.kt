package com.dsr.t240ble

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue

/**
 * BLE real-time audio (protocol doc 三、1), one instance per BLE connection.
 *
 *   0x14            recording started (by the app or the device button):
 *                   `01 14 00 {"file":"R….opus","creat_time":…}` or `{"RecordStartErr":"…"}`
 *   02 | cmd | idx  live opus frames, `index` counting from 0, ≤320 bytes each
 *   0x15 / 0x16     pause / resume replies, 1 byte (0x01 ok)
 *   0x17 crcL crcH  recording stopped, CRC of the file the device saved
 *
 * The device saves every recording to its card as well, so live capture only has to be
 * right when it is complete. A recording that arrives whole, gap-free and CRC-matched is
 * saved under the device's own file name — the same name bulk sync uses, so bulk sync
 * sees it is already there and skips it. Anything less (link lost, missing frames, CRC
 * mismatch, joined mid-recording) is saved under a different name, which leaves the real
 * name free for bulk sync to fetch the complete copy from the device later.
 *
 * [offer] runs on the BLE binder thread and decides synchronously which notifications are
 * live-stream traffic; everything else is left for MainActivity's normal parser.
 */
class LiveRecorder(
    private val dir: File,
    private val log: (String) -> Unit,
    private val onState: (RecUi) -> Unit,
) {
    companion object {
        const val CMD_REC_START = 0x14
        const val CMD_REC_PAUSE = 0x15
        const val CMD_REC_RESUME = 0x16
        const val CMD_REC_STOP = 0x17
        const val TYPE_AUDIO: Byte = 0x02
        const val BYTES_PER_SEC = 4_000          // opus 32 kbps CBR (doc 一、4)
        const val LOG_EVERY_MS = 30_000L
        const val STATE_EVERY_MS = 1_000L
        private val STOP = ByteArray(0)

        fun clock(bytes: Long): String {
            val s = bytes / BYTES_PER_SEC
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
            else "%d:%02d".format(s / 60, s % 60)
        }
    }

    private val q = LinkedBlockingQueue<ByteArray>()
    @Volatile private var alive = true
    @Volatile private var closeReason = ""

    /** True while a recording is being captured. Read from the UI thread. */
    @Volatile var recording = false
        private set

    // binder-thread state for [offer]: keeps the pieces of a split 0x14 JSON together
    private var braceDepth = 0

    // live-thread state
    private var cmdBuf = ByteArray(0)
    private var out: BufferedOutputStream? = null
    private var part: File? = null
    private var name = ""
    private var joinedMidway = false
    private var bytes = 0L
    private var crc = 0xFFFF
    private var expect = -1
    private var gaps = 0
    private var lastLog = 0L
    private var lastState = 0L
    private var paused = false
    private var frameNo = 0

    init { Thread(::run, "live-rx").apply { isDaemon = true }.start() }

    /**
     * Binder thread. Claims audio frames and recording replies (and the continuation of a
     * split 0x14 reply); returns false for anything else.
     */
    fun offer(b: ByteArray): Boolean {
        if (!alive || b.isEmpty()) return false
        if (b[0] == TYPE_AUDIO) { q.offer(b); return true }
        if (braceDepth > 0) {                       // rest of a 0x14 JSON
            braceDepth += braces(b, 0)
            if (braceDepth <= 0) braceDepth = 0
            q.offer(b); return true
        }
        if (b.size >= 3 && b[0] == 0x01.toByte() && b[2] == 0.toByte()) {
            val cmd = b[1].toInt() and 0xFF
            if (cmd in CMD_REC_START..CMD_REC_STOP) {
                if (cmd == CMD_REC_START) braceDepth = maxOf(0, braces(b, 3))
                q.offer(b); return true
            }
        }
        return false
    }

    /** The BLE link is gone: finish whatever was being captured and end the thread. */
    fun close(reason: String) {
        if (!alive) return
        closeReason = reason
        alive = false
        q.offer(STOP)
    }

    private fun braces(b: ByteArray, from: Int): Int {
        var d = 0
        for (i in from until b.size) when (b[i]) {
            '{'.code.toByte() -> d++
            '}'.code.toByte() -> d--
        }
        return d
    }

    // ------------------------------------------------------------------ live thread

    private fun run() {
        while (true) {
            val b = q.take()
            if (b === STOP) {
                if (out != null) finish(devCrc = null, interrupted = closeReason)
                return
            }
            try { ingest(b) } catch (e: Exception) { log("!! live: $e") }
        }
    }

    private fun ingest(b: ByteArray) {
        if (b[0] == TYPE_AUDIO) {
            // Audio is always a whole notification; a command still waiting for bytes
            // will not get them now, so take it as it is.
            if (cmdBuf.isNotEmpty()) { command(cmdBuf); cmdBuf = ByteArray(0) }
            audio(b); return
        }
        cmdBuf += b
        while (cmdBuf.size >= 3) {
            val cmd = cmdBuf[1].toInt() and 0xFF
            val used = when (cmd) {
                CMD_REC_START -> jsonEnd(cmdBuf, 3).let { if (it == -2) cmdBuf.size else maxOf(it, 0) }
                CMD_REC_PAUSE, CMD_REC_RESUME -> if (cmdBuf.size >= 4) 4 else 0
                CMD_REC_STOP -> if (cmdBuf.size >= 5) 5 else 0
                else -> cmdBuf.size
            }
            if (used == 0) return
            command(cmdBuf.copyOfRange(0, used))
            cmdBuf = cmdBuf.copyOfRange(used, cmdBuf.size)
        }
    }

    private fun command(f: ByteArray) {
        val cmd = f[1].toInt() and 0xFF
        val data = if (f.size > 3) f.copyOfRange(3, f.size) else ByteArray(0)
        when (cmd) {
            CMD_REC_START -> {
                val text = String(data, Charsets.UTF_8)
                val j = try { JSONObject(text) } catch (e: Exception) { null }
                val err = j?.optString("RecordStartErr").orEmpty()
                val file = j?.optString("file").orEmpty()
                when {
                    err.isNotEmpty() -> {
                        // On the T150, MemoryFull with plenty of space free means the card wasn't
                        // handed back properly after WiFi was opened; only a restart fixes it.
                        val hint = when (err) {
                            "MemoryErr" -> "the recorder can't read its card. Restart it; if that doesn't help, check the card."
                            "MemoryFull" -> "the recorder says its card is full or unavailable. Restart it (hold the power button off, then on)."
                            else -> "the recorder refused ($err)."
                        }
                        log("!! recording did not start: $err")
                        onState(RecUi(lastMessage = "Couldn't start recording: $hint"))
                    }
                    file.isNotEmpty() -> {
                        if (out != null) finish(devCrc = null, interrupted = "a new recording started")
                        open(file, midway = false)
                        log("● recording started: $file — live audio is being saved")
                    }
                    else -> log("recording started (reply: ${text.ifEmpty { "no JSON" }})")
                }
            }
            CMD_REC_PAUSE -> if (data.firstOrNull()?.toInt() == 1) {
                log("recording paused"); paused = true; emit()
            } else log("!! pause refused (not recording?)")
            CMD_REC_RESUME -> if (data.firstOrNull()?.toInt() == 1) {
                log("recording resumed"); paused = false; emit()
            } else log("!! resume refused (not recording?)")
            CMD_REC_STOP -> {
                val dev = if (data.size >= 2) (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8) else null
                if (out == null) log("■ recording stopped (no live audio was captured on this connection)")
                else finish(devCrc = dev, interrupted = null)
            }
        }
    }

    private fun audio(b: ByteArray) {
        if (b.size < 5) return
        if (out == null) {
            // Connected after the recording began: there is no 0x14 to name it.
            open("LIVE-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".opus", midway = true)
            log("● live audio arriving for a recording already in progress — capturing from here " +
                "(bulk sync will fetch the full file later)")
        }
        val index = ((b[3].toInt() and 0xFF) shl 8) or (b[4].toInt() and 0xFF)   // high byte first (seen on T150)
        if (frameNo < 4) log("   live frame #$frameNo: header %02X %02X %02X %02X %02X, %d audio bytes"
            .format(b[0], b[1], b[2], b[3], b[4], b.size - 5))
        frameNo++
        if (expect >= 0 && index != expect) gaps++
        expect = (index + 1) and 0xFFFF
        out!!.write(b, 5, b.size - 5)
        bytes += b.size - 5
        crc = WifiTransfer.crc16(b, 5, b.size - 5, crc)

        val now = System.currentTimeMillis()
        if (now - lastState >= STATE_EVERY_MS) { lastState = now; emit() }
        if (now - lastLog >= LOG_EVERY_MS) {
            lastLog = now
            out!!.flush()
            log("   live: ${clock(bytes)} recorded, ${bytes / 1024} KB")
        }
    }

    private fun open(file: String, midway: Boolean) {
        dir.mkdirs()
        name = file; joinedMidway = midway
        bytes = 0; crc = 0xFFFF; expect = -1; gaps = 0; frameNo = 0
        lastLog = System.currentTimeMillis(); lastState = 0
        part = File(dir, "$file.live.part")
        out = BufferedOutputStream(FileOutputStream(part!!), 64 * 1024)
        recording = true; paused = false
        emit()
    }

    private fun emit() = onState(
        RecUi(
            phase = if (paused) RecPhase.PAUSED else RecPhase.RECORDING,
            seconds = bytes / BYTES_PER_SEC, file = name, joinedMidway = joinedMidway,
        )
    )

    private fun finish(devCrc: Int?, interrupted: String?) {
        try { out?.close() } catch (_: Exception) {}
        out = null
        recording = false; paused = false
        val p = part ?: run { onState(RecUi()); return }
        part = null

        val base = name.removeSuffix(".opus")
        val crcOk = devCrc != null && devCrc == crc
        // The device's CRC covers the whole file, so a match proves the copy is complete.
        // (The frame index isn't a simple +1 counter on this firmware, so gaps alone mean little.)
        val complete = interrupted == null && !joinedMidway && crcOk
        val finalName = when {
            complete -> name                               // what bulk sync will look for
            joinedMidway -> "$base-partial.opus"
            else -> "$base.live-partial.opus"              // leaves `name` for bulk sync
        }
        val dest = File(dir, finalName)
        if (complete || !dest.exists()) { dest.delete(); p.renameTo(dest) }

        val crcNote = when {
            devCrc == null -> "no CRC"
            crcOk -> "CRC ✓"
            else -> "CRC device=0x%04X ours=0x%04X MISMATCH".format(devCrc, crc)
        }
        val why = listOfNotNull(
            interrupted, if (joinedMidway) "joined mid-recording" else null,
            if (gaps > 0 && !crcOk) "$gaps gap(s)" else null,
        ).joinToString(", ")
        onState(RecUi(lastMessage = if (complete) "Saved ${clock(bytes)} recording to this phone"
            else "Saved ${clock(bytes)} — incomplete, sync to get the full recording"))
        if (complete) {
            log("■ recording saved: $finalName — ${clock(bytes)}, ${bytes / 1024} KB, $crcNote")
        } else {
            log("■ partial live copy saved as $finalName — ${clock(bytes)}, ${bytes / 1024} KB, " +
                "$crcNote${if (why.isNotEmpty()) " ($why)" else ""}. Run bulk sync to fetch the complete file.")
        }
    }

    /** Index just past a balanced JSON object at [start]; -1 if incomplete, -2 if not JSON. */
    private fun jsonEnd(b: ByteArray, start: Int): Int {
        if (start >= b.size) return -1
        if (b[start] != '{'.code.toByte()) return -2
        var depth = 0; var inStr = false; var esc = false
        for (i in start until b.size) {
            val c = b[i].toInt().toChar()
            when {
                esc -> esc = false
                inStr && c == '\\' -> esc = true
                c == '"' -> inStr = !inStr
                inStr -> {}
                c == '{' -> depth++
                c == '}' -> { depth--; if (depth == 0) return i + 1 }
            }
        }
        return -1
    }
}
