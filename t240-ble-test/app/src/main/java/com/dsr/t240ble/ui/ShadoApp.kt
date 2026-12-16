package com.dsr.t240ble.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dsr.t240ble.AppUi
import com.dsr.t240ble.FoundDevice
import com.dsr.t240ble.LinkState
import com.dsr.t240ble.RecPhase
import com.dsr.t240ble.Recording

/** Everything a screen can ask for. Defaults are no-ops so previews and tests need no wiring. */
class Actions(
    val requestPermissions: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val enableBluetooth: () -> Unit = {},
    val finishWelcome: () -> Unit = {},
    val startScan: () -> Unit = {},
    val stopScan: () -> Unit = {},
    val pair: (FoundDevice) -> Unit = {},
    val startRec: () -> Unit = {},
    val stopRec: () -> Unit = {},
    val pauseRec: () -> Unit = {},
    val resumeRec: () -> Unit = {},
    val startSync: () -> Unit = {},
    val stopSync: () -> Unit = {},
    val setBackground: (Boolean) -> Unit = {},
    val retry: () -> Unit = {},
    val unpair: () -> Unit = {},
    val share: (Recording) -> Unit = {},
    val delete: (Recording) -> Unit = {},
    val usbDisk: () -> Unit = {},
    val wifiHotspot: () -> Unit = {},
    val wifiPull: () -> Unit = {},
    val wifiSocket: () -> Unit = {},
    val wifiStop: () -> Unit = {},
    val sendRaw: (String) -> Unit = {},
    val shareLog: () -> Unit = {},
    val checkUpdate: () -> Unit = {},
    val downloadUpdate: () -> Unit = {},
    val installUpdate: () -> Unit = {},
    val startSupport: (String) -> Unit = {},
    val stopSupport: () -> Unit = {},
    val play: (Recording) -> Unit = {},
    val pause: () -> Unit = {},
    val stopPlay: () -> Unit = {},
    val seek: (Float) -> Unit = {},
)

enum class Tab { HOME, RECORDINGS, SETTINGS }

/**
 * Root of the UI. Decides between onboarding (welcome → permission → pair) and the main
 * app, which has three tabs plus two full-screen pages (pair another recorder, diagnostics).
 */
@Composable
fun ShadoApp(
    s: AppUi,
    a: Actions,
    hasPermission: Boolean,
    permissionDenied: Boolean,
    now: Long,
    startTab: Tab = Tab.HOME,
    startPage: String? = null,
) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    var page by rememberSaveable { mutableStateOf(startPage) }       // "pair" | "diagnostics"
    var pairing by rememberSaveable { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val paired = s.paired
        when {
            !paired && !s.onboarded -> WelcomeScreen(onStart = a.finishWelcome)
            !hasPermission -> PermissionScreen(permissionDenied, a.requestPermissions, a.openAppSettings)
            !paired -> PairScreen(s.pair, a.startScan, a.stopScan, onPick = a.pair, onBack = null,
                report = s.lastCrash, onShareReport = a.shareLog)
            page == "pair" -> {
                BackHandler { page = null }
                // Close once the new recorder is paired and connected.
                LaunchedEffect(s.link.state, s.pair.connectingTo) {
                    if (pairing && s.pair.connectingTo == null && s.link.state == LinkState.CONNECTED) {
                        pairing = false; page = null
                    }
                }
                PairScreen(s.pair, a.startScan, a.stopScan, onPick = { pairing = true; a.pair(it) }, onBack = { page = null })
            }
            page == "diagnostics" -> {
                BackHandler { page = null }
                DiagnosticsScreen(s, a, onBack = { page = null })
            }
            else -> MainTabs(s, a, now, tab, onTab = { tab = it }, onPage = { page = it })
        }
    }
}

@Composable
private fun MainTabs(s: AppUi, a: Actions, now: Long, tab: Tab, onTab: (Tab) -> Unit, onPage: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.background,
        bottomBar = {
            NavigationBar(containerColor = cs.surfaceContainerLow, tonalElevation = androidx.compose.ui.unit.Dp(0f)) {
                val colors = NavigationBarItemDefaults.colors(indicatorColor = cs.primaryContainer)
                NavigationBarItem(
                    selected = tab == Tab.HOME, onClick = { onTab(Tab.HOME) }, colors = colors,
                    icon = {
                        BadgedBox(badge = { if (s.rec.phase == RecPhase.RECORDING) Badge(containerColor = LocalStatus.current.record) }) {
                            Icon(Icons.Rounded.Home, null)
                        }
                    },
                    label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = tab == Tab.RECORDINGS, onClick = { onTab(Tab.RECORDINGS) }, colors = colors,
                    icon = { Icon(Icons.Rounded.GraphicEq, null) }, label = { Text("Recordings") },
                )
                NavigationBarItem(
                    selected = tab == Tab.SETTINGS, onClick = { onTab(Tab.SETTINGS) }, colors = colors,
                    icon = { Icon(Icons.Rounded.Settings, null) }, label = { Text("Settings") },
                )
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(tab, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tab") { t ->
                when (t) {
                    Tab.HOME -> HomeScreen(s, a, now, pad)
                    Tab.RECORDINGS -> RecordingsScreen(s, a, now, pad)
                    Tab.SETTINGS -> SettingsScreen(s, a, pad, onPairNew = { onPage("pair") }, onDiagnostics = { onPage("diagnostics") })
                }
            }
        }
    }
}
