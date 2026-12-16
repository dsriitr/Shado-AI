package com.dsr.t240ble

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dsr.t240ble.ui.Actions
import com.dsr.t240ble.ui.ShadoApp
import com.dsr.t240ble.ui.ShadoTheme
import kotlinx.coroutines.delay
import java.io.File

/**
 * Hosts the UI. All recorder logic lives in [T150]; this class only bridges the things that
 * need an Activity: permission prompts, the Bluetooth-enable prompt and the share sheet.
 */
class MainActivity : ComponentActivity() {

    private var hasPermission by mutableStateOf(false)
    private var permissionDenied by mutableStateOf(false)

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPermission = T150.hasPermissions(this)
        permissionDenied = !hasPermission
        T150.onPermissionsChanged()
    }

    private val askBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        T150.init(this)
        hasPermission = T150.hasPermissions(this)

        val actions = Actions(
            requestPermissions = ::requestPermissions,
            openAppSettings = {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            },
            enableBluetooth = {
                try { askBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                catch (_: Exception) { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            },
            finishWelcome = { T150.finishWelcome() },
            startScan = { T150.startPairScan() },
            stopScan = { T150.stopPairScan() },
            pair = { T150.pairWith(it) },
            startRec = { T150.startRecording() },
            stopRec = { T150.stopRecording() },
            pauseRec = { T150.pauseRecording() },
            resumeRec = { T150.resumeRecording() },
            startSync = { T150.startSync() },
            stopSync = { T150.stopSync() },
            setBackground = { T150.setBackground(it) },
            retry = { T150.retry() },
            unpair = { T150.unpair() },
            share = ::shareAudio,
            delete = { T150.delete(it) },
            usbDisk = { T150.enableUsbDisk() },
            wifiHotspot = { T150.wifiPull(hotspotOnly = true) },
            wifiPull = { T150.wifiPull(hotspotOnly = false) },
            wifiSocket = { T150.wifiSocketManual() },
            wifiStop = { T150.wifiAbort() },
            sendRaw = { T150.sendRaw(it) },
            shareLog = ::shareLog,
            checkUpdate = { Updater.check(this, quiet = false) },
            downloadUpdate = { Updater.download(this) },
            installUpdate = { Updater.install(this) },
            startSupport = { SupportLink.start(it) },
            stopSupport = { SupportLink.stop() },
            play = { Player.play(it.file) },
            pause = { Player.pause() },
            stopPlay = { Player.stop() },
            seek = { Player.seek(it) },
        )

        setContent {
            val s by T150.ui.collectAsStateWithLifecycle()
            val now by produceState(System.currentTimeMillis()) {
                while (true) { delay(30_000); value = System.currentTimeMillis() }
            }
            ShadoTheme {
                ShadoApp(s, actions, hasPermission, permissionDenied, now)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hasPermission = T150.hasPermissions(this)
        T150.setUiVisible(true)
        T150.readBattery()
        T150.refreshRecordings()
        LiveService.sync(this)
        Updater.check(this, quiet = true)
    }

    override fun onStop() {
        T150.setUiVisible(false)
        super.onStop()
    }

    private fun requestPermissions() {
        val perms = T150.requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        askPermissions.launch(perms.toTypedArray())
    }

    private fun share(file: File, mime: String, subject: String) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    /** Shares a recording as a standard WAV (converted in the background) anyone can play. */
    private fun shareAudio(r: Recording) {
        val name = r.file.nameWithoutExtension.replace(".live-partial", "-partial") + ".wav"
        val out = File(File(cacheDir, "share").apply { mkdirs() }, name)
        android.widget.Toast.makeText(this, "Preparing audio…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            try {
                RecorderAudio.toWav(r.file, out)
                runOnUiThread { share(out, "audio/wav", name) }
            } catch (e: Exception) {
                T150.log("!! could not convert ${r.file.name}: $e")
                runOnUiThread { android.widget.Toast.makeText(this, "Couldn't prepare that recording", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun shareLog() {
        val dir = File(cacheDir, "logs").apply { mkdirs() }
        val f = File(dir, "shado-log.txt")
        val s = T150.ui.value
        f.writeText((s.lastCrash?.let { "=== LAST CRASH ===\n$it\n=== LOG ===\n" } ?: "") + s.log.joinToString("\n"))
        share(f, "text/plain", "Shado connection log")
    }
}
