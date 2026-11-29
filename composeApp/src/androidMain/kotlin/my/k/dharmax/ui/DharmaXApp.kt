package my.k.dharmax.ui

import android.annotation.SuppressLint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BlePermissions
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.media.MediaControlHandler
import my.k.dharmax.phone.PhoneStatusProvider
import my.k.dharmax.ui.screens.ControlScreen
import my.k.dharmax.ui.screens.FeedScreen
import my.k.dharmax.ui.screens.LogScreen
import my.k.dharmax.ui.screens.PhoneStatusScreen
import my.k.dharmax.ui.screens.PlayerScreen

private enum class AppTab(val title: String, val icon: ImageVector) {
    CONTROL("Часы", Icons.Default.Settings),
    FEED("Лента", Icons.Default.Notifications),
    PLAYER("Плеер", Icons.Default.PlayArrow),
    PHONE("Телефон", Icons.Default.SignalCellularAlt),
    LOGS("Логи", Icons.Default.BugReport),
}

@SuppressLint("MissingPermission")
@Composable
fun DharmaXApp(
    watchSync: WatchTimeSync,
    mediaHandler: MediaControlHandler,
    phoneStatus: PhoneStatusProvider,
) {
    val context = LocalContext.current
    val bleState by watchSync.state.collectAsState()
    val logEntries by watchSync.logEntries.collectAsState()
    val scope = rememberCoroutineScope()

    var currentTab by remember { mutableStateOf(AppTab.CONTROL) }
    var permissionsRequested by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        // READ_PHONE_STATE опционален - без него сигнал в "Статусе телефона" просто
        // отображается как "неизвестно", это не блокирует подключение к часам.
        val requiredGranted = BlePermissions.getRequiredPermissions()
            .filterNot { it == android.Manifest.permission.READ_PHONE_STATE || it == android.Manifest.permission.READ_CALENDAR }
            .all { result[it] == true }
        if (requiredGranted) {
            scope.launch { watchSync.scanAndConnect() }
        }
    }

    LaunchedEffect(Unit) {
        if (!permissionsRequested) {
            permissionsRequested = true
            permissionLauncher.launch(BlePermissions.getRequiredPermissions())
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.title) },
                        label = { Text(tab.title) },
                    )
                }
            }
        },
    ) { padding ->
        when (currentTab) {
            AppTab.CONTROL -> ControlScreen(
                watchSync = watchSync,
                bleState = bleState,
                scope = scope,
                context = context,
                modifier = Modifier.padding(padding),
            )
            AppTab.FEED -> FeedScreen(watchSync = watchSync, scope = scope, modifier = Modifier.padding(padding))
            AppTab.PLAYER -> PlayerScreen(
                watchSync = watchSync,
                mediaHandler = mediaHandler,
                scope = scope,
                modifier = Modifier.padding(padding),
            )
            AppTab.PHONE -> PhoneStatusScreen(
                watchSync = watchSync,
                phoneStatus = phoneStatus,
                scope = scope,
                modifier = Modifier.padding(padding),
            )
            AppTab.LOGS -> LogScreen(watchSync = watchSync, logEntries = logEntries, modifier = Modifier.padding(padding))
        }
    }
}