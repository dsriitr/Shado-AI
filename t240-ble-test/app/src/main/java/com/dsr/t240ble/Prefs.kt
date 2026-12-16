package com.dsr.t240ble

import android.content.Context
import java.util.UUID

/** Small persisted settings. The "t240"/"app_uuid" key predates the redesign and is kept so
 *  existing installs keep the UUID the recorder was bound with. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("t240", Context.MODE_PRIVATE)

    val appUuid: String by lazy {
        p.getString("app_uuid", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("app_uuid", it).apply()
        }
    }

    var deviceAddress: String?
        get() = p.getString("device_addr", null)
        set(v) = p.edit().putString("device_addr", v).apply()

    var deviceName: String?
        get() = p.getString("device_name", null)
        set(v) = p.edit().putString("device_name", v).apply()

    var background: Boolean
        get() = p.getBoolean("background", true)
        set(v) = p.edit().putBoolean("background", v).apply()

    var lastSyncedAt: Long?
        get() = p.getLong("last_sync", 0L).takeIf { it > 0 }
        set(v) = p.edit().putLong("last_sync", v ?: 0L).apply()

    var lastSyncSummary: String?
        get() = p.getString("last_sync_summary", null)
        set(v) = p.edit().putString("last_sync_summary", v).apply()

    var supportAddress: String?
        get() = p.getString("support_addr", null)
        set(v) = p.edit().putString("support_addr", v).apply()

    var onboarded: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit().putBoolean("onboarded", v).apply()
}
