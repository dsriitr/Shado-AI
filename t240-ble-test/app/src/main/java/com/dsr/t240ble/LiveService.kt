package com.dsr.t240ble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the process — and with it the recorder engine — alive with
 * the screen off. It owns no Bluetooth logic; it mirrors [T150.ui] in its notification and
 * offers Stop while a recording is live.
 */
class LiveService : Service() {

    companion object {
        private const val CHANNEL = "live"
        private const val NOTIF_ID = 1
        private const val ACTION_STOP_REC = "stop_rec"
        @Volatile private var running = false

        /** Start or stop the service to match what the engine needs. Safe to call often. */
        fun sync(ctx: Context) {
            val p = T150.prefs
            val want = p.deviceAddress != null && p.background && T150.hasPermissions(ctx)
            try {
                if (want && !running) ctx.startForegroundService(Intent(ctx, LiveService::class.java))
                if (!want && running) ctx.stopService(Intent(ctx, LiveService::class.java))
            } catch (e: Exception) {
                // Android refuses to start a foreground service from the background; the next
                // call from the foreground (opening the app) starts it.
                Log.w("LiveService", "could not change service state: $e")
            }
        }

        private data class Content(val title: String, val text: String, val recording: Boolean)

        private fun content(s: AppUi): Content {
            val rec = s.rec.phase != RecPhase.IDLE
            val text = when {
                s.rec.phase == RecPhase.RECORDING -> "Recording live · ${Format.clock(s.rec.seconds)}"
                s.rec.phase == RecPhase.PAUSED -> "Recording paused · ${Format.clock(s.rec.seconds)}"
                s.sync.running -> "Syncing recordings" +
                    if (s.sync.fileCount > 0) " · ${s.sync.fileIndex} of ${s.sync.fileCount}" else ""
                else -> when (s.link.state) {
                    LinkState.CONNECTED -> "Connected" + (s.link.device.battery?.let { " · battery $it%" } ?: "")
                    LinkState.CONNECTING -> "Connecting to your recorder…"
                    LinkState.SEARCHING -> "Waiting for your recorder to come into range"
                    LinkState.BLUETOOTH_OFF -> "Bluetooth is off"
                    LinkState.BLOCKED -> "The recorder is paired with another app"
                    else -> "Not connected"
                }
            }
            return Content(s.link.device.name.ifEmpty { "Recorder" }, text, rec)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        T150.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_live), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) }
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_REC) { T150.stopRecording(); return START_STICKY }
        try {
            val n = build(content(T150.ui.value))
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIF_ID, n)
        } catch (e: Throwable) {
            val report = CrashLog.record(this, "the background service", e)
            T150.log("!! background service could not start: $e")
            T150.updateUi { it.copy(lastCrash = report) }
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            scope.launch {
                T150.ui.map { content(it) }.distinctUntilChanged().collect {
                    getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(it))
                }
            }
        }
        return START_STICKY
    }

    private fun build(c: Content): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recorder)
            .setContentTitle(c.title)
            .setContentText(c.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (c.recording) {
            val stop = PendingIntent.getService(
                this, 1, Intent(this, LiveService::class.java).setAction(ACTION_STOP_REC),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val icon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stop)
            b.addAction(Notification.Action.Builder(icon, getString(R.string.stop_recording), stop).build())
        }
        return b.build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
