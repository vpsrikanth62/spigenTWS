package app.spud.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.spud.*

@Composable
fun BudsScreen(s: BudsState, buds: Buds, openFind: () -> Unit, openBluetooth: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf<TouchKey?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var resetting by rememberSaveable { mutableStateOf(false) }

    Text("Controls", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
    Section("Touch controls") {
        if (s.sleep == true) Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Off while sleep mode is on.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSecondaryContainer)
                TextButton({ buds.setSleep(false) }) { Text("Turn off sleep") }
            }
        }
        TouchKey.entries.groupBy { it.gesture }.forEach { (gesture, keys) ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(gesture, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(10.dp)) {
                    keys.forEach { key -> TouchButton(key, s.touch[key], Modifier.weight(1f)) { editing = key } }
                }
            }
        }
    }
    MicSection(s.micInUse, openBluetooth)
    Section("Device") {
        Column {
            DeviceRow(Icons.Rounded.MyLocation, "Find my buds", "Play a sound or see where they were", openFind)
            DeviceRow(Icons.Rounded.Edit, "Name", s.name) { renaming = true }
            DeviceRow(Icons.Rounded.Bluetooth, "Audio connection", if (s.audioHere == true) "Connected to this phone" else "Open Bluetooth settings", openBluetooth)
            DeviceRow(Icons.Rounded.Memory, "Firmware", s.firmware ?: "Unknown", null)
            DeviceRow(Icons.Rounded.RestartAlt, "Reset to default", "Clears equalizer, touch controls and modes") { resetting = true }
        }
    }

    editing?.let { key -> ActionSheet(key, s.touch[key], { editing = null }) { buds.setTouch(key, it) } }
    if (renaming) NameDialog("Rename earbuds", s.name, "Rename", { renaming = false }, { if (P10.setName(it) == null) "Too long. Try a shorter name." else null }) { buds.rename(it) }
    if (resetting) AlertDialog(
        { resetting = false }, icon = { Icon(Icons.Rounded.RestartAlt, null) }, title = { Text("Reset to default?") },
        text = { Text("This clears the equalizer, touch controls and modes on your earbuds. You may need to pair them again. Equalizers saved in Spud are kept.") },
        confirmButton = { TextButton({ resetting = false; buds.reset() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Reset") } },
        dismissButton = { TextButton({ resetting = false }) { Text("Cancel") } },
    )
}

@Composable
private fun TouchButton(key: TouchKey, action: TouchAction?, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick, modifier.fillMaxHeight().semantics { contentDescription = "${key.gesture}, ${key.side.lowercase()} earbud: ${action?.title ?: "unknown"}" },
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(14.dp).clearAndSetSemantics {}) {
            Text(key.side, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(action?.title ?: "–", style = MaterialTheme.typography.titleMedium, color = if (action == TouchAction.None) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun DeviceRow(icon: ImageVector, title: String, value: String, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).heightIn(min = 60.dp).padding(vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActionSheet(key: TouchKey, current: TouchAction?, close: () -> Unit, choose: (TouchAction) -> Unit) {
    ModalBottomSheet(close, containerColor = MaterialTheme.colorScheme.surfaceContainer, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text("${key.gesture}, ${key.side.lowercase()} earbud", Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            TouchAction.entries.forEach { action ->
                Row(
                    Modifier.fillMaxWidth().selectable(action == current, role = Role.RadioButton) { choose(action); close() }.heightIn(min = 52.dp).padding(horizontal = 24.dp),
                    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                ) {
                    RadioButton(action == current, null)
                    Text(action.title)
                }
            }
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, close: () -> Unit, problem: (String) -> String?, done: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val error = if (text.isBlank()) null else problem(text)
    val valid = text.isNotBlank() && error == null
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun submit() { if (valid) { done(text); close() } }
    AlertDialog(
        close, title = { Text(title) },
        text = {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Name") }, singleLine = true, isError = error != null, supportingText = { error?.let { Text(it) } }, keyboardActions = KeyboardActions(onDone = { submit() }))
        },
        confirmButton = { TextButton(::submit, enabled = valid) { Text(confirm) } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
