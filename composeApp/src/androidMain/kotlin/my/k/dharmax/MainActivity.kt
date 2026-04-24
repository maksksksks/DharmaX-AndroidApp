package my.k.dharmax

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner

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
    val watchSync = remember { WatchTimeSync.getInstance(context) }
    val bleState by watchSync.state.collectAsState()
    val scope = rememberCoroutineScope()

    // === Разрешения ===
    val permissionsRequested = remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            scope.launch { watchSync.scanAndConnect() }
        }
    }

    LaunchedEffect(Unit) {
        if (!permissionsRequested.value) {
            permissionsRequested.value = true
            permissionLauncher.launch(BlePermissions.getRequiredPermissions())
        }
    }

    LaunchedEffect(Unit) {
        permissionLauncher.launch(BlePermissions.getRequiredPermissions())
    }

    val isConnected = bleState is WatchTimeSync.BleState.Connected ||
            bleState is WatchTimeSync.BleState.SyncComplete

    // === UI ===
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "⌚ DharmaX",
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
                    if (isConnected) {
                        watchSync.disconnect()
                        delay(300)
                    }
                    // ★ ЗАПУСКАЕМ ФОНОВЫЙ СЕРВИС ПЕРЕД ПОДКЛЮЧЕНИЕМ
                    BleForegroundService.start(context)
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
            enabled = isConnected,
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
            onClick = {
                watchSync.disconnect()
                // ★ ОСТАНАВЛИВАЕМ ФОНОВЫЙ СЕРВИС
                BleForegroundService.stop(context)
            },
            enabled = isConnected || bleState is WatchTimeSync.BleState.Error,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text(text = "Отключиться")
        }

        // === Проверка доступа к уведомлениям ===
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        var isNotificationAccessGranted by remember {
            mutableStateOf(isNotificationListenerEnabled(context))
        }

        // ★ Слушаем жизненный цикл: когда возвращаемся из настроек - проверяем снова
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    isNotificationAccessGranted = isNotificationListenerEnabled(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (!isNotificationAccessGranted) {
            Button(
                onClick = {
                    val intent = Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                    context.startActivity(intent)
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800))
            ) {
                Text(text = "⚠️ Включить доступ к уведомлениям")
            }
        } else {
            Text(
                text = "✅ Доступ к уведомлениям разрешен",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF388E3C)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        val testScope = rememberCoroutineScope()

        // ★ ТЕСТОВАЯ КНОПКА ★
        Button(
            onClick = {
                testScope.launch {
                    val bleSync = WatchTimeSync.getInstance(context)

                    // Формируем JSON нового уведомления (как делает WatchNotificationService)
                    val jsonData = org.json.JSONObject().apply {
                        put("id", "test_${System.currentTimeMillis()}") // Случайный ID
                        put("app", "DharmaX")
                        put("title", "Тест")
                        put("txt", "Проверка связи 12345")
                        put("ts", System.currentTimeMillis() / 1000)
                    }

                    val payload = org.json.JSONObject().apply {
                        put("t", "n_new") // Тип пакета: новое уведомление
                        put("d", jsonData)
                    }

                    bleSync.sendJson(payload.toString())
                }
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50)) // Зеленая кнопка
        ) {
            Text(text = "🧪 Тест: Отправить JSON на часы")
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
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        // ★ Запрос разрешения на уведомления для Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        return permissions.toTypedArray()
    }
}