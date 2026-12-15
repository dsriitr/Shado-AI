package com.dsr.t240ble

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Experimental WiFi pull (protocol doc 三、3): join the recorder's hotspot, open the TCP
 * socket, list files and download them. Runs on its own thread; reachable from
 * Diagnostics only until the recorder's hotspot actually broadcasts.
 */
class WifiSession(
    private val ctx: Context,
    private val dir: File,
    private val ssid: String,
    private val pass: String,
    private val manual: Boolean,
    private val log: (String) -> Unit,
    private val onFinish: () -> Unit,
) {
    companion object {
        const val MAX_RESUMES = 3
        const val LIST_RETRIES = 5
        const val LIST_RETRY_MS = 3_000L
        const val SETTLE_MS = 6_000L
    }

    @Volatile private var w: WifiTransfer? = null

    fun start(settleFirst: Boolean) = Thread {
        if (settleFirst) {
            log("waiting ${SETTLE_MS / 1000} s for the hotspot to start broadcasting…")
            try { Thread.sleep(SETTLE_MS) } catch (_: InterruptedException) {}
        }
        run()
    }.apply { isDaemon = true }.start()

    fun abort() {
        val t = w ?: return
        Thread {
            try { if (t.running) t.sendFrame(WifiTransfer.CMD_WIFI_CLOSE) } catch (_: Exception) {}
            t.close()
        }.start()
    }

    private fun run() {
        val t = WifiTransfer(ctx) { m -> log(m) }
        t.expectedSsid = ssid
        w = t
        try {
            val ok = if (manual) t.connectViaCurrentWifi() else t.joinAndConnect(ssid, pass)
            if (!ok) return

            t.sendFrame(WifiTransfer.CMD_SYNC_MODE, byteArrayOf(0x01))
            if (t.await(WifiTransfer.CMD_SYNC_MODE) == null) { log("!! no ack for sync mode ON"); return }

            var listJson: String? = null
            for (attempt in 1..LIST_RETRIES) {
                t.sendFrame(WifiTransfer.CMD_FILE_LIST)
                val frame = t.await(WifiTransfer.CMD_FILE_LIST)
                if (frame == null) { log("!! no file list came back"); return }
                val body = String(frame.data, Charsets.UTF_8)
                if (!body.contains("MemoryBusy")) { listJson = body; break }
                log("recorder is scanning its card — asking again in ${LIST_RETRY_MS / 1000}s")
                Thread.sleep(LIST_RETRY_MS)
            }
            if (listJson == null) { log("!! recorder stayed busy — giving up"); return }
            val files = parseFileList(listJson).filter { !File(dir, it).exists() }
            log("${files.size} recording(s) to pull over WiFi")
            dir.mkdirs()
            for ((i, name) in files.withIndex()) pullOne(t, name, i + 1, files.size)

            t.sendFrame(WifiTransfer.CMD_SYNC_MODE, byteArrayOf(0x00))
            t.await(WifiTransfer.CMD_SYNC_MODE)
            t.sendFrame(WifiTransfer.CMD_WIFI_CLOSE)
            Thread.sleep(800)
        } catch (e: Exception) {
            log("!! WiFi session error: $e")
        } finally {
            t.close(); w = null
            log("== WiFi session ended ==")
            onFinish()
        }
    }

    private fun pullOne(t: WifiTransfer, name: String, idx: Int, total: Int) {
        log("[$idx/$total] requesting \"$name\" over WiFi")
        t.sendFrame(WifiTransfer.CMD_FILE_SYNC, name.toByteArray(Charsets.US_ASCII))
        val part = File(dir, "$name.part")
        var bytes = 0L; var crc = 0xFFFF; var done = false; var ok = false
        var lastSeq = -1; var lastFrameCrc = 0; var resumes = 0
        val startedAt = System.currentTimeMillis()
        FileOutputStream(part).use { fos ->
            while (!done) {
                val f = t.readFrame()
                if (f == null) {
                    // The recorder restarts its AP when a transfer fails (doc 三、3.6):
                    // rejoin and resume from the last whole frame.
                    if (lastSeq < 0 || resumes >= MAX_RESUMES) { log("[$idx/$total] !! stream ended early"); break }
                    resumes++
                    log("[$idx/$total] stream dropped after ${bytes / 1024} KB — resume $resumes/$MAX_RESUMES")
                    if (!t.reconnect()) { log("   !! could not get back onto the hotspot"); break }
                    val ask = JSONObject().put("file", name).put("index", lastSeq).put("crc", lastFrameCrc)
                    t.sendFrame(WifiTransfer.CMD_RESUME, ask.toString().toByteArray(Charsets.UTF_8))
                    val ack = t.await(WifiTransfer.CMD_RESUME)
                    if (ack == null || ack.data.isEmpty() || (ack.data[0].toInt() and 0xFF) != 0x01) {
                        log("   !! recorder refused the resume point"); break
                    }
                    continue
                }
                when (f.cmd) {
                    WifiTransfer.CMD_FILE_SYNC -> {
                        if (f.data.isNotEmpty() && f.data[0] == '{'.code.toByte()) {
                            log("[$idx/$total] !! recorder busy: " + String(f.data, Charsets.UTF_8)); done = true
                        } else if (WifiTransfer.crc16(f.data) != f.crc) {
                            log("[$idx/$total] !! frame ${f.seq} failed its CRC — abandoning this file"); done = true
                        } else {
                            fos.write(f.data); bytes += f.data.size
                            crc = WifiTransfer.crc16(f.data, 0, f.data.size, crc)
                            lastSeq = f.seq; lastFrameCrc = f.crc
                        }
                    }
                    WifiTransfer.CMD_FILE_DONE -> {
                        val devCrc = if (f.data.size >= 2)
                            (f.data[0].toInt() and 0xFF) or ((f.data[1].toInt() and 0xFF) shl 8) else -1
                        val secs = (System.currentTimeMillis() - startedAt) / 1000.0
                        ok = devCrc == crc
                        log("[$idx/$total] \"$name\" ${bytes / 1024} KB in %.1fs, CRC %s"
                            .format(secs, if (ok) "✓" else "MISMATCH"))
                        done = true
                    }
                    WifiTransfer.CMD_HEARTBEAT -> {}
                    else -> {}
                }
            }
        }
        if (ok) { File(dir, name).delete(); part.renameTo(File(dir, name)) }
    }

    private fun parseFileList(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("AudioFileArray")
        if (arr == null) emptyList()
        else (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.optString("file")?.ifEmpty { null }
        }.filter { it.endsWith(".opus", ignoreCase = true) }
    } catch (e: Exception) { log("!! could not parse the file list: $e"); emptyList() }
}
