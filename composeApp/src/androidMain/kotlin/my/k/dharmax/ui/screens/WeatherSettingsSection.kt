package my.k.dharmax.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import my.k.dharmax.sync.WatchSyncCoordinator
import my.k.dharmax.weather.GeoPlace
import my.k.dharmax.weather.GeoSearch
import my.k.dharmax.weather.WeatherSettings

/**
 * Погода: ключ API Яндекс Погоды, выбор локации по названию (без GPS) и последние 5 локаций для быстрого выбора.
 */
@Composable
fun WeatherSettingsSection(context: Context) {
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(WeatherSettings.apiKey(context)) }
    var current by remember { mutableStateOf(WeatherSettings.current(context)) }
    var history by remember { mutableStateOf(WeatherSettings.history(context)) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<GeoPlace>>(emptyList()) }
    var status by remember { mutableStateOf("") }

    fun choose(place: GeoPlace) {
        WeatherSettings.select(context, place)
        current = place
        history = WeatherSettings.history(context)
        results = emptyList()
        query = ""
        WatchSyncCoordinator.requestWeatherRefresh()
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(16.dp))
        Text("Погода (Яндекс Погода)", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))

        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("Ключ API (X-Yandex-Weather-Key)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = {
                WeatherSettings.setApiKey(context, apiKey)
                WatchSyncCoordinator.requestWeatherRefresh()
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Сохранить ключ") }

        Spacer(Modifier.height(12.dp))
        Text("Локация: ${current?.name ?: "не выбрана"}", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Город") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    val q = query
                    scope.launch {
                        status = "Поиск…"
                        val found = withContext(Dispatchers.IO) { runCatching { GeoSearch.search(q) } }
                        results = found.getOrDefault(emptyList())
                        status = when {
                            found.isFailure -> "Ошибка поиска: ${found.exceptionOrNull()?.message}"
                            results.isEmpty() -> "Ничего не найдено"
                            else -> ""
                        }
                    }
                },
                modifier = Modifier.height(56.dp),
            ) { Text("Найти") }
        }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)

        results.forEach { place ->
            OutlinedButton(onClick = { choose(place) }, modifier = Modifier.fillMaxWidth()) { Text(place.name) }
        }

        if (history.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Недавние локации", style = MaterialTheme.typography.bodySmall)
            history.forEach { place ->
                OutlinedButton(onClick = { choose(place) }, modifier = Modifier.fillMaxWidth()) { Text(place.name) }
            }
        }
    }
}
