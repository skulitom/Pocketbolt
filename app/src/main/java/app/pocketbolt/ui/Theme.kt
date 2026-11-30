package app.pocketbolt.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val dark = darkColorScheme(
    primary = Color(0xFF5FD0A5),
    onPrimary = Color(0xFF05281B),
    primaryContainer = Color(0xFF1D3D31),
    onPrimaryContainer = Color(0xFFBDF2DB),
    secondary = Color(0xFFE0B36A),
    onSecondary = Color(0xFF2E1F04),
    secondaryContainer = Color(0xFF3B2F18),
    onSecondaryContainer = Color(0xFFF6DDB0),
    background = Color(0xFF0E1513),
    onBackground = Color(0xFFE3EAE6),
    surface = Color(0xFF0E1513),
    onSurface = Color(0xFFE3EAE6),
    surfaceVariant = Color(0xFF1C2723),
    onSurfaceVariant = Color(0xFF9DB0A8),
    surfaceContainerLowest = Color(0xFF0A0F0D),
    surfaceContainerLow = Color(0xFF131C19),
    surfaceContainer = Color(0xFF17211E),
    surfaceContainerHigh = Color(0xFF1C2723),
    surfaceContainerHighest = Color(0xFF24312C),
    outline = Color(0xFF4A5C54),
    outlineVariant = Color(0xFF2A3833),
    error = Color(0xFFFF8F7E),
    onError = Color(0xFF3B0A03),
    inverseSurface = Color(0xFF2C3B35),
    inverseOnSurface = Color(0xFFE3EAE6),
    inversePrimary = Color(0xFF5FD0A5),
    errorContainer = Color(0xFF45201A),
    onErrorContainer = Color(0xFFFFD9D2),
)

val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 17.sp)

/** Dark, whatever the phone is set to. */
@Composable
fun PocketboltTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = dark,
        typography = Typography(
            bodyLarge = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp),
            titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
            titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
        ),
        content = content,
    )
}
