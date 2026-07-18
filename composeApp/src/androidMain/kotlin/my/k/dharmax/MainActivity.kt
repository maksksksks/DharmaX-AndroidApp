package my.k.dharmax

// В начало файла добавляем импорты:
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// === Навигация по вкладкам ===
private enum class AppTab(val title: String, val icon: ImageVector) {
    CONTROL("Управление", Icons.Default.Settings),
    LOGS("Логи", Icons.Default.BugReport)
}


class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Опционально: держать экран включённым
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    WristWatchApp()  // ← Ваш главный Composable
                }
            }
        }
    }
}



// В WristWatchApp() заменяем всю структуру на:
@SuppressLint("MissingPermission")
@Composable
fun WristWatchApp() {
    val context = LocalContext.current
    val watchSync = remember { WatchTimeSync.getInstance(context) }
    val bleState by watchSync.state.collectAsState()
    val logEntries by watchSync.logEntries.collectAsState()
    val scope = rememberCoroutineScope()

    // ★ Состояние текущей вкладки
    var currentTab by remember { mutableStateOf(AppTab.CONTROL) }

    // === Разрешения (без изменений) ===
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

    // === Основной Scaffold с навигацией ===
    Scaffold(
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.title) },
                        label = { Text(tab.title) }
                        // Убрали badge - если нужно, добавьте через отдельную логику
                    )
                }
            }
        }
    ) { paddingValues ->
        // ... остальной код { paddingValues ->
        // ★ Контент в зависимости от вкладки
        when (currentTab) {
            AppTab.CONTROL -> ControlScreen(
                watchSync = watchSync,
                bleState = bleState,
                scope = scope,
                context = context,
                modifier = Modifier.padding(paddingValues)
            )
            AppTab.LOGS -> LogScreen(
                watchSync = watchSync,
                logEntries = logEntries,
                modifier = Modifier.padding(paddingValues)
            )
        }
    }
}

// ★ Карточка статуса (перенесена из старого кода)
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

// ★ Отображение текущего времени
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
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
        .format(java.util.Date())

// ==================== Утилита для разрешений ====================

object BlePermissions {
    fun getRequiredPermissions(): Array<String> {
        val permissions = mutableListOf<String>()

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            permissions.add(android.Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(android.Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }

        // Запрос разрешения на уведомления для Android 13+
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }

        return permissions.toTypedArray()
    }
}

// ==================== Проверка доступа к уведомлениям ====================

//fun isNotificationListenerEnabled(context: Context): Boolean {
//    val packages = android.provider.Settings.Secure.getString(
//        context.contentResolver,
//        "enabled_notification_listeners"
//    )
//    return if (packages != null) {
//        packages.contains(context.packageName)
//    } else {
//        false
//    }
//}


// ★ Экран управления (кнопки, статус, время)
@SuppressLint("MissingPermission")
@Composable
private fun ControlScreen(
    watchSync: WatchTimeSync,
    bleState: WatchTimeSync.BleState,
    scope: CoroutineScope,
    context: Context,
    modifier: Modifier = Modifier
) {
    val isConnected = bleState is WatchTimeSync.BleState.Connected ||
            bleState is WatchTimeSync.BleState.SyncComplete

    Column(
        modifier = modifier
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
                    BleForegroundService.start(context)
                    watchSync.scanAndConnect()
                }
            },
            enabled = !bleState.isActive,
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Text(text = bleState.connectButtonText)
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Кнопка: Синхронизировать время
        Button(
            onClick = { scope.launch { watchSync.syncTime() } },
            enabled = isConnected,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6200EE))
        ) {
            Text(text = "🕐 Синхронизировать время")
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Кнопка: Отключиться
        OutlinedButton(
            onClick = {
                watchSync.disconnect()
                BleForegroundService.stop(context)
            },
            enabled = isConnected || bleState is WatchTimeSync.BleState.Error,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Text(text = "Отключиться")
        }

        // === Проверка доступа к уведомлениям ===
        var isNotificationAccessGranted by remember {
            mutableStateOf(isNotificationListenerEnabled(context))
        }
        val lifecycleOwner = LocalLifecycleOwner.current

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

        // Тестовая кнопка отправки JSON
        Button(
            onClick = {
                scope.launch {
                    val jsonData = org.json.JSONObject().apply {
                        put("id", "test_${System.currentTimeMillis()}")
                        put("app", "DharmaX")
                        put("title", "Тест")
                        put("txt", "Проверка связи 12345")
                        put("ts", System.currentTimeMillis() / 1000)
                    }
                    val payload = org.json.JSONObject().apply {
                        put("t", "n_new")
                        put("d", jsonData)
                    }
                    watchSync.sendJson(payload.toString())
                }
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50))
        ) {
            Text(text = "🧪 Тест: Отправить JSON на часы")
        }

        Spacer(modifier = Modifier.height(24.dp))
        CurrentTimeDisplay()
    }
}

