package com.dsr.t240ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * The recorder engine: one per process, independent of any screen.
 *
 * Every Bluetooth callback and every piece of link state lives on one thread ("t150"), so
 * there is nothing to race. Screens observe [ui] and call the public functions, which just
 * post work onto that thread. Live audio and bulk sync run on their own threads
 * (LiveRecorder, BleSync) and are fed directly from the GATT callback.
 *
 * Connection policy: with a recorder paired and either the app on screen or background
 * mode on, the engine keeps an autoConnect GATT open to the saved address. That waits for
 * the recorder to come into range, works with the screen off, and needs no scanning.
 */
@SuppressLint("MissingPermission")
object T150 {
    private const val TAG = "T150"

    val SERVICE_UUID: UUID = UUID.fromString("00001910-0000-1000-8000-00805f9b34fb")
    private val WRITE_UUID = UUID.fromString("00001912-0000-1000-8000-00805f9b34fb")
    private val NOTIFY_UUID = UUID.fromString("00001911-0000-1000-8000-00805f9b34fb")
    private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val HEAD: Byte = 0x01
    private const val CMD_HANDSHAKE = 0x01
    private const val CMD_GET_SN = 0x02
    private const val CMD_TIME_SYNC = 0x04
    private const val CMD_UNBIND = 0x05
    private const val CMD_CAPACITY = 0x06
    private const val CMD_BATTERY = 0x09
    private const val CMD_WIFI_OPEN = 0x0A
    private const val CMD_WIFI_CLOSE = 0x0B
    private const val CMD_SOCKET_OK = 0x0C
    private const val CMD_TELEMETRY = 0x3D
    private const val CMD_STORAGE_SET = 0x70
    private const val CMD_STORAGE_GET = 0x71

    private const val HANDSHAKE_TIMEOUT_MS = 6_000L
    private const val PAIR_SCAN_MS = 20_000L
    private const val PAIR_CONNECT_MS = 20_000L
    private const val USB_STEP_MS = 2_000L
    private const val LOG_MAX = 1_500
    private val RETRY_MS = longArrayOf(1_000, 3_000, 10_000, 30_000, 60_000)

    // ------------------------------------------------------------------ public state

    private val _ui = MutableStateFlow(AppUi())
    val ui: StateFlow<AppUi> = _ui

    private lateinit var app: Context
    lateinit var prefs: Prefs
        private set
    val recordingsDir: File get() = File(app.getExternalFilesDir(null), "recordings")

    private val thread = HandlerThread("t150").apply { start() }
    private val h = Handler(thread.looper)
    private val io = Executors.newSingleThreadExecutor()

    // ------------------------------------------------------------------ engine-thread state

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var mtuPayload = 20
    private val writeQueue = ArrayDeque<ByteArray>()
    private var writeBusy = false
    private var rxBuf = ByteArray(0)
    private var bound = false
    private var blocked = false
    private var deviceUuid: String? = null
    private var wifiSsid: String? = null
    private var handshakeTimeout: Runnable? = null
    private var uiVisible = false
    private var retryAttempt = 0
    private var retryTask: Runnable? = null

    private var pairTarget: FoundDevice? = null
    private var pairTimeout: Runnable? = null
    private var scanning = false
    private var scanStop: Runnable? = null

    private var usbStep = 0
    private var usbTimeout: Runnable? = null
    private var wifiMode = 0                 // 0 none, 1 pull, 2 hotspot only
    private var wifi: WifiSession? = null

    @Volatile private var live: LiveRecorder? = null
    @Volatile private var bleSync: BleSync? = null

