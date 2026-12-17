package com.dsr.t240ble

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

enum class UpdateState { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, READY, ERROR }

data class UpdateUi(
    val state: UpdateState = UpdateState.IDLE,
    val latestName: String? = null,
    val progress: Float = 0f,
    val message: String? = null,
)

/**
 * In-app updates from GitHub Releases. CI publishes each build as a release tagged
 * `shado-<versionCode>` with the APK attached; this compares that number with the
 * installed versionCode, downloads the APK and hands it to Android's installer.
 */
object Updater {
    private const val RELEASES = "https://api.github.com/repos/dsriitr/Shado-AI/releases/latest"
    private const val QUIET_INTERVAL_MS = 6 * 60 * 60 * 1000L

    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var apkUrl: String? = null
    @Volatile private var lastQuietCheck = 0L

    private fun set(f: (UpdateUi) -> UpdateUi) = T150.updateUi { it.copy(update = f(it.update)) }

    fun installedCode(ctx: Context): Long {
        val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
    }

    fun installedName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /** [quiet]: background check on app start — no spinner, errors ignored, rate-limited. */
    fun check(ctx: Context, quiet: Boolean) {
        val app = ctx.applicationContext
        if (quiet) {
            val now = System.currentTimeMillis()
            if (now - lastQuietCheck < QUIET_INTERVAL_MS) return
            lastQuietCheck = now
        }
        io.execute {
            val busy = T150.ui.value.update.state
            if (busy == UpdateState.DOWNLOADING || busy == UpdateState.READY) return@execute
            if (!quiet) set { UpdateUi(UpdateState.CHECKING) }
            // While GitHub releases aren't flowing, the developer's computer can also serve
            // updates on the local network (same host as Live support, port 8771).
            val lanHost = T150.prefs.supportAddress?.substringBefore(':')?.ifEmpty { null }
            var lanUnreachable = false
            val lan = try { lanLatest() } catch (_: Exception) { lanUnreachable = lanHost != null; null }
            if (lan != null && lan.first > installedCode(app)) {
                apkUrl = lan.third
                T150.log("update available from the local computer: ${lan.second}")
                set { UpdateUi(UpdateState.AVAILABLE, latestName = lan.second) }
                return@execute
            }
            try {
                val c = (URL(RELEASES).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Shado-Android")
                    connectTimeout = 15_000; readTimeout = 15_000
                }
                if (c.responseCode == 404) {
                    set {
                        when {
                            quiet -> UpdateUi()
                            lanUnreachable -> UpdateUi(UpdateState.ERROR, message = "Couldn't reach your computer at $lanHost. Is the phone on the same WiFi? (The address is set in Diagnostics → Live support.)")
                            else -> UpdateUi(UpdateState.UP_TO_DATE)
                        }
                    }
                    return@execute
                }
                if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                val code = j.optString("tag_name").substringAfterLast('-').toLongOrNull() ?: 0L
                val assets = j.optJSONArray("assets")
                val apk = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk") }
                if (apk != null && code > installedCode(app)) {
                    apkUrl = apk.optString("browser_download_url")
                    val name = j.optString("name").ifEmpty { "version $code" }
                    T150.log("update available: $name")
                    set { UpdateUi(UpdateState.AVAILABLE, latestName = name) }
                } else {
                    set {
                        when {
                            quiet -> UpdateUi()
                            lanUnreachable -> UpdateUi(UpdateState.ERROR, message = "Couldn't reach your computer at $lanHost, and there's nothing newer online.")
                            else -> UpdateUi(UpdateState.UP_TO_DATE)
                        }
                    }
                }
            } catch (e: Exception) {
                T150.log("!! update check failed: $e")
                set { if (quiet) UpdateUi() else UpdateUi(UpdateState.ERROR, message = "Couldn't check for updates. Check your internet connection.") }
            }
        }
    }

    /** (versionCode, name, apk url) from http://<support host>:8771/latest.json, or null. */
    private fun lanLatest(): Triple<Long, String, String>? {
        val host = T150.prefs.supportAddress?.substringBefore(':')?.ifEmpty { null } ?: return null
        val base = "http://$host:8771/"
        val c = (URL(base + "latest.json").openConnection() as HttpURLConnection).apply {
            connectTimeout = 3_000; readTimeout = 3_000
        }
        if (c.responseCode != 200) return null
        val j = JSONObject(c.inputStream.bufferedReader().readText())
        val code = j.optLong("code", 0)
        val apk = j.optString("apk").ifEmpty { return null }
        return Triple(code, j.optString("name", "Shado 1.0.$code"), base + apk)
    }

    fun download(ctx: Context) {
        val app = ctx.applicationContext
        val url = apkUrl ?: return
        io.execute {
            val name = T150.ui.value.update.latestName
            set { UpdateUi(UpdateState.DOWNLOADING, latestName = name) }
            val out = File(app.cacheDir, "updates").apply { mkdirs() }.let { File(it, "shado-update.apk") }
            try {
                val c = (URL(url).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "Shado-Android")
                    instanceFollowRedirects = true
                    connectTimeout = 15_000; readTimeout = 30_000
                }
                val total = c.contentLengthLong.takeIf { it > 0 }
                var got = 0L; var lastPct = -1
                c.inputStream.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            o.write(buf, 0, n); got += n
                            if (total != null) {
                                val pct = (got * 100 / total).toInt()
                                if (pct != lastPct) { lastPct = pct; set { it.copy(progress = got.toFloat() / total) } }
                            }
                        }
                    }
                }
                if (!sameSigner(app, out)) {
                    set {
                        UpdateUi(UpdateState.ERROR, latestName = name, message =
                            "This update is signed with a different key, so Android won't install it over this " +
                                "copy. Uninstall Shado once, then install the new version from the GitHub release page.")
                    }
                    return@execute
                }
                T150.log("update downloaded (${got / 1024} KB)")
                set { UpdateUi(UpdateState.READY, latestName = name, progress = 1f) }
                install(app)
            } catch (e: Exception) {
                T150.log("!! update download failed: $e")
                set { UpdateUi(UpdateState.ERROR, latestName = name, message = "The download didn't finish. Try again on a better connection.") }
            }
        }
    }

    /** Opens Android's installer. The first time, Android asks to allow installs from Shado. */
    fun install(ctx: Context) {
        val f = File(ctx.cacheDir, "updates/shado-update.apk")
        if (!f.exists()) return
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            set { it.copy(message = "Allow Shado to install updates, then come back and tap Install.") }
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** True unless we can positively tell the APK is signed by a different key. */
    private fun sameSigner(ctx: Context, apk: File): Boolean = try {
        if (Build.VERSION.SDK_INT < 28) true else {
            val pm = ctx.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val mine = pm.getPackageInfo(ctx.packageName, flags).signingInfo?.apkContentsSigners
            val theirs = pm.getPackageArchiveInfo(apk.path, flags)?.signingInfo?.apkContentsSigners
            if (mine == null || theirs == null) true
            else mine.map { it.toCharsString() }.toSet() == theirs.map { it.toCharsString() }.toSet()
        }
    } catch (_: Exception) { true }
}
