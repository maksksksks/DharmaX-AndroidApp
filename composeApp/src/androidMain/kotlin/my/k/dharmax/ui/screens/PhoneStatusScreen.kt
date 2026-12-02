package my.k.dharmax.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.phone.PhoneStatusProvider
import my.k.dharmax.phone.PhoneStatusSettings
import my.k.dharmax.sync.WatchSyncCoordinator

@Composable
fun PhoneStatusScreen(
    watchSync: WatchTimeSync,
    phoneStatus: PhoneStatusProvider,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
) {
    var snapshot by remember { mutableStateOf(phoneStatus.currentSnapshot()) }
    val context = LocalContext.current
    // Автоотправку ведёт фоновая синхронизация (WatchSyncCoordinator); здесь только переключатель, по умолчанию включён
    var autoSend by remember { mutableStateOf(PhoneStatusSettings.autoSend(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            snapshot = phoneStatus.currentSnapshot()
            delay(3000)
        }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Статус телефона", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(24.dp))

        StatusRow(
            "Батарея",
            if (snapshot.batteryPercent >= 0) "${snapshot.batteryPercent}%${if (snapshot.charging) " (заряжается)" else ""}" else "неизвестно",
        )
        StatusRow("Сигнал", snapshot.signalPercent?.let { "$it%" } ?: "неизвестно (выдайте разрешение «Телефон» приложению)")
        StatusRow("Оператор", snapshot.carrier)

        Spacer(Modifier.height(24.dp))

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Авто-отправка при изменении (сигнал, батарея)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(
                checked = autoSend,
                onCheckedChange = {
                    autoSend = it
                    PhoneStatusSettings.setAutoSend(context, it)
                    if (it) WatchSyncCoordinator.requestPhoneStatusRefresh()
                },
            )
        }

        Spacer(Modifier.height(16.dp))

        Button(
            onClick = { scope.launch { watchSync.sendJson(phoneStatus.buildStatusPacket()) } },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Отправить сейчас") }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}
