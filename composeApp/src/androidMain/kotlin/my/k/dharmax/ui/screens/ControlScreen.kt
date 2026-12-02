package my.k.dharmax.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleForegroundService
import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.sync.NewsSettings
import my.k.dharmax.sync.WatchSyncCoordinator
import my.k.dharmax.notifications.isNotificationListenerEnabled

@Composable
private fun StatusCard(state: WatchTimeSync.BleState) {
    val isPositive = state is WatchTimeSync.BleState.Connected || state is WatchTimeSync.BleState.SyncComplete
    val isError = state is WatchTimeSync.BleState.Error
    val container = when {
        isError -> MaterialTheme.colorScheme.errorContainer
        isPositive -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        isError -> MaterialTheme.colorScheme.onErrorContainer
        isPositive -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = container, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = state.displayMessage,
            modifier = Modifier.padding(16.dp),
            color = content,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun CurrentTimeDisplay() {
    var currentTime by remember { mutableStateOf(formatCurrentTime()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            currentTime = formatCurrentTime()
        }
    }
    Text(
        text = "Время телефона: $currentTime",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun formatCurrentTime(): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())

@SuppressLint("MissingPermission")
@Composable
fun ControlScreen(
    watchSync: WatchTimeSync,
    bleState: WatchTimeSync.BleState,
    scope: CoroutineScope,
    context: Context,
    modifier: Modifier = Modifier,
) {
    val isConnected = bleState is WatchTimeSync.BleState.Connected || bleState is WatchTimeSync.BleState.SyncComplete

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "DharmaX",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(24.dp))
        StatusCard(state = bleState)
        Spacer(Modifier.height(24.dp))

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
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) { Text(bleState.connectButtonText) }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = { scope.launch { watchSync.syncTime() } },
            enabled = isConnected,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) { Text("Синхронизировать время") }

        Spacer(Modifier.height(12.dp))

        OutlinedButton(
            onClick = {
                watchSync.disconnect()
                BleForegroundService.stop(context)
            },
            enabled = isConnected || bleState is WatchTimeSync.BleState.Error,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Отключиться") }

        NotificationAccessRow(context)

        NewsFeedsRow(context)

        WeatherSettingsSection(context)

        Spacer(Modifier.height(20.dp))
        TestPacketsSection(watchSync = watchSync, scope = scope, enabled = isConnected)

        Spacer(Modifier.height(20.dp))
        CurrentTimeDisplay()
    }
}

@Composable
private fun NotificationAccessRow(context: Context) {
    var granted by remember { mutableStateOf(isNotificationListenerEnabled(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = isNotificationListenerEnabled(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Spacer(Modifier.height(12.dp))
    if (!granted) {
        Button(
            onClick = { context.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary),
        ) { Text("Включить доступ к уведомлениям") }
    } else {
        Text(
            "Доступ к уведомлениям разрешён",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** RSS/Atom-ленты для экрана новостей на часах: по одной https-ссылке в строке. */
@Composable
private fun NewsFeedsRow(context: Context) {
    var text by remember { mutableStateOf(NewsSettings.feedsText(context)) }
    Spacer(Modifier.height(12.dp))
    Text(
        "Новости: RSS-ленты (https, по одной в строке, до ${NewsSettings.MAX_FEEDS})",
        style = MaterialTheme.typography.bodySmall,
    )
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    Spacer(Modifier.height(4.dp))
    OutlinedButton(
        onClick = {
            NewsSettings.setFeedsText(context, text)
            WatchSyncCoordinator.requestNewsRefresh()
        },
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) { Text("Сохранить ленты") }
}

/** Кнопки ручной отправки тестовых пакетов каждого типа — для проверки протокола без реальных данных. */
@Composable
private fun TestPacketsSection(watchSync: WatchTimeSync, scope: CoroutineScope, enabled: Boolean) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text("Тестовые пакеты", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        val tests = listOf<Pair<String, () -> String>>(
            "Уведомление" to {
                BleProtocol.notificationNew(
                    id = "test_${System.currentTimeMillis()}",
                    app = "DharmaX",
                    title = "Тест",
                    text = "Проверка связи",
                )
            },
            "Событие" to {
                BleProtocol.eventNew(
                    id = "test_${System.currentTimeMillis()}",
                    calendarName = "Календарь",
                    title = "Встреча",
                    text = "Через 15 минут",
                )
            },
            "Новость" to {
                BleProtocol.newsNew(
                    id = "test_${System.currentTimeMillis()}",
                    source = "Новости",
                    title = "Заголовок",
                    text = "Тестовая новость",
                )
            },
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tests) { (label, buildPacket) ->
                OutlinedButton(onClick = { scope.launch { watchSync.sendJson(buildPacket()) } }, enabled = enabled) {
                    Text(label)
                }
            }
        }
    }
}