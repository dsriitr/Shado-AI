package com.dsr.t240ble

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * BLE local audio sync (protocol doc 三、2), run on its own thread.
 *
 *   0x0B           close WiFi (the doc requires WiFi off for BLE sync)
 *   0x74 01        enter sync mode — device echoes it and disables its buttons
 *   0x1B           file list: {"FileNum":N} then N file JSONs, one per frame
 *   0x1C <name>    pull one file: device streams `02 | 1C 00 | index(2) | audio(<=320)`
 *   0x1D crcL crcH device signals end of file with a CRC of the whole file
 *   0x74 00        leave sync mode
 *
 * While a sync runs, MainActivity hands every notification straight to [onData] from the
 * binder thread instead of posting it to the UI (and hex-logging it), which at tens of
 * notifications a second would swamp the app.
 */
class BleSync(
    private val dir: File,
    private val send: (ByteArray, String) -> Unit,
    private val log: (String) -> Unit,
    private val onFinish: () -> Unit,
    private val progress: (SyncUi) -> Unit = {},
    /** Pull just this file (any type, even if already here) instead of all new recordings. */
    private val only: String? = null,
) {
    companion object {
        const val CMD_WIFI_CLOSE = 0x0B
        const val CMD_FILE_LIST = 0x1B
        const val CMD_FILE_SYNC = 0x1C
        const val CMD_FILE_DONE = 0x1D
        const val CMD_SYNC_MODE = 0x74

        const val TYPE_AUDIO: Byte = 0x02
        const val REPLY_MS = 5_000L        // ordinary command replies
        const val LIST_ITEM_MS = 8_000L    // gap allowed between file-list JSONs
        const val STALL_MS = 15_000L       // no audio for this long = transfer stalled
        const val BUSY_RETRIES = 5
        const val BUSY_WAIT_MS = 3_000L
        const val PROGRESS_MS = 1_000L

        private val STOP = ByteArray(0)
    }

    private sealed class Ev {
        class Cmd(val cmd: Int, val data: ByteArray) : Ev()
        class Audio(val cmd: Int, val index: Int, val data: ByteArray) : Ev()
    }

    class Entry(val name: String, val size: Long, val durationMs: Long)

    private val q = LinkedBlockingQueue<ByteArray>()
    private val events = ArrayDeque<Ev>()
    private var cmdBuf = ByteArray(0)
    private var strayAudio = 0

    @Volatile var running = true
        private set
    @Volatile private var linkUp = true

    // progress across the whole run
    private var fileIdx = 0
    private var fileCnt = 0
    private var baseBytes = 0L
    private var allBytes = 0L
    private var runStart = 0L
    private var error: String? = null

    private fun report(stage: SyncStage, name: String? = null, current: Long = 0) {
        val secs = (System.currentTimeMillis() - runStart) / 1000.0
        val done = baseBytes + current
        progress(SyncUi(
            running = true, stage = stage, fileIndex = fileIdx, fileCount = fileCnt, fileName = name,
            bytes = done, totalBytes = allBytes, kbPerSec = if (secs > 0.5) done / 1024.0 / secs else 0.0,
        ))
    }

    fun start() = Thread(::run, "ble-sync").start()

    /** Called from the BLE binder thread for every notification while the sync is active. */
    fun onData(b: ByteArray) { if (running) q.offer(b) }

    /** User pressed Stop: leave sync mode cleanly. */
    fun stop() {
        if (!running) return
        log("stopping sync…")
        running = false; q.offer(STOP)
    }

    /** The BLE link went away; nothing more can be sent. */
    fun linkLost() {
        if (!running) return
        log("!! BLE link lost during sync")
        linkUp = false; running = false; q.offer(STOP)
    }

    private fun frame(cmd: Int, data: ByteArray = ByteArray(0)) =
        byteArrayOf(0x01, cmd.toByte(), 0x00) + data

    // ------------------------------------------------------------------ main flow

    private fun run() {
        val t0 = System.currentTimeMillis()
        runStart = t0
        report(SyncStage.PREPARING)
        var pulled = 0; var skipped = 0; var failed = 0; var totalBytes = 0L
        try {
            log("== BLE sync: saving into ${dir.absolutePath} ==")
            dir.mkdirs()

            send(frame(CMD_WIFI_CLOSE), "close WiFi (required for BLE sync)")
            awaitCmd(CMD_WIFI_CLOSE, REPLY_MS)   // harmless if WiFi was already off

            send(frame(CMD_SYNC_MODE, byteArrayOf(0x01)), "sync mode ON")
            if (awaitCmd(CMD_SYNC_MODE, REPLY_MS) == null) {
                if (running) log("!! device did not acknowledge sync mode"); return
            }

            report(SyncStage.LISTING)
            val list = fetchList() ?: run { if (running) error = "The recorder did not send its file list"; return }
            val opus = list.filter { it.name.endsWith(".opus", ignoreCase = true) }
            val other = list.size - opus.size
            val needBytes = opus.sumOf { it.size }
            log("${list.size} file(s) on device: ${opus.size} opus " +
                "(${needBytes / 1024} KB)" + if (other > 0) ", $other other (not pulled)" else "")

            if (only != null) log("file names on the recorder: " + list.joinToString { "${it.name} (${it.size} B)" })
            val toPull = if (only != null) list.filter { it.name.equals(only, ignoreCase = true) }
                .also { if (it.isEmpty()) log("!! \"$only\" is not on the recorder") }
            else opus.filter { e ->
                val out = File(dir, e.name)
                !(out.exists() && out.length() == e.size)
            }
            skipped = if (only != null) 0 else opus.size - toPull.size
            if (skipped > 0) log("$skipped already on this phone — skipping those")
            fileCnt = toPull.size; allBytes = toPull.sumOf { it.size }; baseBytes = 0
            for ((i, e) in toPull.withIndex()) {
                if (!running) break
                fileIdx = i + 1
                val tag = "[${i + 1}/${toPull.size}]"
                report(SyncStage.DOWNLOADING, e.name)
                val got = pullFile(e, tag)
                if (got >= 0) { pulled++; totalBytes += got } else failed++
                baseBytes += e.size
            }
            if (running) report(SyncStage.FINISHING)
        } catch (e: Exception) {
            log("!! sync error: $e")
        } finally {
            if (linkUp) send(frame(CMD_SYNC_MODE, byteArrayOf(0x00)), "sync mode OFF")
            val secs = (System.currentTimeMillis() - t0) / 1000.0
            val rate = if (secs > 0) totalBytes / 1024.0 / secs else 0.0
            log("== BLE sync finished: $pulled pulled, $skipped already had, $failed failed — " +
                "%d KB in %.0fs (%.1f KB/s overall) ==".format(totalBytes / 1024, secs, rate))
            if (strayAudio > 0) log("   (ignored $strayAudio audio frames that were not part of a file pull)")
            val stopped = !running
            running = false
            val summary = when {
                error != null -> null
                pulled == 0 && failed == 0 -> "Everything was already on this phone"
                failed == 0 -> "$pulled new recording${if (pulled == 1) "" else "s"} synced"
                else -> "$pulled synced, $failed failed"
            }
            progress(SyncUi(
                running = false,
                lastSummary = if (stopped && error == null && !linkUp) null else summary,
                error = error ?: if (!linkUp) "Connection to the recorder was lost" else null,
            ))
            onFinish()
        }
    }

    private fun fetchList(): List<Entry>? {
        for (attempt in 1..BUSY_RETRIES) {
            if (!running) return null
            send(frame(CMD_FILE_LIST), "file list")
            val first = awaitCmd(CMD_FILE_LIST, REPLY_MS * 2)
            if (first == null) { if (running) log("!! no reply to the file-list request"); return null }
            val head = JSONObject(String(first, Charsets.UTF_8))
            if (head.optString("AudioFileList") == "MemoryBusy") {
                log("device is scanning its card — waiting ${BUSY_WAIT_MS / 1000}s (attempt $attempt)")
                Thread.sleep(BUSY_WAIT_MS); continue
            }
            val n = head.optInt("FileNum", -1)
            if (n < 0) { log("!! expected FileNum, got: $head"); return null }
            log("device reports $n file(s); reading the list…")

            val out = ArrayList<Entry>(n)
            while (out.size < n && running) {
                val d = awaitCmd(CMD_FILE_LIST, LIST_ITEM_MS) ?: break
                val j = JSONObject(String(d, Charsets.UTF_8))
                val name = j.optString("file")
                if (name.isEmpty()) { log("   (list entry without a file name: $j)"); continue }
                out.add(Entry(name, j.optLong("size"), j.optLong("duration_ms")))
            }
            if (out.size < n) log("!! only received ${out.size} of $n list entries — continuing with those")
            return out
        }
        log("!! device stayed busy scanning its card — try again in a minute")
        return null
    }

    /** Pulls one file. Returns bytes received on success, -1 on failure. */
    private fun pullFile(e: Entry, tag: String): Long {
        val part = File(dir, e.name + ".part")
        for (attempt in 1..BUSY_RETRIES) {
            if (!running) return -1
            log("$tag ${e.name} — ${e.size / 1024} KB, ${e.durationMs / 1000}s of audio")
            send(frame(CMD_FILE_SYNC, e.name.toByteArray(Charsets.US_ASCII)), "pull ${e.name}")

            var bytes = 0L; var crc = 0xFFFF; var frames = 0
            var expect = -1; var gaps = 0
            var busy = false; var devCrc = -1
            val started = System.currentTimeMillis(); var lastReport = started

            BufferedOutputStream(FileOutputStream(part), 64 * 1024).use { fos ->
                while (true) {
                    val ev = nextEvent(STALL_MS)
                    if (ev == null) {
                        if (running) log("$tag !! stalled — no data for ${STALL_MS / 1000}s after ${bytes / 1024} KB")
                        return -1
                    }
                    if (ev is Ev.Audio) {
                        if (ev.cmd != CMD_FILE_SYNC) { strayAudio++; continue }
                        if (frames < 2) log("$tag   frame #$frames: index=${ev.index}, ${ev.data.size} bytes")
                        if (expect >= 0 && ev.index != expect) gaps++
                        expect = (ev.index + 1) and 0xFFFF
                        fos.write(ev.data); bytes += ev.data.size; frames++
                        crc = WifiTransfer.crc16(ev.data, 0, ev.data.size, crc)
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= PROGRESS_MS) {
                            lastReport = now
                            report(SyncStage.DOWNLOADING, e.name, bytes)
                            val kbs = bytes / 1024.0 / ((now - started) / 1000.0)
                            val pct = if (e.size > 0) bytes * 100 / e.size else 0
                            log("$tag   ${bytes / 1024} / ${e.size / 1024} KB ($pct%%), %.1f KB/s".format(kbs))
                        }
                        continue
                    }
                    ev as Ev.Cmd
                    when (ev.cmd) {
                        CMD_FILE_DONE -> {
                            if (ev.data.size >= 2)
                                devCrc = (ev.data[0].toInt() and 0xFF) or ((ev.data[1].toInt() and 0xFF) shl 8)
                            break
                        }
                        CMD_FILE_SYNC -> {   // only JSON comes back on this cmd: the busy flag
                            log("$tag device busy: ${String(ev.data, Charsets.UTF_8)}")
                            busy = true; break
                        }
                        else -> log("$tag   (ignoring cmd 0x%02X during pull)".format(ev.cmd))
                    }
                }
            }

            if (busy) { Thread.sleep(BUSY_WAIT_MS); continue }

            val secs = (System.currentTimeMillis() - started) / 1000.0
            val kbs = if (secs > 0) bytes / 1024.0 / secs else 0.0
            val crcNote = when {
                devCrc < 0 -> "no CRC from device"
                devCrc == crc -> "CRC ✓"
                else -> "CRC device=0x%04X ours=0x%04X MISMATCH".format(devCrc, crc)
            }
            val gapNote = if (gaps > 0) ", $gaps index gap(s)" else ""
            if (bytes != e.size) {
                log("$tag !! got $bytes bytes, expected ${e.size} — kept as ${part.name}$gapNote, $crcNote")
                return -1
            }
            val out = File(dir, e.name)
            out.delete()
            if (!part.renameTo(out)) { log("$tag !! could not rename ${part.name}"); return -1 }
            log("$tag ✓ ${e.name}: ${bytes / 1024} KB in %.1fs, %.1f KB/s, $crcNote$gapNote".format(secs, kbs))
            return bytes
        }
        log("$tag !! device stayed busy — skipping ${e.name}")
        return -1
    }

    // ------------------------------------------------------------------ parsing

    private fun awaitCmd(cmd: Int, timeoutMs: Long): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            val ev = nextEvent(left) ?: return null
            if (ev is Ev.Cmd) {
                if (ev.cmd == cmd) return ev.data
                log("   (waiting for 0x%02X, got 0x%02X: %s)".format(cmd, ev.cmd, String(ev.data, Charsets.UTF_8)))
            } else strayAudio++
        }
    }

    private fun nextEvent(timeoutMs: Long): Ev? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running) {
            events.pollFirst()?.let { return it }
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            val b = q.poll(left, TimeUnit.MILLISECONDS) ?: return null
            if (b === STOP) return null
            ingest(b)
        }
        return null
    }

    private fun ingest(b: ByteArray) {
        if (b.isEmpty()) return
        // Audio: one frame per notification, no length field (doc 一、2).
        if (cmdBuf.isEmpty() && b[0] == TYPE_AUDIO) {
            if (b.size < 5) { log("   (short audio notification, ${b.size} bytes)"); return }
            val cmd = (b[1].toInt() and 0xFF) or ((b[2].toInt() and 0xFF) shl 8)
            val index = ((b[3].toInt() and 0xFF) shl 8) or (b[4].toInt() and 0xFF)   // high byte first
            events.add(Ev.Audio(cmd, index, b.copyOfRange(5, b.size)))
            return
        }
        cmdBuf += b
        while (cmdBuf.size >= 3) {
            if (cmdBuf[0] != 0x01.toByte()) {
                log("   (unexpected byte 0x%02X — dropping %d bytes)".format(cmdBuf[0], cmdBuf.size))
                cmdBuf = ByteArray(0); return
            }
            val cmd = cmdBuf[1].toInt() and 0xFF
            val used = when (cmd) {
                CMD_WIFI_CLOSE -> 3
                CMD_SYNC_MODE -> if (cmdBuf.size >= 4) 4 else 0
                CMD_FILE_DONE -> if (cmdBuf.size >= 5) 5 else 0
                CMD_FILE_LIST, CMD_FILE_SYNC -> when (val end = jsonEnd(cmdBuf, 3)) {
                    -1 -> 0                // JSON not complete yet
                    -2 -> cmdBuf.size      // not JSON: take what is there
                    else -> end
                }
                else -> cmdBuf.size        // no length field: consume the rest
            }
            if (used == 0) return
            events.add(Ev.Cmd(cmd, cmdBuf.copyOfRange(3, used)))
            cmdBuf = cmdBuf.copyOfRange(used, cmdBuf.size)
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
