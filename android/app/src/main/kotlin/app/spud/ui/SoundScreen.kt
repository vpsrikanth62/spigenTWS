package app.spud.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.spud.*
import kotlin.math.abs
import kotlin.math.roundToInt

fun eqName(s: BudsState): String {
    val eq = s.eq ?: return ""
    return Preset.builtIn.firstOrNull { it.eq.id == eq.id }?.name
        ?: s.saved.firstOrNull { it.bands == eq.bands }?.name
        ?: Preset.tuned.firstOrNull { it.eq == eq }?.name
        ?: "Custom"
}

@Composable
fun SoundScreen(s: BudsState, buds: Buds, findEq: () -> Unit, notify: Notify) {
    Text("Sound", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    val eq = s.eq ?: return
    FindEqBanner(findEq)
    val name = eqName(s)
    val mine = s.saved.firstOrNull { eq.id == Eq.CUSTOM && it.bands == eq.bands }
    val unsaved = name == "Custom"
    var naming by rememberSaveable { mutableStateOf(false) }

    Section(name, trailing = {
        if (unsaved) FilledTonalButton({ naming = true }) { Text("Save") }
        if (mine != null) TextButton({
            val before = s.saved
            buds.deleteEq(mine)
            notify("Deleted ${mine.name}", "Undo") { buds.restoreEq(before) }
        }) { Text("Delete") }
    }) {
        val note = (Preset.tuned + Preset.builtIn).firstOrNull { it.name == name }?.note
        Text(
            note ?: if (mine != null) "Saved by you." else "Your own curve. Save it to keep it in the list.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        )
        EqEditor(eq.bands) { buds.setEq(Eq.custom(it)) }
        Text("Drag a dot to shape the sound.", Modifier.fillMaxWidth(), MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    }

    Section("Tuned for your earbuds") {
        Text("Match the volume when comparing. These play quieter than Default to avoid distortion.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Chips(Preset.tuned.map { it.name }, name) { i -> buds.setEq(Preset.tuned[i].eq) }
    }
    Section("Yours") {
        val lastCustomIsNew = s.saved.none { it.bands == s.lastCustom }
        val names = s.saved.map { it.name } + if (lastCustomIsNew) listOf("Custom") else emptyList()
        Chips(names, name) { i -> buds.setEq(Eq.custom(s.saved.getOrNull(i)?.bands ?: s.lastCustom)) }
    }
    Section("Built in") { Chips(Preset.builtIn.map { it.name }, name) { i -> buds.setEq(Preset.builtIn[i].eq) } }
    s.balance?.let { BalanceSection(it, buds::setBalance) }

    if (naming) {
        val taken = (s.saved.map { it.name } + Preset.tuned.map { it.name } + Preset.builtIn.map { it.name } + "Custom").map { it.lowercase() }
        NameDialog("Save equalizer", "", "Save", { naming = false }, { if (it.trim().lowercase() in taken) "That name is already used." else null }) {
            buds.saveEq(it.trim(), eq.bands)
            notify("Saved ${it.trim()}", null) {}
        }
    }
}

@Composable
private fun Chips(names: List<String>, selected: String, onSelect: (Int) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    names.forEachIndexed { i, name ->
        FilterChip(name == selected, { onSelect(i) }, { Text(name) }, leadingIcon = if (name == selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) }) else null)
    }
}

// MARK: Equalizer curve

private fun curvePath(points: List<Offset>) = Path().apply {
    moveTo(points[0].x, points[0].y)
    points.zipWithNext { a, b -> val mid = (a.x + b.x) / 2; cubicTo(mid, a.y, mid, b.y, b.x, b.y) }
}

@Composable
fun EqCurve(bands: List<Int>, modifier: Modifier) {
    val brush = LocalBudColors.current.curve
    Canvas(modifier.clearAndSetSemantics {}) {
        val pad = 3.dp.toPx()
        val points = bands.mapIndexed { i, v -> Offset(pad + i * (size.width - 2 * pad) / (bands.size - 1), size.height / 2 - v / 8f * (size.height / 2 - pad)) }
        drawPath(curvePath(points), brush, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
    }
}

/**
 * The curve is the control. A drag must start near a dot, so scrolling past the chart never
 * changes the sound. Screen readers get one adjustable slider per band instead.
 */
@Composable
private fun EqEditor(bands: List<Int>, onCommit: (List<Int>) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val commit by rememberUpdatedState(onCommit)
    var draft by remember(bands) { mutableStateOf(bands) }
    var active by remember { mutableIntStateOf(-1) }
    val colors = MaterialTheme.colorScheme
    val brush = LocalBudColors.current.curve

    Column {
        Box(Modifier.fillMaxWidth().height(230.dp)) {
            Canvas(
                Modifier.matchParentSize().pointerInput(bands) {
                    val inset = 22.dp.toPx()
                    fun y(v: Int) = size.height / 2f - v / Eq.LIMIT.toFloat() * (size.height / 2f - inset)
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val slot = size.width / draft.size.toFloat()
                        val i = (down.position.x / slot).toInt().coerceIn(draft.indices)
                        if (abs(down.position.y - y(draft[i])) > 34.dp.toPx()) return@awaitEachGesture
                        down.consume()
                        active = i
                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        val grab = down.position.y - y(draft[i])
                        val finished = drag(down.id) { change ->
                            change.consume()
                            val v = ((size.height / 2f - (change.position.y - grab)) / (size.height / 2f - inset) * Eq.LIMIT).roundToInt().coerceIn(-Eq.LIMIT, Eq.LIMIT)
                            if (v != draft[i]) {
                                draft = draft.toMutableList().also { it[i] = v }
                                haptics.performHapticFeedback(if (v == 0) HapticFeedbackType.SegmentTick else HapticFeedbackType.SegmentFrequentTick)
                            }
                        }
                        active = -1
                        if (!finished) draft = bands else if (draft != bands) commit(draft)
                    }
                },
            ) {
                val inset = 22.dp.toPx()
                val slot = size.width / draft.size
                fun y(v: Float) = size.height / 2 - v / Eq.LIMIT * (size.height / 2 - inset)
                listOf(-8f, -4f, 0f, 4f, 8f).forEach { v ->
                    drawLine(colors.outlineVariant, Offset(0f, y(v)), Offset(size.width, y(v)), if (v == 0f) 2.dp.toPx() else 1.dp.toPx())
                }
                val points = draft.mapIndexed { i, v -> Offset(slot * (i + 0.5f), y(v.toFloat())) }
                if (active >= 0) drawLine(colors.onSurfaceVariant, Offset(points[active].x, 0f), Offset(points[active].x, size.height), 1.dp.toPx())
                val curve = curvePath(points)
                val area = Path().apply { addPath(curve); lineTo(points.last().x, y(0f)); lineTo(points.first().x, y(0f)); close() }
                drawPath(area, brush, alpha = 0.16f)
                drawPath(curve, brush, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                points.forEachIndexed { i, p ->
                    drawCircle(colors.surfaceContainer, (if (i == active) 15 else 11).dp.toPx(), p)
                    drawCircle(if (i == active) colors.primary else colors.onSurface, (if (i == active) 12 else 8).dp.toPx(), p)
                }
            }
            Row(Modifier.matchParentSize()) {
                draft.forEachIndexed { i, v ->
                    Box(Modifier.weight(1f).fillMaxHeight().semantics {
                        contentDescription = "${Eq.FREQUENCIES[i]} hertz"
                        stateDescription = "$v decibels"
                        progressBarRangeInfo = ProgressBarRangeInfo(v.toFloat(), -8f..8f, 15)
                        setProgress { target -> commit(draft.toMutableList().also { it[i] = target.roundToInt().coerceIn(-Eq.LIMIT, Eq.LIMIT) }); true }
                    })
                }
            }
        }
        Row(Modifier.clearAndSetSemantics {}) {
            draft.forEachIndexed { i, v ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (v > 0) "+$v" else "$v", style = MaterialTheme.typography.labelLarge, color = if (i == active) colors.primary else colors.onSurface, maxLines = 1)
                    Text(Eq.FREQUENCIES[i], style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

// MARK: Balance

@Composable
private fun BalanceSection(balance: Int, onChange: (Int) -> Unit) {
    val haptics = LocalHapticFeedback.current
    var value by remember(balance) { mutableFloatStateOf(balance.toFloat()) }
    val shown = value.roundToInt()
    val text = when { shown == 50 -> "Centered"; shown < 50 -> "Left ${(50 - shown) * 2}%"; else -> "Right ${(shown - 50) * 2}%" }
    Section("Balance", trailing = { if (balance != 50) TextButton({ onChange(50) }) { Text("Center") } else Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("L"); Slider(
                value, {
                    val snapped = if (abs(it - 50) < 4) 50f else it // Easy to land on the middle.
                    if (snapped == 50f && value != 50f) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    value = snapped
                },
                Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = "Balance"; stateDescription = text },
                valueRange = 0f..100f, onValueChangeFinished = { if (value.roundToInt() != balance) onChange(value.roundToInt()) },
            ); Text("R")
        }
        if (shown != 50) Text(text, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
