package my.k.dharmax

import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    WristWatchApp()
                }
            }
        }
    }
}

// Подавляем предупреждение Lint о разрешениях, так как они запрашиваются
// через permissionLauncher при первом запуске экрана
@SuppressLint("MissingPermission")
@Composable
fun WristWatchApp() {
    val context = LocalContext.current
    val watchSync = remember { WatchTimeSync(context) }
    val bleState by watchSync.state.collectAsState()
    val scope = rememberCoroutineScope()

    // === Разрешения ===
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            scope.launch { watchSync.scanAndConnect() }
        }
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(BlePermissions.getRequiredPermissions())
    }

    // === UI ===
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "⌚ WristWatch",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Time Sync Tool",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(32.dp))

        StatusCard(state = bleState)

        Spacer(modifier = Modifier.height(32.dp))

        // Кнопка: Подключить / Переподключить
        Button(
            onClick = {
                scope.launch {
                    if (watchSync.isConnected) {
                        watchSync.disconnect()
                        delay(300)
                    }
                    watchSync.scanAndConnect()
                }
            },
            enabled = !bleState.isActive,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text(text = bleState.connectButtonText)
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Кнопка: Синхронизировать время
        Button(
            onClick = { scope.launch { watchSync.syncTime() } },
            enabled = watchSync.isConnected,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF6200EE)
            )
        ) {
            Text(text = "🕐 Синхронизировать время")
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Кнопка: Отключиться
        OutlinedButton(
            onClick = { watchSync.disconnect() },
            enabled = bleState !is WatchTimeSync.BleState.Idle &&
                    bleState !is WatchTimeSync.BleState.Scanning,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(text = "Отключиться")
        }

        Spacer(modifier = Modifier.height(24.dp))

        CurrentTimeDisplay()
    }
}

@Composable
private fun StatusCard(state: WatchTimeSync.BleState) {
    val backgroundColor = when (state) {
        is WatchTimeSync.BleState.Error -> Color(0xFFFFEBEE)
        is WatchTimeSync.BleState.Connected,
        is WatchTimeSync.BleState.SyncComplete -> Color(0xFFE8F5E9)
        else -> Color(0xFFF5F5F5)
    }

    val textColor = when (state) {
        is WatchTimeSync.BleState.Error -> Color(0xFFD32F2F)
        is WatchTimeSync.BleState.Connected,
        is WatchTimeSync.BleState.SyncComplete -> Color(0xFF388E3C)
        else -> MaterialTheme.colorScheme.onSurface
    }

    Surface(
        color = backgroundColor,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 2.dp
    ) {
        Text(
            text = state.displayMessage,
            modifier = Modifier.padding(16.dp),
            color = textColor,
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

@Composable
private fun CurrentTimeDisplay() {
    var currentTime by remember { mutableStateOf(formatCurrentTime()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            currentTime = formatCurrentTime()
        }
    }

    Text(
        text = "Телефон: $currentTime",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline
    )
}

private fun formatCurrentTime(): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

// ==================== Утилита для разрешений ====================

object BlePermissions {
    fun getRequiredPermissions(): Array<String> {
        // На Android 12+ нужны новые разрешения BLUETOOTH_SCAN и BLUETOOTH_CONNECT.
        // На более старых версиях нужно разрешение на местоположение для сканирования BLE.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
    }
}