// ★ Экран логов на весь экран
@SuppressLint("MissingPermission")
@Composable
private fun LogScreen(
    watchSync: WatchTimeSync,
    logEntries: List<WatchTimeSync.LogEntry>,
    modifier: Modifier = Modifier
) {
    val lazyListState = rememberLazyListState()
    var autoScrollEnabled by remember { mutableStateOf(true) }

    // Авто-скролл вниз при новых логах (если пользователь не скроллил вверх)
    LaunchedEffect(logEntries.size) {
        if (autoScrollEnabled && logEntries.isNotEmpty()) {
            lazyListState.animateScrollToItem(0)
        }
    }

    // Отслеживаем скролл пользователя
    LaunchedEffect(lazyListState) {
        snapshotFlow { lazyListState.firstVisibleItemIndex }
            .collect { index ->
                autoScrollEnabled = (index == 0)
            }
    }

    // В LogScreen, перед обновлением списка:
    val debouncedLogEntries by remember {
        mutableStateOf(logEntries)
    }.also { state ->
        LaunchedEffect(logEntries.size) {
            // Обновляем не чаще 10 раз в секунду
            delay(100)
            state.value = logEntries.take(500)  // Лимит 500 последних
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF121212))  // Тёмный фон для всего экрана
    ) {
        // === Верхняя панель с заголовком и кнопкой очистки ===
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .background(Color(0xFF1E1E1E), shape = MaterialTheme.shapes.small)
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "📋 Логи с часов",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${logEntries.size} записей",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFB0B0B0)
                )
            }

            // ★ Кнопка очистки (вызывает вашу функцию clearLogs())
            OutlinedButton(
                onClick = { watchSync.clearLogs() },
                enabled = logEntries.isNotEmpty(),
                modifier = Modifier.height(40.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = Color(0xFFFF5252)
                ),
                border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.5f))
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Очистить",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Очистить", style = MaterialTheme.typography.labelMedium)
            }
        }

        // === Список логов на весь оставшийся экран ===
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            reverseLayout = true,
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            if (logEntries.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillParentMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Нет логов.\nПодключите часы для получения логов в реальном времени.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color(0xFF757575),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(logEntries, key = { it.uniqueId }) { entry ->
                    LogItem(entry)
                }
            }
        }

        // === Индикатор авто-скролла (опционально) ===
        if (!autoScrollEnabled && logEntries.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = CircleShape,
                    modifier = Modifier
                        .clickable { autoScrollEnabled = true }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "⬇️ Вниз",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

// ★ Элемент лога (адаптирован под тёмную тему)
@Composable
private fun LogItem(entry: WatchTimeSync.LogEntry) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Время
            Text(
                text = entry.displayTime,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9E9E9E),
                modifier = Modifier.width(72.dp)
            )

            // Уровень (цветной бейдж)
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .background(entry.level.color.copy(alpha = 0.25f), shape = CircleShape)
                    .padding(vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = entry.level.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = entry.level.color,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            // Тег + сообщение
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF81C784),  // светло-зелёный
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = entry.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFE0E0E0),
                    lineHeight = 16.sp
                )
            }
        }
    }
}