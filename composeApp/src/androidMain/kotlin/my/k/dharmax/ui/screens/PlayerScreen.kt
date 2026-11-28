package my.k.dharmax.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.media.MediaControlHandler

@Composable
fun PlayerScreen(
    watchSync: WatchTimeSync,
    mediaHandler: MediaControlHandler,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
) {
    val snapshot by mediaHandler.snapshot.collectAsState()

    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Плеер телефона", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(16.dp))

        if (snapshot.hasActiveSession) {
            Text(snapshot.title.ifBlank { "Без названия" }, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text(snapshot.artist, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(
                "Нет активного плеера. Включите музыку на телефоне — или отправьте тестовое состояние ниже.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(24.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { mediaHandler.skipPrevious() }, enabled = snapshot.hasActiveSession) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "Предыдущий")
            }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                IconButton(onClick = { mediaHandler.togglePlayPause() }, enabled = snapshot.hasActiveSession) {
                    Icon(
                        if (snapshot.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Пауза/Воспроизведение",
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
            IconButton(onClick = { mediaHandler.skipNext() }, enabled = snapshot.hasActiveSession) {
                Icon(Icons.Default.SkipNext, contentDescription = "Следующий")
            }
        }

        Spacer(Modifier.height(32.dp))

        Button(
            onClick = { scope.launch { watchSync.sendJson(mediaHandler.buildStatePacket()) } },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Отправить состояние на часы") }

        Spacer(Modifier.height(8.dp))
        Text(
            "Часы шлют сюда команды play/pause/next/prev (0x10-0x12) — они применяются к активному плееру автоматически.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}