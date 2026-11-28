package my.k.dharmax.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import my.k.dharmax.ble.BleProtocol
import my.k.dharmax.ble.WatchTimeSync
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class FeedKind(val label: String) { EVENTS("События"), NEWS("Новости") }

private data class FeedItem(val id: String, val title: String, val text: String, val sentAt: Long = System.currentTimeMillis())

@Composable
fun FeedScreen(watchSync: WatchTimeSync, scope: CoroutineScope, modifier: Modifier = Modifier) {
    var kind by remember { mutableStateOf(FeedKind.EVENTS) }
    val eventsSent = remember { mutableStateListOf<FeedItem>() }
    val newsSent = remember { mutableStateListOf<FeedItem>() }

    var title by remember(kind) { mutableStateOf("") }
    var text by remember(kind) { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FeedKind.entries.forEach { item ->
                if (kind == item) {
                    Button(onClick = { kind = item }, modifier = Modifier.weight(1f)) { Text(item.label) }
                } else {
                    OutlinedButton(onClick = { kind = item }, modifier = Modifier.weight(1f)) { Text(item.label) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Заголовок") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Текст") }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))

        Button(
            onClick = {
                val id = "${kind.name.lowercase()}_${System.currentTimeMillis()}"
                val safeTitle = title.ifBlank { if (kind == FeedKind.EVENTS) "Событие" else "Новость" }
                val safeText = text.ifBlank { "Без описания" }
                val payload = if (kind == FeedKind.EVENTS) {
                    BleProtocol.eventNew(id = id, calendarName = "Календарь", title = safeTitle, text = safeText)
                } else {
                    BleProtocol.newsNew(id = id, source = "Новости", title = safeTitle, text = safeText)
                }
                scope.launch { watchSync.sendJson(payload) }
                val list = if (kind == FeedKind.EVENTS) eventsSent else newsSent
                list.add(0, FeedItem(id, safeTitle, safeText))
                title = ""
                text = ""
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Отправить на часы") }

        Spacer(Modifier.height(20.dp))
        Text("Отправлено", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))

        val history = if (kind == FeedKind.EVENTS) eventsSent else newsSent
        if (history.isEmpty()) {
            Text(
                "Пока ничего не отправлено",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(history, key = { it.id }) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(item.title, fontWeight = FontWeight.SemiBold)
                                Text(
                                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(item.sentAt)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(item.text, style = MaterialTheme.typography.bodyMedium)
                            // news_new не имеет пары для удаления в прошивке (только n_del/e_del) —
                            // кнопка отключена для новостей, чтобы не создавать иллюзию рабочей функции.
                            TextButton(
                                onClick = {
                                    scope.launch { watchSync.sendJson(BleProtocol.eventDelete(id = item.id)) }
                                    history.remove(item)
                                },
                                enabled = kind == FeedKind.EVENTS,
                            ) { Text("Удалить с часов") }
                        }
                    }
                }
            }
        }
    }
}