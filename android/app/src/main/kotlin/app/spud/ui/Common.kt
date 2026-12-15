package app.spud.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.spud.Battery
import app.spud.Level

@Composable
fun Section(title: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                trailing()
            }
            content()
        }
    }
}

// Bounds of BUD_PATH on its canvas.
private const val BUD_LEFT = 156f
internal const val BUD_TOP = 238f
private const val BUD_WIDTH = 342f
internal const val BUD_HEIGHT = 544f

/** One earbud from the logo, filled from the bottom to [fill] (0 to 1). */
@Composable
fun Bud(fill: Float, right: Boolean, modifier: Modifier = Modifier) {
    val path = remember { PathParser().parsePathString(BUD_PATH).toPath() }
    val colors = LocalBudColors.current
    Canvas(modifier.aspectRatio(BUD_WIDTH / BUD_HEIGHT)) {
        val s = size.width / BUD_WIDTH
        withTransform({
            if (right) scale(-1f, 1f)
            scale(s, s, pivot = androidx.compose.ui.geometry.Offset.Zero)
            translate(-BUD_LEFT, -BUD_TOP)
        }) {
            drawPath(path, colors.empty)
            clipRect(BUD_LEFT, BUD_TOP + BUD_HEIGHT * (1 - fill), BUD_LEFT + BUD_WIDTH, BUD_TOP + BUD_HEIGHT) {
                drawPath(path, if (right) colors.right else colors.left)
            }
        }
    }
}

/** The earbuds double as battery gauges: how full they look is how charged they are. */
@Composable
fun BatteryHero(battery: Battery?) {
    Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.Bottom) {
        Gauge("Left", battery?.left, false)
        Spacer(Modifier.width(28.dp))
        Gauge("Right", battery?.right, true)
    }
    battery?.case?.let { case ->
        Text(
            "Case ${case.percent}%" + if (case.charging) ", charging" else "",
            Modifier.fillMaxWidth().padding(top = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun Gauge(side: String, level: Level?, right: Boolean) {
    val fill by animateFloatAsState((level?.percent ?: 0) / 100f, spring(stiffness = Spring.StiffnessVeryLow), label = "battery")
    val low = level != null && level.percent <= 20 && !level.charging
    val spoken = if (level == null) "$side earbud not reporting battery" else "$side earbud ${level.percent} percent" + (if (level.charging) ", charging" else if (low) ", low" else "")
    Column(Modifier.clearAndSetSemantics { contentDescription = spoken }, horizontalAlignment = Alignment.CenterHorizontally) {
        Bud(fill, right, Modifier.height(132.dp))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (level?.charging == true) Icon(Icons.Rounded.Bolt, null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
            Text(
                level?.let { "${it.percent}%" } ?: "–", style = MaterialTheme.typography.titleLarge,
                color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(if (low) "$side, low" else side, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Breathing earbuds shown while searching. Follows the system's animation setting. */
@Composable
fun SearchingBuds(active: Boolean) {
    val pulse = if (active) rememberInfiniteTransition(label = "search").animateFloat(
        0.15f, 1f, infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "fill",
    ).value else 0f
    Row(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(28.dp)) {
        Bud(pulse, false, Modifier.height(150.dp))
        Bud(pulse, true, Modifier.height(150.dp))
    }
}
