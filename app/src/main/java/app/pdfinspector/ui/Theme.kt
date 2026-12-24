package app.pdfinspector.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import app.pdfinspector.app.Localized
import app.pdfinspector.core.export.ExportFormat
import app.pdfinspector.core.model.Level

private val Light = lightColorScheme(
    primary = Color(0xFF1B4E8C), onPrimary = Color.White, primaryContainer = Color(0xFFD5E3FA), onPrimaryContainer = Color(0xFF0B2547),
    secondary = Color(0xFF00796B), onSecondary = Color.White, secondaryContainer = Color(0xFFCDEDE8), onSecondaryContainer = Color(0xFF00332D),
    tertiary = Color(0xFFC62828), background = Color(0xFFF7F9FC), surface = Color.White, surfaceVariant = Color(0xFFE7ECF3),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF9DC2F5), onPrimary = Color(0xFF0B2547), primaryContainer = Color(0xFF26446E), onPrimaryContainer = Color(0xFFD5E3FA),
    secondary = Color(0xFF7FD3C6), onSecondary = Color(0xFF00332D), secondaryContainer = Color(0xFF0E4E46), onSecondaryContainer = Color(0xFFCDEDE8),
    tertiary = Color(0xFFFF8A80),
)

@Composable
fun InspectorTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

@Composable
fun levelColor(l: Level): Color {
    val dark = isSystemInDarkTheme()
    return when (l) {
        Level.OK -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
        Level.WARN -> if (dark) Color(0xFFFFB74D) else Color(0xFFB26A00)
        Level.ERROR -> if (dark) Color(0xFFEF9A9A) else Color(0xFFC62828)
        Level.HIGHLIGHT -> if (dark) Color(0xFF90CAF9) else Color(0xFF1565C0)
        Level.MUTED -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
        Level.INFO -> MaterialTheme.colorScheme.onSurface
    }
}

/** File names, sizes and file types keep their own reading direction inside Arabic and Urdu texts. */
@Composable
fun iso(s: String) = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Localized.iso(s) else s

@Composable
fun formatName(f: ExportFormat) = iso(if (f == ExportFormat.XMP) "XMP-XML" else "." + f.ext)
