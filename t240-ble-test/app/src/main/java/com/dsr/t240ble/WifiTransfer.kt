package com.dsr.t240ble

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WiFi side of the Shengmai "Record Card" protocol — used to pull recordings off
 * the device far faster than BLE can.
 *
 * The device runs an AP (SSID from the bind JSON, password = first 8 chars of the
 * device UUID) and a TCP server on 192.168.1.1:32769. Everything on that socket is
 * wrapped in the vendor's framing (protocol doc ch.1 §3):
 *
 *   "MeChoWifiStart" (14B) | cmdL | cmdH | seqL | seqH | len (4B LE) | crcL | crcH
 *                          | data (len bytes, <= 40KB) | "MeChoWifiEnd" (12B)
 *
 * Per the doc, app->device frames may leave seq and CRC zero; device->app frames
 * fill every field, so the CRC on file data is worth checking.
 */
class WifiTransfer(private val ctx: Context, private val log: (String) -> Unit) {

    companion object {
        val HEAD = "MeChoWifiStart".toByteArray(Charsets.US_ASCII)   // 14 bytes
        val TAIL = "MeChoWifiEnd".toByteArray(Charsets.US_ASCII)     // 12 bytes
        const val PREFIX = 24          // head(14) + cmd(2) + seq(2) + len(4) + crc(2)
        const val IP = "192.168.1.1"
        const val PORT = 32769
        const val MAX_DATA = 64 * 1024 // doc caps a frame at 40KB; allow headroom

        const val CMD_WIFI_CLOSE = 0x0B
        const val CMD_FILE_LIST = 0x1B
        const val CMD_FILE_SYNC = 0x1C
        const val CMD_FILE_DONE = 0x1D
        const val CMD_SYNC_MODE = 0x74
        const val CMD_RESUME = 0x78
        const val CMD_HEARTBEAT = 0xFF

        /**
         * crc16_compute() transcribed from the protocol doc (Nordic CRC-16/CCITT).
         * Every step is masked to 16 bits to match the C u16 arithmetic.
         */
        fun crc16(data: ByteArray, off: Int = 0, len: Int = data.size - off, seed: Int = 0xFFFF): Int {
            var crc = seed and 0xFFFF
            for (i in off until off + len) {
                crc = ((crc ushr 8) and 0xFF) or ((crc shl 8) and 0xFFFF)
                crc = (crc xor (data[i].toInt() and 0xFF)) and 0xFFFF
                crc = (crc xor ((crc and 0xFF) ushr 4)) and 0xFFFF
                crc = (crc xor ((crc shl 12) and 0xFFFF)) and 0xFFFF
                crc = (crc xor (((crc and 0xFF) shl 5) and 0xFFFF)) and 0xFFFF
            }
            return crc and 0xFFFF
        }
    }

    class Frame(val cmd: Int, val seq: Int, val crc: Int, val data: ByteArray)

    private var cm: ConnectivityManager? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private var heartbeat: Thread? = null
    private val writeLock = Object()

    @Volatile var running = false
        private set

    // ------------------------------------------------------------------ connect