    // ------------------------------------------------------------------ setup

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        CrashLog.install(app)
        prefs = Prefs(app)
        val f = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(btReceiver, f, Context.RECEIVER_EXPORTED)
        else app.registerReceiver(btReceiver, f)
        val addr = prefs.deviceAddress
        _ui.update {
            it.copy(
                background = prefs.background,
                onboarded = prefs.onboarded,
                paired = addr != null,
                lastCrash = CrashLog.takePrevious(app),
                appVersion = Updater.installedName(app),
                support = SupportUi(address = prefs.supportAddress ?: ""),
                link = LinkUi(
                    state = if (addr == null) LinkState.NO_DEVICE else LinkState.SEARCHING,
                    device = DeviceInfo(name = prefs.deviceName ?: "", address = addr ?: ""),
                ),
                sync = SyncUi(lastSyncedAt = prefs.lastSyncedAt, lastSummary = prefs.lastSyncSummary),
            )
        }
        refreshRecordings()
        h.post { reconcile() }
    }

    fun hasPermissions(ctx: Context = app): Boolean = requiredPermissions().all {
        ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun adapter(): BluetoothAdapter? =
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
            if (s == BluetoothAdapter.STATE_ON || s == BluetoothAdapter.STATE_OFF) h.post {
                log(if (s == BluetoothAdapter.STATE_ON) "Bluetooth turned on" else "Bluetooth turned off")
                if (s == BluetoothAdapter.STATE_OFF) dropLink("Bluetooth off")
                retryAttempt = 0
                reconcile()
            }
        }
    }

    // ------------------------------------------------------------------ public actions

    /** The app came to the foreground or left it. */
    fun setUiVisible(v: Boolean) = h.post {
        uiVisible = v
        if (v) { retryAttempt = 0; cancelRetry() }
        reconcile()
    }

    fun onPermissionsChanged() = h.post { retryAttempt = 0; reconcile() }

    /** For helpers outside the engine (the updater) that own a slice of the UI state. */
    fun updateUi(f: (AppUi) -> AppUi) = _ui.update(f)

    fun finishWelcome() {
        prefs.onboarded = true
        _ui.update { it.copy(onboarded = true) }
    }

    fun setBackground(v: Boolean) = h.post {
        prefs.background = v
        _ui.update { it.copy(background = v) }
        reconcile()
    }

    /** "Try again" after the recorder refused us or the link gave up. */
    fun retry() = h.post {
        blocked = false; retryAttempt = 0; cancelRetry()
        closeGatt(); reconcile()
    }

    fun startRecording() = h.post {
        if (!requireBound("start recording")) return@post
        if (bleSync?.running == true) { log("!! a sync is running — stop it before recording"); return@post }
        _ui.update { it.copy(rec = it.rec.copy(lastMessage = null)) }
        sendFrame(frame(LiveRecorder.CMD_REC_START), "start recording")
    }

    fun stopRecording() = h.post {
        if (requireBound("stop recording")) sendFrame(frame(LiveRecorder.CMD_REC_STOP), "stop recording")
    }

    fun pauseRecording() = h.post {
        if (requireBound("pause")) sendFrame(frame(LiveRecorder.CMD_REC_PAUSE), "pause recording")
    }

    fun resumeRecording() = h.post {
        if (requireBound("resume")) sendFrame(frame(LiveRecorder.CMD_REC_RESUME), "resume recording")
    }

    fun startSync(only: String? = null) = h.post {
        if (!requireBound("sync")) return@post
        if (bleSync?.running == true) return@post
        if (live?.recording == true) {
            _ui.update { it.copy(sync = it.sync.copy(error = "Stop the recording before syncing")) }
            return@post
        }
        val g = gatt ?: return@post
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK,
            BluetoothDevice.PHY_OPTION_NO_PREFERRED)
        val s = BleSync(
            dir = recordingsDir,
            send = { f, label -> h.post { sendFrame(f, label) } },
            log = { log(it) },
            onFinish = { h.post {
                bleSync = null
                gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            } },
            progress = { p -> onSyncProgress(p) },
            only = only,
        )
        bleSync = s
        _ui.update { it.copy(sync = it.sync.copy(running = true, stage = SyncStage.PREPARING, error = null)) }
        s.start()
    }

    fun stopSync() = h.post { bleSync?.stop() }

    // --- pairing

    fun startPairScan() = h.post {
        val a = adapter()
        if (!hasPermissions() || a == null || !a.isEnabled) {
            _ui.update { it.copy(pair = PairUi(error = if (a?.isEnabled == false) "Turn on Bluetooth to find your recorder" else null)) }
            return@post
        }
        stopScanInternal()
        val scanner = a.bluetoothLeScanner ?: return@post
        _ui.update { it.copy(pair = PairUi(scanning = true)) }
        scanning = true
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
        log("looking for recorders…")
        scanStop = Runnable { stopScanInternal() }.also { h.postDelayed(it, PAIR_SCAN_MS) }
    }

    fun stopPairScan() = h.post { stopScanInternal() }

    fun pairWith(d: FoundDevice) = h.post {
        stopScanInternal()
        cancelRetry(); closeGatt(); blocked = false
        pairTarget = d
        _ui.update { it.copy(pair = it.pair.copy(connectingTo = d.address, error = null)) }
        log("pairing with ${d.name} ${d.address}")
        connectTo(d.address, autoConnect = false)
        pairTimeout = Runnable {
            if (pairTarget != null) pairFailed("Couldn't reach ${d.name}. Make sure it's switched on and close by.")
        }.also { h.postDelayed(it, PAIR_CONNECT_MS) }
    }

    /** Forget the recorder. Tells it to drop the pairing too (keeping its recordings). */
    fun unpair() = h.post {
        if (bound) sendFrame(frame(CMD_UNBIND, byteArrayOf(0x00)), "unbind (keep recordings)")
        h.postDelayed({
            prefs.deviceAddress = null; prefs.deviceName = null
            blocked = false; cancelRetry(); closeGatt()
            _ui.update { AppUi(background = it.background, onboarded = true, paired = false, recordings = it.recordings, log = it.log) }
            reconcile()
        }, 600)
    }

    // --- recordings on the phone

    fun refreshRecordings() = io.execute {
        val list = RecordingStore.list(recordingsDir)
        _ui.update { it.copy(recordings = list) }
    }

    fun delete(r: Recording) = io.execute {
        r.file.delete()
        log("deleted ${r.file.name} from this phone")
        refreshRecordings()
    }

    // --- diagnostics

    fun enableUsbDisk() = h.post {
        if (!requireBound("USB disk")) return@post
        log("== USB disk: close WiFi → enable storage → verify ==")
        usbStep = 1
        sendFrame(frame(CMD_WIFI_CLOSE), "close WiFi")
        armUsbTimeout { usbEnableStorage() }
    }

    fun wifiPull(hotspotOnly: Boolean) = h.post {
        if (!requireBound("WiFi")) return@post
        if (wifiSsid.isNullOrEmpty() || deviceUuid.isNullOrEmpty()) { log("!! no hotspot details from the recorder"); return@post }
        if (wifi != null) { log("a WiFi session is already running"); return@post }
        wifiMode = if (hotspotOnly) 2 else 1
        sendFrame(frame(CMD_WIFI_OPEN), "open WiFi hotspot")
    }

    fun wifiSocketManual() = h.post {
        if (wifi != null) { log("a WiFi session is already running"); return@post }
        startWifi(manual = true, settle = false)
    }

    fun wifiAbort() = h.post { wifi?.abort() }

    fun sendRaw(text: String) = h.post {
        val hex = text.replace(Regex("[^0-9A-Fa-f]"), "")
        if (hex.isEmpty() || hex.length % 2 != 0) { log("!! raw: need an even number of hex digits"); return@post }
        sendFrame(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, "raw")
    }

    /** One-paragraph state dump for support sessions. */
    fun summary(): String {
        val s = _ui.value
        val d = s.link.device
        return "STATUS link=${s.link.state}${s.link.detail?.let { " ($it)" } ?: ""} bound=$bound " +
            "device=${d.name} ${d.address} battery=${d.battery} fw=${d.fwBle}/${d.fwWifi} " +
            "free=${d.storageFreeKb}KB rec=${s.rec.phase} ${s.rec.seconds}s sync=${s.sync.running}/${s.sync.stage} " +
            "${s.sync.fileIndex}/${s.sync.fileCount} ${s.sync.bytes}/${s.sync.totalBytes}B " +
            "wifiSsid=$wifiSsid pass=${deviceUuid?.take(8)} mtu=${mtuPayload + 3} recordings=${s.recordings.size} " +
            "background=${s.background}"
    }

    fun readBattery() = h.post { if (bound) sendFrame(frame(CMD_BATTERY), "battery") }

    // ------------------------------------------------------------------ connection policy

    private fun reconcile() = guard("connection policy") { reconcileInner() }

    private fun reconcileInner() {
        val addr = prefs.deviceAddress
        val a = adapter()
        val wanted = prefs.background || uiVisible
        when {
            pairTarget != null -> {}                                   // pairing owns the link
            addr == null -> { closeGatt(); setLink(LinkState.NO_DEVICE) }
            !hasPermissions() -> { closeGatt(); setLink(LinkState.NO_PERMISSION) }
            a == null || !a.isEnabled -> { closeGatt(); setLink(LinkState.BLUETOOTH_OFF) }
            blocked -> {}
            !wanted -> { if (gatt != null) { log("app closed and background mode off — disconnecting"); closeGatt() }
                         setLink(LinkState.SEARCHING) }
            gatt == null -> connectTo(addr, autoConnect = true)
        }
        LiveService.sync(app)
    }

    private fun connectTo(addr: String, autoConnect: Boolean) {
        val a = adapter() ?: return
        val dev = try { a.getRemoteDevice(addr) } catch (e: Exception) { log("!! bad address $addr"); return }
        setLink(if (autoConnect) LinkState.SEARCHING else LinkState.CONNECTING)
        log(if (autoConnect) "waiting for the recorder ($addr) to come into range…" else "connecting to $addr…")
        gatt = dev.connectGatt(app, autoConnect, gattCb, BluetoothDevice.TRANSPORT_LE,
            BluetoothDevice.PHY_LE_1M_MASK, h)
    }

    private fun closeGatt() {
        val g = gatt ?: return
        gatt = null
        dropLink("closed")
        try { g.disconnect(); g.close() } catch (_: Exception) {}
    }

    /** Clears everything tied to one connection. */
    private fun dropLink(reason: String) {
        cancelHandshake(); cancelUsb()
        writeQueue.clear(); writeBusy = false; rxBuf = ByteArray(0); writeChar = null
        val wasRecording = live?.recording == true
        live?.close(reason); live = null
        bleSync?.linkLost()
        if (bound) {
            bound = false
            _ui.update {
                it.copy(rec = RecUi(lastMessage = if (wasRecording)
                    "Connection lost. The recorder keeps recording — sync later to get the full recording." else null))
            }
        }
    }

    private fun scheduleRetry() {
        cancelRetry()
        val d = RETRY_MS[minOf(retryAttempt, RETRY_MS.size - 1)]
        retryAttempt++
        retryTask = Runnable { retryTask = null; reconcile() }.also { h.postDelayed(it, d) }
    }

    private fun cancelRetry() { retryTask?.let { h.removeCallbacks(it) }; retryTask = null }

    private fun setLink(s: LinkState, detail: String? = null) {
        _ui.update { it.copy(link = it.link.copy(state = s, detail = detail)) }
    }

    private fun requireBound(what: String): Boolean {
        if (!bound) log("!! can't $what — recorder not connected")
        return bound
    }

    // ------------------------------------------------------------------ pairing scan

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) { h.post { onFound(r) } }
        override fun onScanFailed(code: Int) {
            h.post {
                scanning = false
                _ui.update { it.copy(pair = it.pair.copy(scanning = false, error = "Couldn't search for recorders (error $code)")) }
            }
        }
    }

    private fun onFound(r: ScanResult) {
        if (!scanning) return
        val name = r.scanRecord?.deviceName ?: r.device.name ?: return
        val hasService = r.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE_UUID)) == true
        val looksRight = Regex("T150|T240|M2|record", RegexOption.IGNORE_CASE).containsMatchIn(name)
        if (!hasService && !looksRight) return
        val d = FoundDevice(name, r.device.address, r.rssi)
        _ui.update { s ->
            val list = (s.pair.found.filter { it.address != d.address } + d).sortedByDescending { it.rssi }
            s.copy(pair = s.pair.copy(found = list))
        }
    }

    private fun stopScanInternal() {
        scanStop?.let { h.removeCallbacks(it) }; scanStop = null
        if (scanning) {
            scanning = false
            try { adapter()?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
        }
        _ui.update { it.copy(pair = it.pair.copy(scanning = false)) }
    }

    private fun pairFailed(msg: String) {
        log("!! pairing failed: $msg")
        pairTimeout?.let { h.removeCallbacks(it) }; pairTimeout = null
        pairTarget = null
        closeGatt()
        _ui.update { it.copy(pair = it.pair.copy(connectingTo = null, error = msg)) }
        reconcile()
    }

    // ------------------------------------------------------------------ GATT

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            guard("onConnectionStateChange") {
                if (g !== gatt) { g.close(); return }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    log("link up — setting up")
                    setLink(LinkState.CONNECTING)
                    g.requestMtu(517)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    log("disconnected (status $status)")
                    gatt = null
                    val hadBind = bound
                    dropLink("BLE link lost")
                    g.close()
                    if (pairTarget != null) { pairFailed("Couldn't connect to ${pairTarget?.name}. Try again."); return }
                    if (blocked) return
                    if (hadBind) retryAttempt = 0
                    setLink(LinkState.SEARCHING)
                    scheduleRetry()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            guard("onMtuChanged") {
                mtuPayload = if (status == BluetoothGatt.GATT_SUCCESS) mtu - 3 else 20
                log("MTU $mtu")
                g.discoverServices()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            guard("onServicesDiscovered") {
                val svc = g.getService(SERVICE_UUID)
                val w = svc?.getCharacteristic(WRITE_UUID)
                val n = svc?.getCharacteristic(NOTIFY_UUID)
                if (status != BluetoothGatt.GATT_SUCCESS || w == null || n == null) {
                    log("!! recorder service not found (status $status)")
                    if (pairTarget != null) pairFailed("That device isn't a supported recorder.")
                    else g.disconnect()
                    return
                }
                writeChar = w
                g.setCharacteristicNotification(n, true)
                val cccd = n.getDescriptor(CCCD_UUID)
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            guard("onDescriptorWrite") {
                if (status != BluetoothGatt.GATT_SUCCESS) { log("!! notify enable failed $status"); g.disconnect(); return }
                handshakeTimeout = Runnable {
                    log("!! no handshake from the recorder in time")
                    gatt?.disconnect()
                }.also { h.postDelayed(it, HANDSHAKE_TIMEOUT_MS) }
            }
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            route(c.value?.copyOf() ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            route(value)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log("!! write failed $status")
            writeBusy = false; drainWriteQueue()
        }
    }

    /** Runs a callback; an exception is recorded and shown instead of killing the app. */
    private inline fun guard(where: String, f: () -> Unit) {
        try { f() } catch (e: Throwable) {
            val report = CrashLog.record(app, where, e)
            log("!! internal error in $where: $e")
            _ui.update { it.copy(lastCrash = report) }
        }
    }

    /** Bulk sync and live audio take their traffic straight from here; the rest is parsed. */
    private fun route(data: ByteArray) = guard("data from the recorder") { routeInner(data) }

    private fun routeInner(data: ByteArray) {
        val s = bleSync
        if (s != null && s.running) { s.onData(data); return }
        if (live?.offer(data) == true) return
        log("RX ${hex(data)}")
        rxBuf += data
        parseLoop()
    }

    // ------------------------------------------------------------------ TX

    private fun frame(cmd: Int, data: ByteArray = ByteArray(0)) = byteArrayOf(HEAD, cmd.toByte(), 0x00) + data

    private fun sendFrame(f: ByteArray, label: String) {
        if (gatt == null || writeChar == null) { log("!! not connected, can't send $label"); return }
        log("TX $label: ${hex(f)}")
        var off = 0
        while (off < f.size) {
            val n = minOf(mtuPayload, f.size - off)
            writeQueue.add(f.copyOfRange(off, off + n)); off += n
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
        if (!g.writeCharacteristic(wc)) { log("!! write rejected"); writeBusy = false }
    }

    // ------------------------------------------------------------------ RX

    private fun parseLoop() {
        while (rxBuf.isNotEmpty()) {
            if (rxBuf[0] != HEAD) { log("!! unexpected data (type 0x%02X), dropping".format(rxBuf[0])); rxBuf = ByteArray(0); return }
            if (rxBuf.size < 3) return
            if (rxBuf[2].toInt() != 0) { log("!! unexpected cmdH, dropping"); rxBuf = ByteArray(0); return }
            val consumed = when (rxBuf[1].toInt() and 0xFF) {
                CMD_HANDSHAKE -> parseHandshake()
                CMD_TIME_SYNC -> fixed(17) { log("clock set on the recorder") }
                CMD_BATTERY -> fixed(4) {
                    val pct = rxBuf[3].toInt() and 0xFF
                    _ui.update { it.copy(link = it.link.copy(device = it.link.device.copy(battery = pct))) }
                }
                CMD_GET_SN -> fixed(21) { setSerial(String(rxBuf, 3, 18)) }
                CMD_UNBIND -> fixed(3) { log("recorder released the pairing") }
                CMD_WIFI_OPEN -> fixed(4) { onWifiOpenResult(rxBuf[3].toInt() and 0xFF) }
                CMD_WIFI_CLOSE -> fixed(3) { onWifiClosedAck() }
                CMD_SOCKET_OK -> fixed(3) { log("WiFi socket connected — the recorder will drop BLE now") }
                CMD_STORAGE_SET -> fixed(4) { onStorageSetAck() }
                CMD_STORAGE_GET -> fixed(4) { onStorageState(rxBuf[3].toInt() and 0xFF) }
                CMD_CAPACITY -> json(3) { onCapacity(it) }
                CMD_TELEMETRY -> json(3) { onTelemetry(it) }
                else -> rxBuf.size
            }
            if (consumed == 0) return
            rxBuf = rxBuf.copyOfRange(consumed, rxBuf.size)
        }
    }

    private inline fun fixed(len: Int, f: () -> Unit): Int {
        if (rxBuf.size < len) return 0
        f(); return len
    }

    private inline fun json(start: Int, f: (JSONObject) -> Unit): Int {
        val end = jsonEnd(rxBuf, start)
        if (end == -1) return 0
        if (end == -2) return rxBuf.size
        try { f(JSONObject(String(rxBuf, start, end - start))) } catch (e: Exception) { log("!! bad JSON: $e") }
        return end
    }

    private fun parseHandshake(): Int {
        if (rxBuf.size < 4) return 0
        return when (val step = rxBuf[3].toInt() and 0xFF) {
            0x00 -> {
                val end = jsonEnd(rxBuf, 4)
                if (end == -1) return 0
                if (end == -2) return rxBuf.size
                try {
                    deviceUuid = JSONObject(String(rxBuf, 4, end - 4)).getString("uuid")
                    val reply = JSONObject()
                        .put("time", System.currentTimeMillis() / 1000)
                        .put("uuid", prefs.appUuid).toString()
                    sendFrame(byteArrayOf(HEAD, CMD_HANDSHAKE.toByte(), 0x00, 0x01) + reply.toByteArray(), "handshake")
                } catch (e: Exception) { log("!! bad hello: $e") }
                end
            }
            0x02 -> {
                if (rxBuf.size < 5) return 0
                val code = rxBuf[4].toInt() and 0xFF
                var consumed = 5
                var info: JSONObject? = null
                if (code == 0x00 && rxBuf.size > 5 && rxBuf[5] == '{'.code.toByte()) {
                    val end = jsonEnd(rxBuf, 5)
                    if (end == -1) return 0
                    if (end > 0) {
                        info = try { JSONObject(String(rxBuf, 5, end - 5)) } catch (_: Exception) { null }
                        consumed = end
                    }
                }
                cancelHandshake()
                if (code == 0x00) onBound(info) else onBindRefused(code)
                consumed
            }
            else -> { log("!! handshake step 0x%02X".format(step)); rxBuf.size }
        }
    }

    private fun onBound(info: JSONObject?) {
        bound = true; blocked = false; retryAttempt = 0
        log("connected and paired ✓")
        wifiSsid = info?.optString("WifiSsid")?.ifEmpty { null }
        val name = info?.optString("name")?.ifEmpty { null }
        pairTarget?.let { t ->
            prefs.deviceAddress = t.address
            prefs.deviceName = name ?: t.name
            prefs.onboarded = true
            pairTarget = null
            _ui.update { it.copy(paired = true) }
            pairTimeout?.let { h.removeCallbacks(it) }; pairTimeout = null
            _ui.update { it.copy(pair = PairUi()) }
        }
        val addr = prefs.deviceAddress ?: ""
        _ui.update {
            it.copy(link = LinkUi(
                state = LinkState.CONNECTED,
                device = it.link.device.copy(
                    name = name ?: prefs.deviceName ?: it.link.device.name,
                    address = addr,
                    serial = info?.optString("SN")?.ifEmpty { null } ?: it.link.device.serial,
                ),
            ))
        }
        live = LiveRecorder(
            dir = recordingsDir,
            log = { log(it) },
            onState = { r ->
                _ui.update { it.copy(rec = r) }
                if (r.phase == RecPhase.IDLE) refreshRecordings()
            },
        )
        if (info?.optString("isAudioRecorded") == "1") {
            log("the recorder is already recording")
            _ui.update { it.copy(rec = RecUi(phase = RecPhase.RECORDING, joinedMidway = true)) }
        }
        // WiFi off is required for live audio; then clock, versions, storage, battery.
        sendFrame(frame(CMD_WIFI_CLOSE), "close WiFi")
        sendTimeSync()
        sendFrame(frame(CMD_TELEMETRY), "versions")
        sendFrame(frame(CMD_CAPACITY), "storage")
        sendFrame(frame(CMD_BATTERY), "battery")
        LiveService.sync(app)
    }

    private fun onBindRefused(code: Int) {
        val msg = when (code) {
            0x01 -> "This recorder is paired with another app. Remove it in that app (for example VocMass), then try again."
            0x04 -> "The recorder took too long to answer."
            else -> "The recorder refused the connection (code %02X).".format(code)
        }
        log("!! bind refused, code 0x%02X".format(code))
        if (pairTarget != null) { pairFailed(msg); return }
        if (code == 0x01) {
            blocked = true
            setLink(LinkState.BLOCKED, msg)
            closeGatt()
        } else gatt?.disconnect()
    }

    private fun sendTimeSync() {
        val t = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
        sendFrame(frame(CMD_TIME_SYNC, t.toByteArray()), "set clock $t")
    }

    private fun setSerial(sn: String) =
        _ui.update { it.copy(link = it.link.copy(device = it.link.device.copy(serial = sn.trim()))) }

    private fun onCapacity(j: JSONObject) {
        val unit = j.optString("unit", "KBytes")
        val mul = if (unit.startsWith("M", ignoreCase = true)) 1024L else 1L
        val total = j.optLong("TotalCapacity", -1).takeIf { it >= 0 }?.times(mul)
        val free = j.optLong("FreeCapacity", -1).takeIf { it >= 0 }?.times(mul)
        _ui.update { it.copy(link = it.link.copy(device = it.link.device.copy(storageTotalKb = total, storageFreeKb = free))) }
    }

    private fun onTelemetry(j: JSONObject) {
        val ble = "%d.%d".format(j.optInt("SoftwareVerson"), j.optInt("SoftwareVersonPatch"))
        val wf = "%d.%d".format(j.optInt("WifiSoftwareVerson"), j.optInt("WifiSoftwareVersonPatch"))
        j.optString("WifiSsid").ifEmpty { null }?.let { wifiSsid = it }
        _ui.update { it.copy(link = it.link.copy(device = it.link.device.copy(fwBle = ble, fwWifi = wf))) }
    }

    // ------------------------------------------------------------------ sync progress

    private fun onSyncProgress(p: SyncUi) {
        if (p.running) {
            _ui.update { it.copy(sync = p.copy(lastSyncedAt = it.sync.lastSyncedAt, lastSummary = it.sync.lastSummary)) }
            return
        }
        if (p.error == null && p.lastSummary != null) {
            prefs.lastSyncedAt = System.currentTimeMillis()
            prefs.lastSyncSummary = p.lastSummary
        }
        _ui.update {
            it.copy(sync = SyncUi(lastSyncedAt = prefs.lastSyncedAt, lastSummary = prefs.lastSyncSummary, error = p.error))
        }
        refreshRecordings()
    }

    // ------------------------------------------------------------------ USB disk + WiFi (diagnostics)

    private fun onWifiClosedAck() {
        if (usbStep == 1) { cancelUsb(); usbEnableStorage() }
    }

    private fun usbEnableStorage() {
        usbStep = 2
        sendFrame(frame(CMD_STORAGE_SET, byteArrayOf(0x00)), "enable storage")
        armUsbTimeout { usbStep = 0; log("!! no reply to enable storage") }
    }

    private fun onStorageSetAck() {
        if (usbStep != 2) return
        cancelUsb(); usbStep = 3
        sendFrame(frame(CMD_STORAGE_GET), "check storage")
        armUsbTimeout { usbStep = 0; log("!! no reply to storage check") }
    }

    private fun onStorageState(code: Int) {
        if (usbStep != 3) return
        cancelUsb(); usbStep = 0
        log(if (code == 0x00) "USB disk ENABLED ✓ — disconnect, then plug the recorder into a computer with a data cable"
            else "!! storage still disabled (0x%02X)".format(code))
    }

    private fun armUsbTimeout(f: () -> Unit) {
        cancelUsb()
        usbTimeout = Runnable { usbTimeout = null; f() }.also { h.postDelayed(it, USB_STEP_MS) }
    }

    private fun cancelUsb() { usbTimeout?.let { h.removeCallbacks(it) }; usbTimeout = null }

    private fun onWifiOpenResult(code: Int) {
        val mode = wifiMode
        wifiMode = 0
        log("WiFi open result 0x%02X".format(code))
        if (mode == 0) return
        if (code != 0) { log("!! recorder refused to open WiFi (busy with its card)"); return }
        val ssid = wifiSsid ?: return
        val pass = (deviceUuid ?: "").take(8)
        log("recorder reports hotspot \"$ssid\" up, password \"$pass\"")
        if (mode == 2) { log("join it in Settings > WiFi, then use Socket connect"); return }
        startWifi(manual = false, settle = true)
    }

    private fun startWifi(manual: Boolean, settle: Boolean) {
        val s = WifiSession(app, recordingsDir, wifiSsid ?: "", (deviceUuid ?: "").take(8), manual,
            log = { log(it) }, onFinish = { h.post { wifi = null; refreshRecordings() } })
        wifi = s
        s.start(settle)
    }

    private fun cancelHandshake() { handshakeTimeout?.let { h.removeCallbacks(it) }; handshakeTimeout = null }

    // ------------------------------------------------------------------ helpers

    private val logBuf = ArrayDeque<String>()

    fun log(msg: String) {
        Log.d(TAG, msg)
        val line = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date()) + "  " + msg
        val snap = synchronized(logBuf) {
            logBuf.addLast(line)
            while (logBuf.size > LOG_MAX) logBuf.removeFirst()
            logBuf.toList()
        }
        _ui.update { it.copy(log = snap) }
        SupportLink.onLog(line)
    }

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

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
