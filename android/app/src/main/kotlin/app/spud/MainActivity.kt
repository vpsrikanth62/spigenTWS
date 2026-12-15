package app.spud

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.spud.ui.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val buds get() = (application as SpudApp).buds
    private var asked = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // After a permanent refusal Android shows no prompt, so send the user to the setting itself.
        if (result.values.any { !it } && buds.requiredPermissions().none(::shouldShowRequestPermissionRationale) && asked)
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        asked = true
        buds.start()
    }
    private val enable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { buds.start() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (BuildConfig.DEBUG) intent.getStringExtra("demo")?.let { name -> Link.entries.firstOrNull { it.name == name }?.let(buds::startDemo) }
        setContent {
            SpudTheme {
                Spud(
                    buds, allow = { permissions.launch(buds.requiredPermissions()) },
                    turnOn = { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
                    openBluetooth = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                )
            }
        }
    }

    override fun onStart() { super.onStart(); buds.acquire() }
    override fun onStop() { super.onStop(); buds.release() }
}

private enum class Tab(val title: String, val icon: ImageVector) {
    Home("Home", Icons.Rounded.Headphones), Sound("Sound", Icons.Rounded.GraphicEq), Controls("Controls", Icons.Rounded.TouchApp)
}

@Composable
private fun Spud(buds: Buds, allow: () -> Unit, turnOn: () -> Unit, openBluetooth: () -> Unit) {
    val s by buds.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ready = s.link == Link.Ready && s.noise != null
    LaunchedEffect(Unit) { buds.messages.collect { snackbar.showSnackbar(it) } }
    BackHandler(ready && tab != Tab.Home) { tab = Tab.Home }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (ready) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Tab.entries.forEach { NavigationBarItem(tab == it, { tab = it }, { Icon(it.icon, null) }, label = { Text(it.title) }) }
            }
        },
    ) { inner ->
        if (!ready) return@Scaffold ConnectScreen(s.link, allow, turnOn, buds::pair, buds::start, openBluetooth, Modifier.padding(inner))
        val holder = rememberSaveableStateHolder()
        Crossfade(tab, label = "tab") { current ->
            holder.SaveableStateProvider(current) {
                Box(Modifier.padding(inner).fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = 600.dp).padding(horizontal = 16.dp, vertical = 20.dp), Arrangement.spacedBy(14.dp)) {
                        when (current) {
                            Tab.Home -> HomeScreen(s, buds, { tab = Tab.Sound }, openBluetooth)
                            Tab.Sound -> SoundScreen(s, buds) { text, action, onAction ->
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    if (snackbar.showSnackbar(text, action, duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short) == SnackbarResult.ActionPerformed) onAction()
                                }
                            }
                            Tab.Controls -> BudsScreen(s, buds, openBluetooth)
                        }
                    }
                }
            }
        }
    }
}
