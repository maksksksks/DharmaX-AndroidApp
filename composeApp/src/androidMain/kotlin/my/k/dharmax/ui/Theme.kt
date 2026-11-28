package my.k.dharmax.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import my.k.dharmax.ble.WatchTimeSync

// Единая палитра DharmaX: глубокий графит + электрик-фиолетовый акцент.
// Раньше цвета были хардкожены точечно по разным экранам (своя тёмная тема
// только на экране логов, отдельные хексы для карточки статуса) — теперь
// один источник правды для всего приложения.
val DharmaBackground = Color(0xFF0E0F13)
val DharmaSurface = Color(0xFF16171D)
val DharmaSurfaceElevated = Color(0xFF1F212A)
val DharmaPrimary = Color(0xFF7C5CFF)
val DharmaPrimaryVariant = Color(0xFF5B3FE0)
val DharmaOnPrimary = Color(0xFFFFFFFF)
val DharmaSuccess = Color(0xFF34D399)
val DharmaWarning = Color(0xFFF59E0B)
val DharmaError = Color(0xFFEF4444)
val DharmaTextPrimary = Color(0xFFF4F4F6)
val DharmaTextSecondary = Color(0xFF9A9CA8)
val DharmaOutline = Color(0xFF2A2C36)

private val DharmaColorScheme = darkColorScheme(
    primary = DharmaPrimary,
    onPrimary = DharmaOnPrimary,
    secondary = DharmaPrimaryVariant,
    tertiary = DharmaWarning,
    background = DharmaBackground,
    surface = DharmaSurface,
    surfaceVariant = DharmaSurfaceElevated,
    error = DharmaError,
    onBackground = DharmaTextPrimary,
    onSurface = DharmaTextPrimary,
    onSurfaceVariant = DharmaTextSecondary,
    outline = DharmaOutline,
    primaryContainer = DharmaPrimaryVariant,
    onPrimaryContainer = DharmaOnPrimary,
)

private val DharmaTypography = Typography(
    headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 28.sp, letterSpacing = (-0.5).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp),
)

@Composable
fun DharmaXTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DharmaColorScheme,
        typography = DharmaTypography,
        content = content,
    )
}

// Сопоставление уровня лога с цветом вынесено в UI-слой, чтобы BLE-модуль
// не зависел от Compose-типов.
fun WatchTimeSync.LogLevel.toColor(): Color = when (this) {
    WatchTimeSync.LogLevel.ERROR -> DharmaError
    WatchTimeSync.LogLevel.WARN -> DharmaWarning
    WatchTimeSync.LogLevel.INFO -> DharmaSuccess
    WatchTimeSync.LogLevel.DEBUG -> DharmaTextSecondary
}
