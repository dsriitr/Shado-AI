package com.dsr.t240ble

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.dsr.t240ble.ui.Actions
import com.dsr.t240ble.ui.ShadoApp
import com.dsr.t240ble.ui.ShadoTheme
import com.dsr.t240ble.ui.Tab
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Renders every screen in its key states to build/outputs/roborazzi/ — the design review.
 * Run with: ./gradlew recordRoborazziDebug
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreensTest {
    @get:Rule val compose = createComposeRule()

    private fun at(s: String) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(s)!!.time
    private val now = at("2026-12-15 16:40")

    private val device = DeviceInfo(
        name = "T150(BLE)", address = "68:38:04:1B:B3:85", battery = 82,
        serial = "351504224120000008", fwBle = "13.9", fwWifi = "1.6",
        storageFreeKb = 57_200_000, storageTotalKb = 60_800_000,
    )
    private val connected = AppUi(
        link = LinkUi(LinkState.CONNECTED, device = device),
        onboarded = true,
        paired = true,
        appVersion = "1.0.104",
        sync = SyncUi(lastSyncedAt = at("2026-12-15 10:42"), lastSummary = "3 new recordings synced"),
    )

    private fun rec(name: String, sec: Long, partial: Boolean = false) = Recording(
        File("/x/$name"), RecordingStore.parseTime(name), sec, sec * 4000, partial,
    )
    private val recordings = listOf(
        rec("R20261215-151200.opus", 1834),
        rec("R20261215-113005.opus", 422, partial = true),
        rec("R20261215-094510.opus", 3912),
        rec("R20261214-174020.opus", 655),
        rec("R20261214-121500.opus", 10800),
        rec("R20261211-083000.opus", 128),
    )

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { ShadoTheme(dark) { content() } }
        compose.mainClock.advanceTimeBy(700)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    private fun app(s: AppUi, tab: Tab = Tab.HOME, page: String? = null, perm: Boolean = true, denied: Boolean = false) =
        @Composable { ShadoApp(s, Actions(), perm, denied, now, startTab = tab, startPage = page) }

    @Test fun t01_welcome() = shot("01_welcome", content = app(AppUi()))
    @Test fun t02_permission() = shot("02_permission", content = app(AppUi(onboarded = true), perm = false))
    @Test fun t03_pair_searching() = shot("03_pair_searching", content = app(AppUi(onboarded = true, pair = PairUi(scanning = true))))
    @Test fun t04_pair_found() = shot("04_pair_found", content = app(AppUi(onboarded = true, pair = PairUi(
        scanning = true,
        found = listOf(FoundDevice("T150(BLE)", "68:38:04:1B:B3:85", -48), FoundDevice("T150(BLE)", "68:38:04:22:10:0A", -74)),
        connectingTo = "68:38:04:1B:B3:85",
    ))))
    @Test fun t05_pair_error() = shot("05_pair_error", content = app(AppUi(onboarded = true, pair = PairUi(
        found = listOf(FoundDevice("T150(BLE)", "68:38:04:1B:B3:85", -52)),
        error = "This recorder is paired with another app. Remove it in that app (for example VocMass), then try again.",
    ))))
    @Test fun t06_home_ready() = shot("06_home_ready", content = app(connected))
    @Test fun t07_home_recording() = shot("07_home_recording", content = app(connected.copy(
        rec = RecUi(RecPhase.RECORDING, seconds = 754, file = "R20261215-162720.opus"))))
    @Test fun t08_home_syncing() = shot("08_home_syncing", content = app(connected.copy(sync = connected.sync.copy(
        running = true, stage = SyncStage.DOWNLOADING, fileIndex = 2, fileCount = 5,
        bytes = 1_900_000, totalBytes = 7_400_000, kbPerSec = 38.0))))
    @Test fun t09_home_searching() = shot("09_home_searching", content = app(connected.copy(
        link = LinkUi(LinkState.SEARCHING, device = device),
        rec = RecUi(lastMessage = "Connection lost. The recorder keeps recording — sync later to get the full recording."))))
    @Test fun t10_home_blocked() = shot("10_home_blocked", content = app(connected.copy(link = LinkUi(LinkState.BLOCKED,
        detail = "This recorder is paired with another app. Remove it in that app (for example VocMass), then try again.",
        device = device))))
    @Test fun t11_recordings() = shot("11_recordings", content = app(connected.copy(recordings = recordings), tab = Tab.RECORDINGS))
    @Test fun t12_recordings_empty() = shot("12_recordings_empty", content = app(connected, tab = Tab.RECORDINGS))
    @Test fun t13_settings() = shot("13_settings", content = app(connected, tab = Tab.SETTINGS))
    @Test fun t14_diagnostics() = shot("14_diagnostics", content = app(connected.copy(log = listOf(
        "16:39:58.120  waiting for the recorder (68:38:04:1B:B3:85) to come into range…",
        "16:40:01.447  link up — setting up", "16:40:01.702  MTU 509",
        "16:40:02.031  RX 01 01 00 00 {\"uuid\":\"560fcdd9-1383-db5a-3ad6-9c3aaaf64962\"}",
        "16:40:02.338  connected and paired ✓", "16:40:02.401  RX 01 09 00 52",
    )), page = "diagnostics"))
    @Test fun t15_home_recording_dark() = shot("15_home_recording_dark", dark = true, content = app(connected.copy(
        rec = RecUi(RecPhase.RECORDING, seconds = 3725, file = "R20261215-153520.opus"))))
    @Test fun t16_recordings_dark() = shot("16_recordings_dark", dark = true, content = app(connected.copy(recordings = recordings), tab = Tab.RECORDINGS))
    @Test fun t18_settings_update() = shot("18_settings_update", content = app(connected.copy(
        update = UpdateUi(UpdateState.DOWNLOADING, latestName = "Shado 1.0.107", progress = 0.42f)), tab = Tab.SETTINGS))
    @Test fun t19_home_update() = shot("19_home_update", content = app(connected.copy(
        update = UpdateUi(UpdateState.AVAILABLE, latestName = "Shado 1.0.107"))))
    @Test fun t20_recordings_playing() = shot("20_recordings_playing", content = app(connected.copy(
        recordings = recordings,
        player = PlayerUi(File("/x/R20261215-094510.opus"), playing = true, positionSec = 1424, durationSec = 3912)), tab = Tab.RECORDINGS))
    @Test fun t17_home_paused() = shot("17_home_paused", content = app(connected.copy(
        rec = RecUi(RecPhase.PAUSED, seconds = 1203, file = "R20261215-160000.opus"))))

}
