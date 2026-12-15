package com.dsr.t240ble

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Minimal test app proving that a custom app can:
 *   1. discover + connect to a Shengmai "Record Card" over BLE (T240 / T150 / M2 —
 *      same vendor protocol; the scan filter is editable and any device advertising
 *      service 1910 is accepted regardless of its advertised name),
 *   2. complete the handshake/bind flow (within the device's 5 s window),
 *   3. exchange commands: time sync, battery, and "USB disk" enable.
 *
 * Protocol notes (from the T240 BLE/WiFi protocol doc):
 *  - Frame: `0x01 cmdL cmdH data...`
 *  - Handshake (cmd 0x01 0x00) uses a step byte after the command:
 *      dev->app 0x00 + JSON{"uuid"}  ->  app->dev 0x01 + JSON{"time","uuid"}
 *      -> dev->app 0x02 <code> [JSON device info if code==0x00]
 *  - Time sync: 0x04, battery: 0x09.
 *  - There is no dedicated "open USB disk" opcode. USB-disk (U盘) mode is the
 *    device default and is blocked by two things:
 *      * WiFi open (0x0A) hands the SD card to the WiFi chip -> close with 0x0B;
 *      * "storage disabled" (0x70 param 1) explicitly means "cannot be used as a
 *        USB drive on a computer" -> restore with 0x70 param 0; query with 0x71.
 *    So "Enable USB Disk" = close WiFi (0x0B) -> enable storage (0x70 0x00)
 *    -> verify (0x71 returns 0x00 = storage allowed = mounts as USB drive).
 */
@SuppressLint("MissingPermission", "SetTextI18n")
class MainActivity : Activity() {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("00001910-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("00001912-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("00001911-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val HEAD: Byte = 0x01
        const val CMD_HANDSHAKE = 0x01
        const val CMD_TIME_SYNC = 0x04
        const val CMD_GET_SN = 0x02
        const val CMD_BATTERY = 0x09
        const val CMD_WIFI_OPEN = 0x0A
        const val CMD_WIFI_CLOSE = 0x0B
        const val CMD_SOCKET_OK = 0x0C

        /** How many times one file may rejoin the hotspot and resume before we give up. */
        const val MAX_RESUMES = 3
        /** The device answers "MemoryBusy" while it is scanning the card; it needs a moment. */
        const val LIST_RETRIES = 5
        const val LIST_RETRY_MS = 3_000L
        const val CMD_STORAGE_SET = 0x70
        const val CMD_STORAGE_GET = 0x71

        // Editable at runtime — the family ships as T240(BLE), T150(BLE), M2(...) etc.
        // A device advertising the 1910 service is accepted regardless of its name.
        const val DEFAULT_NAME_FILTER = "T150"
        const val SCAN_TIMEOUT_MS = 15_000L
        const val HANDSHAKE_TIMEOUT_MS = 6_000L
        const val USB_STEP_TIMEOUT_MS = 2_000L
        const val REQ_PERMS = 42
        const val REQ_NOTIF = 43
    }

    private enum class State { DISCONNECTED, SCANNING, CONNECTING, HANDSHAKING, BOUND, FAILED }

    private val ui = Handler(Looper.getMainLooper())

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var rawInput: EditText
    private lateinit var nameInput: EditText

    /** addresses already logged this scan, so each device is listed once */
    private val seenDevices = HashSet<String>()

    private var state = State.DISCONNECTED
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var mtuPayload = 20                       // usable bytes per write (MTU - 3)
    private var scanning = false
    private var deviceUuid: String? = null
    private var wifiSsid: String? = null

    // WiFi transfer session
    private var wifi: WifiTransfer? = null
    @Volatile private var wifiBusy = false
    @Volatile private var bleSync: BleSync? = null

    // Live Mode: real-time audio over BLE, foreground service, automatic reconnect
    @Volatile private var live: LiveRecorder? = null
    private var liveMode = false
    @Volatile private var userDisconnect = false
    private var reconnectAttempt = 0
    private var reconnectTask: Runnable? = null
    private var lastDeviceAddress: String? = null
    private lateinit var liveBtn: Button
    private var wifiOpenPending = false
    private var hotspotOnly = false

    // frame reassembly buffer for notifications (JSON payloads can span notifications)
    private var rxBuf = ByteArray(0)

    // sequential write queue (WRITE_NO_RESPONSE still gets onCharacteristicWrite callbacks)
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writeBusy = false

    // "Enable USB disk" sequence: 0=idle, 1=closing wifi, 2=enabling storage, 3=verifying
    private var usbStep = 0
    private var usbStepTimeout: Runnable? = null
    private var handshakeTimeout: Runnable? = null
    private var scanStopper: Runnable? = null

    private val appUuid: String by lazy {
        val prefs = getSharedPreferences("t240", Context.MODE_PRIVATE)
        prefs.getString("app_uuid", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("app_uuid", it).apply()
        }
    }

    // ---------------------------------------------------------------- UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (8 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        statusView = TextView(this).apply {
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(statusView)

        val row0 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row0.addView(TextView(this).apply { text = "Name: "; textSize = 13f })
        nameInput = EditText(this).apply {
            setText(DEFAULT_NAME_FILTER)
            hint = "name filter (blank = any)"
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        row0.addView(nameInput)
        root.addView(row0)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(button("Scan & Connect") { onScanConnect() })
        row1.addView(button("Disconnect") { userDisconnect = true; disconnect("user request") })
        root.addView(row1)

        val rowLive = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        liveBtn = button("Live Mode: OFF") { onToggleLive() }
        rowLive.addView(liveBtn)
        rowLive.addView(button("● Start Rec") { sendRec(LiveRecorder.CMD_REC_START, "start recording") })
        rowLive.addView(button("■ Stop Rec") { sendRec(LiveRecorder.CMD_REC_STOP, "stop recording") })
        root.addView(rowLive)

        val rowLive2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowLive2.addView(button("Pause Rec") { sendRec(LiveRecorder.CMD_REC_PAUSE, "pause recording") })
        rowLive2.addView(button("Resume Rec") { sendRec(LiveRecorder.CMD_REC_RESUME, "resume recording") })
        root.addView(rowLive2)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(button("Read Battery") { onReadBattery() })
        row2.addView(button("Enable USB Disk") { onEnableUsbDisk() })
        root.addView(row2)

        val rowBle = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowBle.addView(button("BLE: Sync Recordings") { onBleSync() })
        rowBle.addView(button("Stop Sync") { onStopBleSync() })
        root.addView(rowBle)

        val rowWifi = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowWifi.addView(button("WiFi: Pull Recordings") { onWifiTransfer() })
        rowWifi.addView(button("Abort WiFi") { onAbortWifi() })
        root.addView(rowWifi)

        val rowWifi2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowWifi2.addView(button("Open Hotspot Only") { onOpenHotspotOnly() })
        rowWifi2.addView(button("Socket Connect") { onSocketConnectManual() })
        root.addView(rowWifi2)

        val row3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rawInput = EditText(this).apply {
            hint = "raw frame hex, e.g. 01 09 00"
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        row3.addView(rawInput)
        row3.addView(button("Send raw") { onSendRaw() })
        root.addView(row3)

        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            addView(logView)
        }
        root.addView(logScroll)

        setContentView(root)
        setStatus(State.DISCONNECTED, null)
        log("app UUID: $appUuid")
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun setStatus(s: State, detail: String?) {
        state = s
        if (liveMode) {
            when (s) {
                State.BOUND -> LiveService.update(this, detail ?: "Connected — waiting for a recording")
                State.DISCONNECTED, State.FAILED ->
                    if (!userDisconnect) ui.post { scheduleReconnect() }
                    else LiveService.update(this, "Disconnected — open the app to reconnect")
                else -> LiveService.update(this, "Connecting…")
            }
        }
        ui.post {
            val text = when (s) {
                State.DISCONNECTED -> "Disconnected"
                State.SCANNING -> "Scanning…"
                State.CONNECTING -> "Connecting…"
                State.HANDSHAKING -> "Handshaking…"
                State.BOUND -> "Bound ✓"
                State.FAILED -> "Failed"
            } + (detail?.let { "  ($it)" } ?: "")
            statusView.text = text
            statusView.setTextColor(
                when (s) {
                    State.BOUND -> Color.rgb(0, 140, 0)
                    State.FAILED -> Color.RED
                    else -> Color.DKGRAY
                }
            )
        }
    }

    private fun log(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        ui.post {
            logView.append("$ts  $msg\n")
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun hex(b: ByteArray, off: Int = 0, len: Int = b.size - off): String =
        (off until off + len).joinToString(" ") { "%02X".format(b[it]) }

    // ---------------------------------------------------------------- permissions

    private fun neededPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasPerms() = neededPerms().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req == REQ_PERMS) {
            if (res.isNotEmpty() && res.all { it == PackageManager.PERMISSION_GRANTED }) {
                log("permissions granted")
                onScanConnect()
            } else {
                log("!! permissions denied — cannot scan")
            }
        }
    }

    // ---------------------------------------------------------------- scan + connect

    private fun onScanConnect() {
        if (!hasPerms()) {
            log("requesting runtime permissions…")
            requestPermissions(neededPerms(), REQ_PERMS)
            return
        }
        if (scanning || state == State.CONNECTING || state == State.HANDSHAKING) {
            log("already busy (state=$state)"); return
        }
        userDisconnect = false
        reconnectTask?.let { ui.removeCallbacks(it) }; reconnectTask = null
        if (gatt != null) disconnect("reconnecting")

        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            log("!! Bluetooth is off — enable it and retry"); return
        }
        val scanner = adapter.bluetoothLeScanner ?: run { log("!! no BLE scanner"); return }

        setStatus(State.SCANNING, null)
        seenDevices.clear()
        val filter = nameInput.text.toString().trim()
        log(if (filter.isEmpty()) "scanning — will take the first device advertising service 1910…"
            else "scanning for name containing \"$filter\" (or any device advertising service 1910)…")
        if (Build.VERSION.SDK_INT < 31) log("(Android <12: location services must be ON for BLE scan)")
        scanning = true
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, scanCb)
        scanStopper = Runnable {
            if (scanning) {
                stopScan()
                setStatus(State.FAILED, "no match in ${SCAN_TIMEOUT_MS / 1000}s")
                log("!! scan timeout — nothing matched. Devices seen are listed above; " +
                    "put part of the right name in the Name box (or clear it) and scan again.")
            }
        }.also { ui.postDelayed(it, SCAN_TIMEOUT_MS) }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        scanStopper?.let { ui.removeCallbacks(it) }
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        adapter?.bluetoothLeScanner?.stopScan(scanCb)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!scanning) return
            val addr = result.device.address
            val name = result.device.name ?: result.scanRecord?.deviceName
            val advertisesService =
                result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true

            // list everything once so a wrong filter is obvious from the log
            if (seenDevices.add(addr)) {
                log("  saw: \"${name ?: "(no name)"}\" $addr rssi=${result.rssi}" +
                    if (advertisesService) "  [advertises 1910]" else "")
            }

            val filter = nameInput.text.toString().trim()
            val nameMatches = name != null &&
                (filter.isEmpty() || name.contains(filter, ignoreCase = true))
            if (!nameMatches && !advertisesService) return

            stopScan()
            log("MATCH \"${name ?: "(no name)"}\" $addr — connecting")
            lastDeviceAddress = addr
            setStatus(State.CONNECTING, name ?: addr)
            gatt = result.device.connectGatt(
                this@MainActivity, false, gattCb, android.bluetooth.BluetoothDevice.TRANSPORT_LE
            )
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            setStatus(State.FAILED, "scan error $errorCode")
            log("!! scan failed, code=$errorCode")
        }
    }

    private fun disconnect(reason: String) {
        bleSync?.linkLost()
        live?.close("disconnected ($reason)"); live = null
        cancelHandshakeTimeout()
        cancelUsbTimeout()
        usbStep = 0
        stopScan()
        writeQueue.clear(); writeBusy = false
        rxBuf = ByteArray(0)
        gatt?.let {
            log("disconnecting ($reason)")
            it.disconnect(); it.close()
        }
        gatt = null; writeChar = null
        if (state != State.FAILED) setStatus(State.DISCONNECTED, reason)
    }

    // ---------------------------------------------------------------- GATT

    private val gattCb = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("connected (status=$status) — requesting MTU 247")
                // handshake JSON is bigger than the default 20-byte payload
                g.requestMtu(247)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                log("disconnected, gatt status=$status" + gattStatusHint(status))
                bleSync?.linkLost()
                live?.close("BLE link lost"); live = null
                cancelHandshakeTimeout(); cancelUsbTimeout(); usbStep = 0
                writeQueue.clear(); writeBusy = false
                g.close()
                if (gatt === g) { gatt = null; writeChar = null }
                if (state != State.FAILED) setStatus(State.DISCONNECTED, "gatt status $status")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            mtuPayload = if (status == BluetoothGatt.GATT_SUCCESS) mtu - 3 else 20
            log("MTU=$mtu (payload $mtuPayload) status=$status — discovering services")
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("!! service discovery failed: $status")
                setStatus(State.FAILED, "discovery $status"); return
            }
            val svc = g.getService(SERVICE_UUID)
            if (svc == null) {
                log("!! service 1910 not found; services: " + g.services.joinToString { it.uuid.toString().substring(4, 8) })
                setStatus(State.FAILED, "no 1910 service"); return
            }
            writeChar = svc.getCharacteristic(WRITE_UUID)
            val notify = svc.getCharacteristic(NOTIFY_UUID)
            if (writeChar == null || notify == null) {
                log("!! 1911/1912 characteristics missing")
                setStatus(State.FAILED, "chars missing"); return
            }
            // Opening notify starts the device's handshake — it will push its UUID
            log("enabling notifications on 1911 (opens data channel)")
            g.setCharacteristicNotification(notify, true)
            val cccd = notify.getDescriptor(CCCD_UUID)
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("!! CCCD write failed: $status")
                setStatus(State.FAILED, "notify enable $status"); return
            }
            log("notifications ON — waiting for device UUID (5 s window running)")
            setStatus(State.HANDSHAKING, null)
            handshakeTimeout = Runnable {
                setStatus(State.FAILED, "handshake timeout")
                log("!! no bind result within ${HANDSHAKE_TIMEOUT_MS} ms")
            }.also { ui.postDelayed(it, HANDSHAKE_TIMEOUT_MS) }
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val data = c.value?.copyOf() ?: return
            route(data)
        }

        // (API 33+ variant; both never fire together)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            route(value)
        }

        /** During a BLE sync, data goes straight to the sync thread — no UI post, no hex log. */
        private fun route(data: ByteArray) {
            val s = bleSync
            if (s != null && s.running) { s.onData(data); return }
            if (live?.offer(data) == true) return      // live audio + recording replies
            ui.post { onNotification(data) }
        }

        override fun onPhyUpdate(g: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
            log("PHY now tx=${phyName(txPhy)} rx=${phyName(rxPhy)} (status $status)")
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log("!! write failed: $status")
            ui.post { writeBusy = false; drainWriteQueue() }
        }
    }

    private fun gattStatusHint(status: Int) = when (status) {
        8 -> " (0x08 connection timeout — device may have dropped us: handshake too slow or unbound app)"
        19 -> " (0x13 remote closed the connection — likely bind rejection)"
        else -> ""
    }

    // ---------------------------------------------------------------- TX

    private fun sendFrame(frame: ByteArray, label: String) {
        val wc = writeChar
        if (gatt == null || wc == null) { log("!! not connected, can't send $label"); return }
        log("TX $label: ${hex(frame)}")
        var off = 0
        while (off < frame.size) {
            val n = minOf(mtuPayload, frame.size - off)
            writeQueue.add(frame.copyOfRange(off, off + n))
            off += n
        }
        drainWriteQueue()
    }

    private fun drainWriteQueue() {
        if (writeBusy) return
        val chunk = writeQueue.poll() ?: return
        val g = gatt ?: return
        val wc = writeChar ?: return
        writeBusy = true
        wc.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        @Suppress("DEPRECATION")
        wc.value = chunk
        @Suppress("DEPRECATION")
        if (!g.writeCharacteristic(wc)) {
            log("!! writeCharacteristic() rejected chunk")
            writeBusy = false
        }
    }

    private fun frame(cmd: Int, data: ByteArray = ByteArray(0)) =
        byteArrayOf(HEAD, cmd.toByte(), 0x00) + data

    // ---------------------------------------------------------------- RX + frame parsing

    private fun onNotification(chunk: ByteArray) {
        log("RX ${hex(chunk)}")
        rxBuf += chunk
        parseLoop()
    }

    private fun parseLoop() {
        while (rxBuf.isNotEmpty()) {
            if (rxBuf[0] != HEAD) {
                log("!! non-command data (type=0x%02X), dropping %d bytes".format(rxBuf[0], rxBuf.size))
                rxBuf = ByteArray(0); return
            }
            if (rxBuf.size < 3) return // need cmdL+cmdH
            val cmd = rxBuf[1].toInt() and 0xFF
            val cmdH = rxBuf[2].toInt() and 0xFF
            if (cmdH != 0) {
                log("!! unexpected cmdH=0x%02X, dropping buffer: %s".format(cmdH, hex(rxBuf)))
                rxBuf = ByteArray(0); return
            }
            val consumed = when (cmd) {
                CMD_HANDSHAKE -> parseHandshake()
                CMD_TIME_SYNC -> fixed(17) { log("time echo: \"${String(rxBuf, 3, 14)}\" — time sync OK") }
                CMD_BATTERY -> fixed(4) {
                    val pct = rxBuf[3].toInt() and 0xFF
                    log("battery: $pct%")
                    toast("Battery: $pct%")
                }
                CMD_GET_SN -> fixed(21) { log("SN: \"${String(rxBuf, 3, 18)}\"") }
                CMD_WIFI_OPEN -> fixed(4) { onWifiOpenResult(rxBuf[3].toInt() and 0xFF) }
                CMD_WIFI_CLOSE -> fixed(3) { onWifiClosedAck() }
                CMD_SOCKET_OK -> fixed(3) {
                    log("device reports the WiFi socket is connected (0x0C) — it will now drop BLE")
                }
                CMD_STORAGE_SET -> fixed(4) { onStorageSetAck(rxBuf[3].toInt() and 0xFF) }
                CMD_STORAGE_GET -> fixed(4) { onStorageState(rxBuf[3].toInt() and 0xFF) }
                else -> { // unknown reply: no length field in protocol, consume everything
                    log("frame cmd=0x%02X data=[%s]".format(cmd, hex(rxBuf, 3)))
                    rxBuf.size
                }
            }
            if (consumed == 0) return // incomplete — wait for more notifications
            rxBuf = rxBuf.copyOfRange(consumed, rxBuf.size)
        }
    }

    /** Runs [handler] and consumes [len] bytes if the buffer has them, else waits. */
    private inline fun fixed(len: Int, handler: () -> Unit): Int {
        if (rxBuf.size < len) return 0
        handler(); return len
    }

    /** Returns index just past the balanced JSON object starting at [start], or -1 if incomplete. */
    private fun jsonEnd(start: Int): Int {
        if (start >= rxBuf.size || rxBuf[start] != '{'.code.toByte()) return -1
        var depth = 0; var inStr = false; var esc = false
        for (i in start until rxBuf.size) {
            val ch = rxBuf[i].toInt().toChar()
            when {
                esc -> esc = false
                inStr && ch == '\\' -> esc = true
                ch == '"' -> inStr = !inStr
                !inStr && ch == '{' -> depth++
                !inStr && ch == '}' -> { depth--; if (depth == 0) return i + 1 }
            }
        }
        return -1
    }

    // ---------------------------------------------------------------- handshake

    private fun parseHandshake(): Int {
        if (rxBuf.size < 4) return 0
        return when (val step = rxBuf[3].toInt() and 0xFF) {
            0x00 -> { // device UUID + JSON
                val end = jsonEnd(4)
                if (end < 0) return 0
                val json = String(rxBuf, 4, end - 4)
                log("device hello: $json")
                try {
                    deviceUuid = JSONObject(json).getString("uuid")
                    log("device UUID = $deviceUuid — sending app UUID")
                    val reply = JSONObject()
                        .put("time", System.currentTimeMillis() / 1000)
                        .put("uuid", appUuid)
                        .toString()
                    sendFrame(
                        byteArrayOf(HEAD, CMD_HANDSHAKE.toByte(), 0x00, 0x01) + reply.toByteArray(),
                        "handshake step1 (app UUID)"
                    )
                } catch (e: Exception) {
                    log("!! bad hello JSON: $e")
                    setStatus(State.FAILED, "bad hello JSON")
                }
                end
            }
            0x02 -> { // bind result
                if (rxBuf.size < 5) return 0
                val code = rxBuf[4].toInt() and 0xFF
                var consumed = 5
                var info: String? = null
                if (code == 0x00 && rxBuf.size > 5 && rxBuf[5] == '{'.code.toByte()) {
                    val end = jsonEnd(5)
                    if (end < 0) return 0 // wait for the rest of the info JSON
                    info = String(rxBuf, 5, end - 5)
                    consumed = end
                }
                cancelHandshakeTimeout()
                if (code == 0x00) {
                    setStatus(State.BOUND, null)
                    log("BIND OK ✓" + (info?.let { "  device info: $it" } ?: ""))
                    info?.let {
                        try {
                            wifiSsid = JSONObject(it).optString("WifiSsid").ifEmpty { null }
                            wifiSsid?.let { s -> log("device AP: \"$s\"  password \"${deviceUuid?.take(8)}\"") }
                        } catch (e: Exception) { log("!! could not read WifiSsid: $e") }
                    }
                    sendTimeSync()
                    onBound(info)
                } else {
                    val reason = when (code) {
                        0x01 -> "app UUID check failed (device bound to another app? unbind with 01 05 00)"
                        0x02 -> "data length invalid"
                        0x03 -> "command sent before handshake"
                        0x04 -> "handshake timeout (>5s)"
                        else -> "unknown code"
                    }
                    setStatus(State.FAILED, "bind code 0x%02X".format(code))
                    log("!! bind FAILED code=0x%02X: %s".format(code, reason))
                }
                consumed
            }
            else -> {
                log("!! unexpected handshake step 0x%02X, dropping buffer".format(step))
                rxBuf.size
            }
        }
    }

    private fun cancelHandshakeTimeout() {
        handshakeTimeout?.let { ui.removeCallbacks(it) }; handshakeTimeout = null
    }

    private fun sendTimeSync() {
        val t = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
        sendFrame(frame(CMD_TIME_SYNC, t.toByteArray()), "time sync ($t)")
    }

    // ---------------------------------------------------------------- commands

    private fun requireBound(): Boolean {
        if (state != State.BOUND) { log("!! not bound yet — Scan & Connect first"); return false }
        return true
    }

    private fun onReadBattery() {
        if (!requireBound()) return
        sendFrame(frame(CMD_BATTERY), "read battery")
    }

    // ---------------------------------------------------------------- Live Mode

    /** Every successful bind: start capturing live audio on this connection. */
    private fun onBound(info: String?) {
        reconnectAttempt = 0
        live?.close("replaced")
        live = LiveRecorder(
            dir = java.io.File(getExternalFilesDir(null), "recordings"),
            log = { m -> log(m) },
            onState = { s -> ui.post { if (state == State.BOUND) setStatus(State.BOUND, s) } },
        )
        val recordingNow = try {
            info != null && JSONObject(info).optString("isAudioRecorded") == "1"
        } catch (_: Exception) { false }
        if (recordingNow) log("device is already recording — live audio from now on will be captured")
        if (liveMode) {
            // doc 三、1: real-time BLE audio needs the device's WiFi off
            sendFrame(frame(CMD_WIFI_CLOSE), "close WiFi (live audio needs it off)")
            log("live mode: connected — tap the device button or ● Start Rec to record")
        }
    }

    private fun onToggleLive() {
        if (!liveMode) {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            liveMode = true
            userDisconnect = false
            reconnectAttempt = 0
            liveBtn.text = "Live Mode: ON"
            LiveService.start(this, if (state == State.BOUND) "Connected — waiting for a recording" else "Connecting…")
            log("== live mode ON: stays connected with the screen off and reconnects by itself ==")
            when (state) {
                State.BOUND -> sendFrame(frame(CMD_WIFI_CLOSE), "close WiFi (live audio needs it off)")
                State.DISCONNECTED, State.FAILED -> onScanConnect()
                else -> {}
            }
        } else {
            liveMode = false
            reconnectTask?.let { ui.removeCallbacks(it) }; reconnectTask = null
            LiveService.stop(this)
            liveBtn.text = "Live Mode: OFF"
            log("== live mode OFF: no background service, no automatic reconnect ==")
        }
    }

    private fun sendRec(cmd: Int, label: String) {
        if (state != State.BOUND) { log("!! connect and bind first"); return }
        if (bleSync?.running == true) { log("!! a bulk sync is running — stop it first"); return }
        sendFrame(frame(cmd), label)
    }

    /** Live Mode only: try again after 3 s, 10 s, 30 s, then every 60 s until it binds. */
    private fun scheduleReconnect() {
        if (!liveMode || userDisconnect || reconnectTask != null) return
        val delays = longArrayOf(3_000, 10_000, 30_000, 60_000)
        val d = delays[minOf(reconnectAttempt, delays.size - 1)]
        reconnectAttempt++
        log("live mode: reconnecting in ${d / 1000}s (attempt $reconnectAttempt)")
        LiveService.update(this, "Device out of reach — retrying in ${d / 1000}s")
        reconnectTask = Runnable {
            reconnectTask = null
            if (!liveMode || userDisconnect || (state != State.DISCONNECTED && state != State.FAILED)) return@Runnable
            val addr = lastDeviceAddress
            if (addr != null) reconnectDirect(addr) else onScanConnect()
        }.also { ui.postDelayed(it, d) }
    }

    /**
     * Reconnect without scanning. Android pauses unfiltered scans while the screen is off,
     * so a scan from a pocket never finds the device. A direct autoConnect to the known
     * address works with the screen off and completes whenever the device is back in range.
     */
    private fun reconnectDirect(addr: String) {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            log("!! Bluetooth is off — will retry"); scheduleReconnect(); return
        }
        gatt?.let { try { it.close() } catch (_: Exception) {} }
        gatt = null; writeChar = null
        writeQueue.clear(); writeBusy = false
        rxBuf = ByteArray(0)
        setStatus(State.CONNECTING, "waiting for device")
        log("live mode: reconnecting to $addr — connects as soon as the device is in range")
        gatt = adapter.getRemoteDevice(addr).connectGatt(this, true, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    // ---------------------------------------------------------------- BLE sync

    private fun onBleSync() {
        if (state != State.BOUND) { log("!! connect and bind first"); return }
        if (live?.recording == true) { log("!! a recording is in progress — stop it before a bulk sync"); return }
        if (bleSync?.running == true) { log("a BLE sync is already running"); return }
        if (wifi != null || wifiBusy) { log("!! a WiFi session is open — abort it first"); return }
        if (usbStep != 0) { log("!! USB-disk sequence still running — wait for it"); return }
        val g = gatt ?: return

        // Ask for the fastest link the phone and device will agree on; both are best-effort.
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK,
            BluetoothDevice.PHY_OPTION_NO_PREFERRED)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val dir = java.io.File(getExternalFilesDir(null), "recordings")
        val s = BleSync(
            dir = dir,
            send = { f, label -> ui.post { sendFrame(f, label) } },
            log = { m -> log(m) },
            onFinish = {
                ui.post {
                    bleSync = null
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
                }
            },
        )
        bleSync = s
        s.start()
    }

    private fun onStopBleSync() {
        val s = bleSync
        if (s == null || !s.running) { log("no BLE sync running"); return }
        s.stop()
    }

    private fun phyName(p: Int) = when (p) {
        BluetoothDevice.PHY_LE_1M -> "1M"
        BluetoothDevice.PHY_LE_2M -> "2M"
        BluetoothDevice.PHY_LE_CODED -> "coded"
        else -> "?$p"
    }

    private fun onSendRaw() {
        if (!requireBound()) return
        val txt = rawInput.text.toString().replace(Regex("[^0-9a-fA-F]"), "")
        if (txt.isEmpty() || txt.length % 2 != 0) { log("!! raw input must be whole hex bytes"); return }
        val bytes = ByteArray(txt.length / 2) { txt.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        sendFrame(bytes, "raw")
    }

    // --- USB disk: close WiFi (0x0B) -> enable storage (0x70 0x00) -> verify (0x71) ---

    private fun onEnableUsbDisk() {
        if (!requireBound()) return
        if (usbStep != 0) { log("USB-disk sequence already running (step $usbStep)"); return }
        log("== enable USB disk: close WiFi -> enable storage -> verify ==")
        usbStep = 1
        sendFrame(frame(CMD_WIFI_CLOSE), "close WiFi")
        armUsbTimeout("close WiFi (probably already closed)") { usbEnableStorage() }
    }

    private fun onWifiClosedAck() {
        log("WiFi closed — SD card back under USB/BLE control")
        if (usbStep == 1) { cancelUsbTimeout(); usbEnableStorage() }
    }

    private fun usbEnableStorage() {
        usbStep = 2
        sendFrame(frame(CMD_STORAGE_SET, byteArrayOf(0x00)), "enable storage (USB disk allowed)")
        armUsbTimeout("enable storage") { usbVerify() }
    }

    private fun onStorageSetAck(code: Int) {
        if (usbStep == 2) {
            cancelUsbTimeout()
            if (code == 0x01) log("storage-enable ACK: success")
            else log("!! storage-enable ACK: FAILED (0x%02X) — device recording? stop recording and retry".format(code))
            usbVerify()
        } else log("storage-set ack: 0x%02X".format(code))
    }

    private fun usbVerify() {
        usbStep = 3
        sendFrame(frame(CMD_STORAGE_GET), "query storage state")
        armUsbTimeout("storage query") { usbStep = 0 }
    }

    private fun onStorageState(code: Int) {
        if (usbStep == 3) { cancelUsbTimeout(); usbStep = 0 }
        if (code == 0x00) {
            log("USB DISK ENABLED ✓ — storage allowed. Plug the device into a computer; it should mount as a drive.")
            toast("USB disk enabled ✓")
        } else {
            log("!! storage still disabled (0x%02X) — USB disk NOT available".format(code))
            toast("USB disk NOT enabled")
        }
    }

    private fun armUsbTimeout(what: String, next: () -> Unit) {
        cancelUsbTimeout()
        usbStepTimeout = Runnable {
            log("no reply to $what within ${USB_STEP_TIMEOUT_MS} ms — continuing")
            next()
        }.also { ui.postDelayed(it, USB_STEP_TIMEOUT_MS) }
    }

    private fun cancelUsbTimeout() {
        usbStepTimeout?.let { ui.removeCallbacks(it) }; usbStepTimeout = null
    }

    // ---------------------------------------------------------------- WiFi pull

    private fun onWifiTransfer() {
        if (wifiBusy) { log("WiFi session already running"); return }
        if (!requireBound()) return
        val ssid = wifiSsid
        val uuid = deviceUuid
        if (ssid.isNullOrEmpty() || uuid.isNullOrEmpty()) {
            log("!! no WifiSsid/uuid in the bind info — reconnect over BLE first"); return
        }
        wifiBusy = true
        wifiOpenPending = true
        log("== WiFi pull: asking the device to open its hotspot (0x0A) ==")
        sendFrame(frame(CMD_WIFI_OPEN), "open WiFi")
    }

    private fun onWifiOpenResult(code: Int) {
        log("wifi-open result: 0x%02X".format(code))
        if (!wifiOpenPending) return
        wifiOpenPending = false
        if (code != 0x00) {
            log("!! device refused to open WiFi (bit0 = busy with the SD card) — retry shortly")
            wifiBusy = false
            return
        }
        val ssid = wifiSsid ?: return
        val pass = (deviceUuid ?: "").take(8)
        log("device hotspot up — SSID \"$ssid\", password \"$pass\"")
        if (hotspotOnly) {
            hotspotOnly = false
            wifiBusy = false
            log("Now join that network yourself: Settings > WiFi > \"$ssid\", password \"$pass\"")
            log("Once the phone shows it as connected, press \"Socket Connect\".")
            return
        }
        log("(BLE drops once the socket connects — that is expected, not an error)")
        Thread {
            // The AP needs a moment to come up; joining too early just fails.
            log("waiting 6 s for the hotspot to start broadcasting…")
            try { Thread.sleep(6_000) } catch (_: InterruptedException) {}
            runWifiSession(ssid, pass, manual = false)
        }.start()
    }

    /** Opens the device hotspot over BLE, then stops so the user can join it by hand. */
    private fun onOpenHotspotOnly() {
        if (wifiBusy) { log("WiFi session already running"); return }
        if (!requireBound()) return
        if (wifiSsid.isNullOrEmpty() || deviceUuid.isNullOrEmpty()) {
            log("!! no WifiSsid/uuid in the bind info — reconnect over BLE first"); return
        }
        wifiBusy = true; wifiOpenPending = true; hotspotOnly = true
        log("== opening the device hotspot only (you will join it manually) ==")
        sendFrame(frame(CMD_WIFI_OPEN), "open WiFi")
    }

    /** Uses the WiFi the phone is already on — for when Android's auto-join fails. */
    private fun onSocketConnectManual() {
        if (wifi != null) { log("a WiFi session is already open"); return }
        wifiBusy = true
        log("== connecting the socket over the phone's current WiFi ==")
        Thread { runWifiSession(wifiSsid ?: "", (deviceUuid ?: "").take(8), manual = true) }.start()
    }

    private fun onAbortWifi() {
        val w = wifi
        if (w == null && !wifiBusy) { log("no WiFi session running"); return }
        log("aborting WiFi session…")
        Thread {
            try { if (w != null && w.running) w.sendFrame(WifiTransfer.CMD_WIFI_CLOSE) } catch (_: Exception) {}
            w?.close()
            wifi = null; wifiBusy = false; wifiOpenPending = false; hotspotOnly = false
            log("WiFi session aborted — the device should return to BLE shortly")
        }.start()
    }

    /** The whole WiFi pull, on a worker thread: join AP -> socket -> list -> download -> close. */
    private fun runWifiSession(ssid: String, pass: String, manual: Boolean) {
        val w = WifiTransfer(applicationContext) { m -> log(m) }
        w.expectedSsid = ssid
        wifi = w
        try {
            val ok = if (manual) w.connectViaCurrentWifi() else w.joinAndConnect(ssid, pass)
            if (!ok) return

            w.sendFrame(WifiTransfer.CMD_SYNC_MODE, byteArrayOf(0x01))
            log("TX(wifi) sync mode ON (0x74 01)")
            if (w.await(WifiTransfer.CMD_SYNC_MODE) == null) { log("!! no ack for sync mode ON"); return }
            log("sync mode ON acked")

            var listJson: String? = null
            for (attempt in 1..LIST_RETRIES) {
                w.sendFrame(WifiTransfer.CMD_FILE_LIST)
                log("TX(wifi) file list (0x1B), attempt $attempt")
                val listFrame = w.await(WifiTransfer.CMD_FILE_LIST)
                if (listFrame == null) { log("!! no file list came back"); return }
                val body = String(listFrame.data, Charsets.UTF_8)
                log("file list: $body")
                if (!body.contains("MemoryBusy")) { listJson = body; break }
                log("device is scanning the card — waiting ${LIST_RETRY_MS / 1000}s and asking again")
                Thread.sleep(LIST_RETRY_MS)
            }
            if (listJson == null) { log("!! device stayed busy scanning the card — giving up"); return }
            val files = parseFileList(listJson)
            if (files.isEmpty()) log("no recordings listed")
            else log("${files.size} recording(s) to pull")

            val dir = java.io.File(getExternalFilesDir(null), "recordings").apply { mkdirs() }
            log("saving into: ${dir.absolutePath}")
            for ((i, name) in files.withIndex()) pullOne(w, name, dir, i + 1, files.size)

            w.sendFrame(WifiTransfer.CMD_SYNC_MODE, byteArrayOf(0x00))
            log("TX(wifi) sync mode OFF")
            w.await(WifiTransfer.CMD_SYNC_MODE)

            w.sendFrame(WifiTransfer.CMD_WIFI_CLOSE)
            log("TX(wifi) close WiFi (0x0B) — device returns to BLE")
            Thread.sleep(800)
        } catch (e: Exception) {
            log("!! WiFi session error: $e")
        } finally {
            w.close(); wifi = null; wifiBusy = false
            log("== WiFi session ended — press Scan & Connect to come back over BLE ==")
        }
    }

    private fun pullOne(w: WifiTransfer, name: String, dir: java.io.File, idx: Int, total: Int) {
        log("[$idx/$total] requesting \"$name\"")
        w.sendFrame(WifiTransfer.CMD_FILE_SYNC, name.toByteArray(Charsets.US_ASCII))
        val target = java.io.File(dir, name)
        val fos = java.io.FileOutputStream(target)
        var bytes = 0L; var frames = 0; var crc = 0xFFFF; var done = false
        var lastSeq = -1; var lastFrameCrc = 0; var resumes = 0
        val startedAt = System.currentTimeMillis()
        try {
            while (!done) {
                val f = w.readFrame()
                if (f == null) {
                    // The device restarts its AP on failure (doc 三、3.6): rejoin and resume
                    // from the last whole frame rather than pulling the file again from zero.
                    if (lastSeq < 0 || resumes >= MAX_RESUMES) {
                        log("[$idx/$total] !! stream ended early after $bytes bytes"); break
                    }
                    resumes++
                    log("[$idx/$total] stream dropped after ${bytes / 1024} KB — " +
                        "resume attempt $resumes of $MAX_RESUMES")
                    if (!w.reconnect()) { log("   !! could not get back onto the hotspot"); break }
                    val ask = JSONObject()
                        .put("file", name).put("index", lastSeq).put("crc", lastFrameCrc)
                    w.sendFrame(WifiTransfer.CMD_RESUME, ask.toString().toByteArray(Charsets.UTF_8))
                    val ack = w.await(WifiTransfer.CMD_RESUME)
                    if (ack == null || ack.data.isEmpty() || (ack.data[0].toInt() and 0xFF) != 0x01) {
                        log("   !! device refused the resume point (frame $lastSeq)"); break
                    }
                    log("   resuming after frame $lastSeq")
                    continue
                }
                when (f.cmd) {
                    WifiTransfer.CMD_FILE_SYNC -> {
                        if (f.data.isNotEmpty() && f.data[0] == '{'.code.toByte()) {
                            log("[$idx/$total] !! device busy: " + String(f.data, Charsets.UTF_8))
                            done = true
                        } else {
                            val calc = WifiTransfer.crc16(f.data)
                            if (calc != f.crc) {
                                log(("[$idx/$total] !! frame %d CRC mismatch " +
                                    "(header=0x%04X computed=0x%04X) — abandoning this file")
                                    .format(f.seq, f.crc, calc))
                                done = true
                            } else {
                                fos.write(f.data); bytes += f.data.size; frames++
                                crc = WifiTransfer.crc16(f.data, 0, f.data.size, crc)
                                lastSeq = f.seq; lastFrameCrc = f.crc
                                if (frames % 25 == 0) log("   … $frames frames, ${bytes / 1024} KB")
                            }
                        }
                    }
                    WifiTransfer.CMD_FILE_DONE -> {
                        val devCrc = if (f.data.size >= 2)
                            (f.data[0].toInt() and 0xFF) or ((f.data[1].toInt() and 0xFF) shl 8) else -1
                        val secs = (System.currentTimeMillis() - startedAt) / 1000.0
                        log(("[$idx/$total] \"$name\" saved — ${bytes / 1024} KB, $frames frames, " +
                            "%.1fs, CRC device=0x%04X ours=0x%04X %s")
                            .format(secs, devCrc, crc, if (devCrc == crc) "✓" else "MISMATCH"))
                        done = true
                    }
                    WifiTransfer.CMD_HEARTBEAT -> { }
                    else -> log(("   (unexpected wifi cmd 0x%02X, " + f.data.size + " bytes)").format(f.cmd))
                }
            }
        } finally {
            try { fos.close() } catch (_: Exception) {}
        }
    }

    private fun parseFileList(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("AudioFileArray")
        if (arr == null) emptyList()
        else (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.optString("file")?.ifEmpty { null }
        }
    } catch (e: Exception) {
        log("!! could not parse the file list: $e"); emptyList()
    }

    private fun toast(msg: String) =
        ui.post { android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show() }

    override fun onDestroy() {
        super.onDestroy()
        liveMode = false; userDisconnect = true
        reconnectTask?.let { ui.removeCallbacks(it) }; reconnectTask = null
        LiveService.stop(this)
        disconnect("activity destroyed")
    }
}
