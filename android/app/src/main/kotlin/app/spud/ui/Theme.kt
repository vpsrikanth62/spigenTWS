package app.spud.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colours come from the logo: indigo ground, a lavender left bud and a coral right bud. */
private val Dark = darkColorScheme(
    primary = Color(0xFFFF9B7A), onPrimary = Color(0xFF3B0A14),
    primaryContainer = Color(0xFF5C2036), onPrimaryContainer = Color(0xFFFFDAD3),
    secondary = Color(0xFFCFC8F5), onSecondary = Color(0xFF2A2350),
    secondaryContainer = Color(0xFF3A3170), onSecondaryContainer = Color(0xFFE6E0FF),
    background = Color(0xFF120F26), onBackground = Color(0xFFECE9FA),
    surface = Color(0xFF120F26), onSurface = Color(0xFFECE9FA), onSurfaceVariant = Color(0xFFB4ADD6),
    surfaceContainerLow = Color(0xFF1A1634), surfaceContainer = Color(0xFF1E1A3C), surfaceContainerHigh = Color(0xFF2A2450), surfaceContainerHighest = Color(0xFF352E62),
    outline = Color(0xFF7E76A8), outlineVariant = Color(0xFF3D3668),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
)
private val Light = lightColorScheme(
    primary = Color(0xFFB3234A), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD9DD), onPrimaryContainer = Color(0xFF400014),
    secondary = Color(0xFF4B3BA6), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE4DEFF), onSecondaryContainer = Color(0xFF1A0B5C),
    background = Color(0xFFF5F3FC), onBackground = Color(0xFF1B1732),
    surface = Color(0xFFF5F3FC), onSurface = Color(0xFF1B1732), onSurfaceVariant = Color(0xFF5A5378),
    surfaceContainerLow = Color(0xFFFCFBFF), surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFEBE7F8), surfaceContainerHighest = Color(0xFFE0DBF2),
    outline = Color(0xFF79729A), outlineVariant = Color(0xFFD2CCE8),
)

@Immutable
data class BudColors(val left: Brush, val right: Brush, val empty: Color, val curve: Brush, val leftLine: Color, val rightLine: Color)

val LocalBudColors = staticCompositionLocalOf<BudColors> { error("SpudTheme missing") }

private val Coral = listOf(Color(0xFFFFA24D), Color(0xFFFF3B73))

@Composable
fun SpudTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val buds = BudColors(
        left = Brush.verticalGradient(if (dark) listOf(Color.White, Color(0xFFB9AFEE)) else listOf(Color(0xFF8D80E3), Color(0xFF4B3BA6)), BUD_TOP, BUD_TOP + BUD_HEIGHT),
        right = Brush.verticalGradient(Coral, BUD_TOP, BUD_TOP + BUD_HEIGHT),
        empty = if (dark) Color(0xFF352E62) else Color(0xFFD9D3EE),
        curve = Brush.horizontalGradient(Coral),
        // Chart lines, checked for contrast and colour-blind separation on each background.
        leftLine = if (dark) Color(0xFF8F80EE) else Color(0xFF5B4BC4),
        rightLine = if (dark) Color(0xFFE8604A) else Color(0xFFE0483F),
    )
    val base = Typography()
    CompositionLocalProvider(LocalBudColors provides buds) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            shapes = Shapes(medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(26.dp)),
            typography = base.copy(
                headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
                titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            ),
            content = content,
        )
    }
}
