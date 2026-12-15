package app.spud.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.spud.*

@Composable
fun HomeScreen(s: BudsState, buds: Buds, power: PowerState, openSound: () -> Unit, openBattery: () -> Unit, openBluetooth: () -> Unit, notify: Notify) {
    Text(s.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    AudioStatus(s.audioHere, openBluetooth)
    Spacer(Modifier.height(2.dp))
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(onClickLabel = "Open battery history", role = Role.Button, onClick = openBattery).padding(vertical = 8.dp)) {
        BatteryHero(s.battery)
        Row(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(power.summary.hoursLeft?.let { "About ${BatteryHistory.duration(it)} left" } ?: "Battery history", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    ScenesSection(s, buds, notify)
    NoiseSection(s, buds)
    Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) {
        ModeTile("Gaming mode", "Less audio delay", Icons.Rounded.SportsEsports, s.gaming == true, Modifier.weight(1f), buds::setGaming)
        ModeTile("Sleep mode", "Touch controls off", Icons.Rounded.Bedtime, s.sleep == true, Modifier.weight(1f), buds::setSleep)
    }
    EqShortcut(s, openSound)
}

@Composable
private fun AudioStatus(here: Boolean?, openBluetooth: () -> Unit) {
    when (here) {
        true -> Text("Audio connected to this phone", color = MaterialTheme.colorScheme.onSurfaceVariant)
        false -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Audio isn’t connected to this phone", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(openBluetooth) { Text("Connect") }
        }
        null -> Unit
    }
}

// MARK: Noise control

@Composable
private fun NoiseSection(s: BudsState, buds: Buds) = Section("Noise control") {
    val noise = s.noise
    Row(Modifier.selectableGroup().height(IntrinsicSize.Max), Arrangement.spacedBy(10.dp)) {
        NoiseTileButton("ANC", Icons.Rounded.NoiseControlOff, noise is Noise.Anc, Modifier.weight(1f)) { buds.setNoise(s.lastAnc) }
        NoiseTileButton("Off", Icons.Rounded.PowerSettingsNew, noise == Noise.Off, Modifier.weight(1f)) { buds.setNoise(Noise.Off) }
        NoiseTileButton("Transparency", Icons.Rounded.Hearing, noise is Noise.Transparency || noise == Noise.Voices, Modifier.weight(1f)) { buds.setNoise(s.lastTransparency) }
    }
    // Options appear only for the mode in use.
    AnimatedContent(
        when (noise) { is Noise.Anc -> 1; is Noise.Transparency, Noise.Voices -> 2; else -> 0 },
        transitionSpec = { fadeIn() togetherWith fadeOut() using SizeTransform(clip = false) }, label = "noise options",
    ) { kind ->
        when (kind) {
            1 -> AncOptions(noise as? Noise.Anc ?: s.lastAnc as Noise.Anc, buds)
            2 -> TransparencyOptions(noise ?: s.lastTransparency, buds)
            else -> Spacer(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun NoiseTileButton(label: String, icon: ImageVector, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) colors.primary else colors.surfaceContainerHigh, label = "tile")
    val content by animateColorAsState(if (selected) colors.onPrimary else colors.onSurface, label = "tile content")
    val corner by animateDpAsState(if (selected) 30.dp else 18.dp, label = "corner")
    Column(
        modifier.fillMaxHeight().heightIn(min = 96.dp).clip(RoundedCornerShape(corner)).background(container)
            .selectable(selected, role = Role.RadioButton) { if (!selected) { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); onClick() } }
            .padding(horizontal = 4.dp, vertical = 14.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(28.dp), content)
        Spacer(Modifier.height(8.dp))
        val style = MaterialTheme.typography.labelLarge
        // With large system text a long label shrinks to fit rather than breaking mid-word.
        Text(label, color = content, style = style, textAlign = TextAlign.Center, maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, style.fontSize, 0.5.sp))
    }
}

@Composable
private fun AncOptions(anc: Noise.Anc, buds: Buds) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
        Scene.entries.chunked(2).forEach { pair ->
            Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
                pair.forEach { scene ->
                    SceneButton(scene, anc.scene == scene, Modifier.weight(1f)) { buds.setNoise(Noise.Anc(scene, anc.level.coerceAtMost(scene.levels))) }
                }
            }
        }
    }
    if (anc.scene.levels > 1) StepPicker("Strength", listOf("Light", "Medium", "Strong"), anc.level) { buds.setNoise(anc.copy(level = it)) }
}

@Composable
private fun SceneButton(scene: Scene, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) colors.secondaryContainer else colors.surfaceContainer, label = "scene")
    Column(
        modifier.fillMaxHeight().clip(MaterialTheme.shapes.medium).background(container)
            .border(1.dp, if (selected) colors.secondary else colors.outlineVariant, MaterialTheme.shapes.medium)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        Arrangement.Center,
    ) {
        Text(scene.title, style = MaterialTheme.typography.labelLarge, color = if (selected) colors.onSecondaryContainer else colors.onSurface)
        Text(scene.note, style = MaterialTheme.typography.bodySmall, color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
    }
}

@Composable
private fun TransparencyOptions(noise: Noise, buds: Buds) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val voices = noise == Noise.Voices
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
            .toggleable(voices, role = Role.Switch) { buds.setNoise(if (it) Noise.Voices else Noise.defaultTransparency) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Enhance voices")
            Text("Makes people near you clearer", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(voices, null)
    }
    if (noise is Noise.Transparency) StepPicker("Level", (1..Noise.LEVELS).map { "$it" }, noise.level) { buds.setNoise(Noise.Transparency(it)) }
}

/** Every choice is visible and one tap away. [selected] counts from 1. */
@Composable
private fun StepPicker(title: String, labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { i, label ->
                SegmentedButton(
                    selected == i + 1, { onSelect(i + 1) }, SegmentedButtonDefaults.itemShape(i, labels.size),
                    Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$title $label" }, icon = {},
                ) { Text(label, maxLines = 1) }
            }
        }
    }
}

// MARK: Modes and equalizer shortcut

@Composable
private fun ModeTile(title: String, note: String, icon: ImageVector, on: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (on) colors.secondaryContainer else colors.surfaceContainer, label = "mode")
    Column(
        modifier.fillMaxHeight().clip(MaterialTheme.shapes.large).background(container)
            .toggleable(on, role = Role.Switch, onValueChange = onChange).padding(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Icon(icon, null, tint = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant)
            Switch(on, null)
        }
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(note, style = MaterialTheme.typography.bodySmall, color = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant)
    }
}

@Composable
private fun EqShortcut(s: BudsState, open: () -> Unit) {
    val eq = s.eq ?: return
    Surface(open, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(18.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Equalizer", style = MaterialTheme.typography.titleMedium)
                Text(eqName(s), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            EqCurve(eq.bands, Modifier.size(96.dp, 40.dp))
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
