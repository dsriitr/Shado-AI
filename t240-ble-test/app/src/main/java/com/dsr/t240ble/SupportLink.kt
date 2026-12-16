package com.dsr.t240ble

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue

data class SupportUi(
    val on: Boolean = false,
    val address: String = "",
    val status: String = "",
    val sent: Long = 0,
)

/**
 * Live support: while switched on in Diagnostics, streams every log line to a small
 * server on the developer's computer on the same WiFi, and runs the commands it sends
 * back (from a fixed list). Turns itself off after an hour. No audio is ever sent.
 */
object SupportLink {
    private const val POLL_MS = 1_500L
    private const val MAX_ON_MS = 60 * 60 * 1000L
    private const val MAX_QUEUE = 5_000

    private val pending = ConcurrentLinkedQueue<String>()
    @Volatile private var running = false

    private fun set(f: (SupportUi) -> SupportUi) = T150.updateUi { it.copy(support = f(it.support)) }

    /** Called for every log line. */
    fun onLog(line: String) {
        if (!running) return
        pending.add(line)
        while (pending.size > MAX_QUEUE) pending.poll()
    }

    fun start(addressInput: String) {
        val address = addressInput.trim().removePrefix("http://").trimEnd('/')
        if (address.isEmpty() || running) return
        T150.prefs.supportAddress = address
        running = true
        T150.ui.value.log.takeLast(200).forEach { pending.add(it) }   // context for the helper
        set { SupportUi(on = true, address = address, status = "Connecting…") }
        T150.log("live support ON → $address")
        Thread({ loop(address) }, "support").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!running) return
        running = false
        T150.log("live support OFF")
    }

    private fun loop(address: String) {
        val started = System.currentTimeMillis()
        var sent = 0L
        var failures = 0
        while (running) {
            if (System.currentTimeMillis() - started > MAX_ON_MS) { T150.log("live support timed out after an hour"); break }
            val batch = ArrayList<String>()
            while (batch.size < 500) batch.add(pending.poll() ?: break)
            try {
                val c = (URL("http://$address/sync").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; doOutput = true
                    connectTimeout = 4_000; readTimeout = 6_000
                    setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                }
                c.outputStream.use { it.write(batch.joinToString("\n").toByteArray()) }
                val reply = c.inputStream.bufferedReader().readText()
                sent += batch.size
                set { it.copy(status = "Live — connected", sent = sent) }
                reply.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { run(it) }
            } catch (e: Exception) {
                batch.forEach { pending.add(it) }   // retry later
                val why = (e.message ?: e.javaClass.simpleName).take(120)
                if (failures++ % 10 == 0) android.util.Log.w("SupportLink", "can't reach $address", e)
                set { it.copy(status = "Can't reach $address: $why") }
            }
            try { Thread.sleep(POLL_MS) } catch (_: InterruptedException) {}
        }
        running = false
        pending.clear()
        set { it.copy(on = false, status = "Off") }
    }

    /** Sends one recording file from this phone to the support computer. */
    private fun upload(name: String) {
        val address = T150.ui.value.support.address
        val f = java.io.File(T150.recordingsDir, name)
        if (name.isEmpty() || name.contains('/') || !f.isFile) { T150.log("!! upload: no file \"$name\" on this phone"); return }
        Thread({
            try {
                val c = (URL("http://$address/upload?name=" + java.net.URLEncoder.encode(name, "UTF-8"))
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; doOutput = true; setFixedLengthStreamingMode(f.length())
                    connectTimeout = 5_000; readTimeout = 60_000
                    setRequestProperty("Content-Type", "application/octet-stream")
                }
                f.inputStream().use { inp -> c.outputStream.use { inp.copyTo(it) } }
                T150.log("uploaded $name (${f.length()} B): HTTP ${c.responseCode}")
            } catch (e: Exception) { T150.log("!! upload of $name failed: $e") }
        }, "upload").start()
    }

    /** The only things a support session can make the app do. */
    private fun run(cmd: String) {
        T150.log("support command: $cmd")
        val verb = cmd.substringBefore(' ').lowercase()
        val arg = cmd.substringAfter(' ', "").trim()
        when (verb) {
            "status" -> T150.log(T150.summary())
            "battery" -> T150.readBattery()
            "sync" -> T150.startSync()
            "pull" -> T150.startSync(only = arg)
            "upload" -> upload(arg)
            "stopsync" -> T150.stopSync()
            "rec" -> T150.startRecording()
            "stoprec" -> T150.stopRecording()
            "pause" -> T150.pauseRecording()
            "resume" -> T150.resumeRecording()
            "retry" -> T150.retry()
            "raw" -> T150.sendRaw(arg)
            "usb" -> T150.enableUsbDisk()
            "hotspot" -> T150.wifiPull(hotspotOnly = true)
            "wifipull" -> T150.wifiPull(hotspotOnly = false)
            "wifisocket" -> T150.wifiSocketManual()
            "wifistop" -> T150.wifiAbort()
            "recordings" -> T150.ui.value.recordings.forEach {
                T150.log("  ${it.file.name}  ${it.bytes} B  ${it.seconds}s${if (it.partial) "  PARTIAL" else ""}")
            }
            else -> T150.log("!! unknown support command \"$verb\"")
        }
    }
}
