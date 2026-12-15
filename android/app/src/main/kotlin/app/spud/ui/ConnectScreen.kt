package app.spud.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.spud.Link

/** One screen for everything before the controls: what is happening, why, and a single next step. */
@Composable
fun ConnectScreen(link: Link, allow: () -> Unit, turnOn: () -> Unit, pair: () -> Unit, search: () -> Unit, openBluetooth: () -> Unit, findBuds: () -> Unit, modifier: Modifier) {
    data class Copy(val title: String, val body: String, val steps: List<String> = emptyList(), val button: String? = null, val action: () -> Unit = {}, val second: String? = null)
    val pairSteps = listOf("Put both earbuds in the case and close the lid for 10 seconds.", "Turn off Bluetooth on other devices they connect to.", "Open the lid and take the earbuds out.")
    val copy = when (link) {
        Link.NeedsPermission -> Copy("Let Spud find your earbuds", if (android.os.Build.VERSION.SDK_INT >= 31) "Spud uses Bluetooth to change their settings. It doesn’t track your location." else "On this version of Android, finding Bluetooth devices needs location permission. Spud doesn’t use your location.", button = "Allow access", action = allow)
        Link.BluetoothOff -> Copy("Bluetooth is off", "Turn it on to reach your earbuds.", button = "Turn on Bluetooth", action = turnOn)
        Link.Searching -> Copy("Looking for your earbuds", "Keep them out of the case and close by.")
        Link.Connecting, Link.Ready -> Copy("Connecting", "Found them. Reading your settings.")
        Link.Unpaired -> Copy("Pair these earbuds?", "SA-TW P10 earbuds are nearby but not paired with this phone. If they’re yours:", pairSteps, "Pair with this phone", pair)
        Link.Pairing -> Copy("Pairing", "Accept the request if your phone shows one.")
        Link.PairingFailed -> Copy("Pairing didn’t work", "The earbuds may still be holding on to another device.", pairSteps, "Try again", pair, "Open Bluetooth settings")
        Link.NotFound -> Copy("Can’t find your earbuds", "Check these, then search again:", listOf("The earbuds are out of the case and charged.", "Spud is closed on your Mac.", "The Spigen Audio app is closed."), "Search again", search, "Open Bluetooth settings")
    }
    val busy = link == Link.Searching || link == Link.Connecting || link == Link.Pairing || link == Link.Ready
    Column(modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
            SearchingBuds(busy)
            Spacer(Modifier.height(36.dp))
            Column(Modifier.widthIn(max = 440.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(copy.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Text(copy.body, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            if (copy.steps.isNotEmpty()) Column(Modifier.widthIn(max = 440.dp).padding(top = 20.dp), Arrangement.spacedBy(12.dp)) {
                copy.steps.forEachIndexed { i, step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(if (link == Link.NotFound) "•" else "${i + 1}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                        Text(step)
                    }
                }
            }
        }
        // The action sits at the bottom, under the thumb.
        copy.button?.let { Button(copy.action, Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = 56.dp)) { Text(it, style = MaterialTheme.typography.titleMedium) } }
        if (link == Link.NotFound) TextButton(findBuds, Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) { Text("Find my buds") }
        copy.second?.let { TextButton(openBluetooth, Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) { Text(it) } }
    }
}