    /** Joins the device AP (Android 10+ shows a system prompt) and opens the socket. */
    fun joinAndConnect(ssid: String, pass: String, timeoutMs: Long = 30_000): Boolean {
        lastSsid = ssid; lastPass = pass; lastManual = false
        val mgr = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm = mgr
        var net: Network? = null

        if (Build.VERSION.SDK_INT >= 29) {
            log("joining WiFi \"$ssid\" — APPROVE THE POPUP on your phone")
            val latch = CountDownLatch(1)
            val spec = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(pass)
                .build()
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) { net = n; latch.countDown() }
                override fun onUnavailable() { log("!! system reported the network unavailable"); latch.countDown() }
            }
            netCallback = cb
            try {
                mgr.requestNetwork(req, cb)
            } catch (e: Exception) {
                log("!! requestNetwork failed: $e"); return false
            }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)

            // Some units do not broadcast the SSID; retry once treating it as hidden.
            if (net == null) {
                log("first join attempt failed — retrying as a hidden SSID")
                try { mgr.unregisterNetworkCallback(cb) } catch (_: Exception) {}
                val latch2 = CountDownLatch(1)
                val spec2 = WifiNetworkSpecifier.Builder()
                    .setSsid(ssid)
                    .setWpa2Passphrase(pass)
                    .setIsHiddenSsid(true)
                    .build()
                val req2 = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(spec2)
                    .build()
                val cb2 = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) { net = n; latch2.countDown() }
                    override fun onUnavailable() { latch2.countDown() }
                }
                netCallback = cb2
                try { mgr.requestNetwork(req2, cb2) } catch (e: Exception) { log("!! retry failed: $e") }
                latch2.await(timeoutMs, TimeUnit.MILLISECONDS)
            }

            if (net == null) {
                log("!! could not join \"$ssid\"")
                log("   -> popup declined / never shown, AP not broadcasting, or password rejected")
                log("   -> FALLBACK: join it yourself in Settings > WiFi (password \"$pass\"),")
                log("      then press \"Socket Connect\" in the app")
                return false
            }
            log("joined \"$ssid\"")
        } else {
            // Pre-Android-10 has no per-app join API worth using here.
            net = mgr.activeNetwork
            log("Android < 10: join \"$ssid\" manually in Settings (password $pass), then retry")
        }

        return openSocket(net)
    }

    /** Opens the TCP socket, bound to [net] so traffic cannot leak to cellular. */
    private fun openSocket(net: Network?): Boolean = try {
        val s = net?.socketFactory?.createSocket() ?: Socket()
        s.connect(InetSocketAddress(IP, PORT), 15_000)
        s.tcpNoDelay = true
        s.soTimeout = 30_000
        socket = s
        input = BufferedInputStream(s.getInputStream(), 64 * 1024)
        output = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
        running = true
        startHeartbeat()
        log("socket connected to $IP:$PORT")
        true
    } catch (e: Exception) {
        log("!! socket connect failed: $e")
        log("   -> is the phone actually joined to the device hotspot?")
        false
    }

    /**
     * Manual fallback: the user joined the device AP themselves in Settings, so just
     * find the WiFi transport network and open the socket bound to it.
     */
    fun connectViaCurrentWifi(): Boolean {
        lastManual = true
        val mgr = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm = mgr
        @Suppress("DEPRECATION")
        val wifiNets = mgr.allNetworks.filter { n ->
            mgr.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        if (wifiNets.isEmpty()) {
            log("!! phone is not on any WiFi network — join the device hotspot in Settings first")
            return false
        }

        // 192.168.1.1 is also the commonest home-router address, so do not just grab the
        // first WiFi network: the device AP puts us on 192.168.1.x and has no internet.
        var chosen: Network? = null
        for (n in wifiNets) {
            val lp = mgr.getLinkProperties(n)
            val addrs = lp?.linkAddresses?.joinToString(", ") { it.address.hostAddress ?: "?" } ?: "?"
            val caps = mgr.getNetworkCapabilities(n)
            val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val onDeviceSubnet = lp?.linkAddresses?.any {
                it.address.hostAddress?.startsWith("192.168.1.") == true
            } == true
            log("   wifi network ${lp?.interfaceName ?: "?"}: [$addrs] internet=$validated")
            // the device AP: our address is on its subnet AND it offers no internet
            if (onDeviceSubnet && !validated && chosen == null) chosen = n
        }

        if (chosen == null) {
            log("!! none of the phone's WiFi networks looks like the device hotspot")
            log("   (expected an address on 192.168.1.x with no internet access)")
            log("   -> join \"$expectedSsid\" in Settings and make sure it says connected,")
            log("      then press Socket Connect again")
            log("   refusing to continue — 192.168.1.1 could be your home router")
            return false
        }
        log("using the WiFi network that looks like the device hotspot")
        return openSocket(chosen)
    }

    /** Only used to make the "join this one" hint specific. */
    var expectedSsid: String = "the device hotspot"

    // Remembered so a dropped transfer can get back onto the hotspot and resume (doc 三、3.6).
    private var lastSsid = ""
    private var lastPass = ""
    private var lastManual = false

    /**
     * Tears the socket (and network binding) down and dials the device again, the same way
     * the session was first established. Used when the device restarts its AP mid-transfer.
     */
    fun reconnect(): Boolean {
        running = false
        heartbeat?.interrupt(); heartbeat = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null; input = null; output = null
        netCallback?.let { cb -> try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) {} }
        netCallback = null
        log("re-joining the device hotspot to resume…")
        return if (lastManual) connectViaCurrentWifi() else joinAndConnect(lastSsid, lastPass)
    }

    /** The device reboots BLE if it goes 1 min without this; the doc asks for every 3 s. */
    private fun startHeartbeat() {
        heartbeat = Thread {
            while (running) {
                try { Thread.sleep(3_000) } catch (e: InterruptedException) { return@Thread }
                if (!running) return@Thread
                try { sendFrame(CMD_HEARTBEAT) } catch (e: Exception) {
                    log("!! heartbeat failed: $e"); return@Thread
                }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    // ------------------------------------------------------------------- frames

    fun sendFrame(cmd: Int, data: ByteArray = ByteArray(0), seq: Int = 0, crc: Int = 0) {
        val out = output ?: throw IllegalStateException("socket not open")
        val buf = ByteArray(PREFIX + data.size + TAIL.size)
        HEAD.copyInto(buf, 0)
        buf[14] = (cmd and 0xFF).toByte()
        buf[15] = ((cmd ushr 8) and 0xFF).toByte()
        buf[16] = (seq and 0xFF).toByte()
        buf[17] = ((seq ushr 8) and 0xFF).toByte()
        buf[18] = (data.size and 0xFF).toByte()
        buf[19] = ((data.size ushr 8) and 0xFF).toByte()
        buf[20] = ((data.size ushr 16) and 0xFF).toByte()
        buf[21] = ((data.size ushr 24) and 0xFF).toByte()
        buf[22] = (crc and 0xFF).toByte()
        buf[23] = ((crc ushr 8) and 0xFF).toByte()
        data.copyInto(buf, PREFIX)
        TAIL.copyInto(buf, PREFIX + data.size)
        synchronized(writeLock) { out.write(buf); out.flush() }
    }

    private fun readFully(buf: ByteArray, len: Int): Boolean {
        val ins = input ?: return false
        var n = 0
        while (n < len) {
            val r = ins.read(buf, n, len - n)
            if (r < 0) return false
            n += r
        }
        return true
    }

    /** Reads one frame, resynchronising on the header magic so garbage cannot wedge us. */
    fun readFrame(): Frame? {
        val ins = input ?: return null
        val window = ByteArray(HEAD.size)
        var filled = 0
        while (running) {
            val b = ins.read()
            if (b < 0) return null
            if (filled < window.size) {
                window[filled++] = b.toByte()
            } else {
                System.arraycopy(window, 1, window, 0, window.size - 1)
                window[window.size - 1] = b.toByte()
            }
            if (filled == window.size && window.contentEquals(HEAD)) break
        }
        if (!running) return null

        val hdr = ByteArray(PREFIX - HEAD.size)   // cmd2 seq2 len4 crc2
        if (!readFully(hdr, hdr.size)) return null
        val cmd = (hdr[0].toInt() and 0xFF) or ((hdr[1].toInt() and 0xFF) shl 8)
        val seq = (hdr[2].toInt() and 0xFF) or ((hdr[3].toInt() and 0xFF) shl 8)
        val len = (hdr[4].toInt() and 0xFF) or ((hdr[5].toInt() and 0xFF) shl 8) or
                  ((hdr[6].toInt() and 0xFF) shl 16) or ((hdr[7].toInt() and 0xFF) shl 24)
        val crc = (hdr[8].toInt() and 0xFF) or ((hdr[9].toInt() and 0xFF) shl 8)
        if (len < 0 || len > MAX_DATA) {
            log("!! wifi frame claims $len bytes — out of range, resyncing")
            return null
        }
        val data = ByteArray(len)
        if (len > 0 && !readFully(data, len)) return null
        val tail = ByteArray(TAIL.size)
        if (!readFully(tail, tail.size)) return null
        if (!tail.contentEquals(TAIL)) log("!! wifi frame tail mismatch (cmd 0x%02X)".format(cmd))
        return Frame(cmd, seq, crc, data)
    }

    /** Reads frames until [cmd] arrives, skipping anything else. */
    fun await(cmd: Int, maxFrames: Int = 50): Frame? {
        var n = 0
        while (n++ < maxFrames) {
            val f = readFrame() ?: return null
            if (f.cmd == cmd) return f
            log("   (skipping wifi cmd 0x%02X, %d bytes)".format(f.cmd, f.data.size))
        }
        return null
    }

    fun close() {
        running = false
        heartbeat?.interrupt(); heartbeat = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null; input = null; output = null
        netCallback?.let { cb -> try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) {} }
        netCallback = null
    }
}
