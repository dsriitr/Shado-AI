package com.dsr.t240ble

import java.io.File

/** Where the link to the paired recorder stands. */
enum class LinkState {
    NO_DEVICE,        // nothing paired yet
    NO_PERMISSION,    // Bluetooth permission not granted
    BLUETOOTH_OFF,
    SEARCHING,        // waiting for the recorder to come into range
    CONNECTING,       // link up, handshake in progress
    CONNECTED,
    BLOCKED,          // recorder refused us (e.g. paired with another app)
}

data class DeviceInfo(
    val name: String = "",
    val address: String = "",
    val battery: Int? = null,
    val serial: String? = null,
    val fwBle: String? = null,
    val fwWifi: String? = null,
    val storageFreeKb: Long? = null,
    val storageTotalKb: Long? = null,
)

data class LinkUi(
    val state: LinkState = LinkState.NO_DEVICE,
    val detail: String? = null,
    val device: DeviceInfo = DeviceInfo(),
)

enum class RecPhase { IDLE, RECORDING, PAUSED }

data class RecUi(
    val phase: RecPhase = RecPhase.IDLE,
    val seconds: Long = 0,
    val file: String? = null,
    val joinedMidway: Boolean = false,
    val lastMessage: String? = null,
)

data class SyncUi(
    val running: Boolean = false,
    val stage: SyncStage = SyncStage.IDLE,
    val fileIndex: Int = 0,
    val fileCount: Int = 0,
    val fileName: String? = null,
    val bytes: Long = 0,
    val totalBytes: Long = 0,
    val kbPerSec: Double = 0.0,
    val lastSyncedAt: Long? = null,
    val lastSummary: String? = null,
    val error: String? = null,
)

enum class SyncStage { IDLE, PREPARING, LISTING, DOWNLOADING, FINISHING }

data class FoundDevice(val name: String, val address: String, val rssi: Int)

data class PairUi(
    val scanning: Boolean = false,
    val found: List<FoundDevice> = emptyList(),
    val connectingTo: String? = null,
    val error: String? = null,
)

data class Recording(
    val file: File,
    val startedAt: Long?,      // epoch millis, parsed from the device's file name
    val seconds: Long,
    val bytes: Long,
    val partial: Boolean,
)

/** Snapshot of everything the UI draws. Screens are pure functions of this. */
data class AppUi(
    val link: LinkUi = LinkUi(),
    val rec: RecUi = RecUi(),
    val sync: SyncUi = SyncUi(),
    val pair: PairUi = PairUi(),
    val recordings: List<Recording> = emptyList(),
    val background: Boolean = true,
    val onboarded: Boolean = false,
    val paired: Boolean = false,          // a recorder is saved (not: currently connected)
    val lastCrash: String? = null,
    val appVersion: String = "",
    val update: UpdateUi = UpdateUi(),
    val support: SupportUi = SupportUi(),
    val player: PlayerUi = PlayerUi(),
    val log: List<String> = emptyList(),
)
