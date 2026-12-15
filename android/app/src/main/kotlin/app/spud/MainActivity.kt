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
    private val app get() = application as SpudApp
    private val buds get() = app.buds
    private var opened by mutableStateOf<Sub?>(null)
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
        if (BuildConfig.DEBUG) intent.getStringExtra("demo")?.let { name -> Link.entries.firstOrNull { it.name == name }?.let { buds.startDemo(it); app.power.startDemo() } }
        if (savedInstanceState == null) openFrom(intent) else opened = savedInstanceState.getString("opened")?.let(Sub::valueOf)
        setContent {
            SpudTheme {
                Spud(
                    app, opened, { opened = it }, allow = { permissions.launch(buds.requiredPermissions()) },
                    turnOn = { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
                    openBluetooth = { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("opened", opened?.name) }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); openFrom(intent) }

    /** Battery notifications open the battery screen. */
    private fun openFrom(intent: Intent) {
        if (intent.getStringExtra("open") == "battery") opened = Sub.Battery
        // Debug builds can be fed a reading such as "15,40" to test alerts.
        if (BuildConfig.DEBUG) intent.getStringExtra("level")?.split(",")?.map { Level(it.toInt(), false) }?.let { (l, r) -> app.power.record(Battery(l, r, null)) }
    }

    override fun onStart() { super.onStart(); buds.acquire() }
    override fun onStop() { super.onStop(); buds.release() }
}

private enum class Tab(val title: String, val icon: ImageVector) {
    Home("Home", Icons.Rounded.Headphones), Sound("Sound", Icons.Rounded.GraphicEq), Controls("Controls", Icons.Rounded.TouchApp)
}

/** Screens opened on top of a tab. */
enum class Sub { Battery, Find, EqTest }

@Composable
private fun Spud(app: SpudApp, sub: Sub?, open: (Sub?) -> Unit, allow: () -> Unit, turnOn: () -> Unit, openBluetooth: () -> Unit) {
    val buds = app.buds
    val s by buds.state.collectAsStateWithLifecycle()
    val power by app.power.state.collectAsStateWithLifecycle()
    val found by app.finder.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ready = s.link == Link.Ready && s.noise != null
    LaunchedEffect(Unit) { buds.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(s.link) { if (s.link == Link.Ready) app.finder.saw(locate = true) }
    LaunchedEffect(ready, s.audioHere) { if (ready && s.audioHere == true) BatteryJob.schedule(app) }
    val notify: Notify = { text, action, onAction ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            if (snackbar.showSnackbar(text, action, duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short) == SnackbarResult.ActionPerformed) onAction()
        }
    }
    when (sub ?: Sub.EqTest.takeIf { s.eqTest != null }) { // A running test always comes back.
        Sub.Battery -> return BatteryScreen(power, s.link == Link.Ready, app.power) { open(null) }
        Sub.Find -> return FindScreen(s, buds, found, app.finder) { open(null) }
        Sub.EqTest -> return EqTestScreen(s, buds, { open(null) }, notify)
        null -> Unit
    }
    BackHandler(ready && tab != Tab.Home) { tab = Tab.Home }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (ready) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Tab.entries.forEach { NavigationBarItem(tab == it, { tab = it }, { Icon(it.icon, null) }, label = { Text(it.title) }) }
            }
        },
    ) { inner ->
        if (!ready) return@Scaffold ConnectScreen(s.link, allow, turnOn, buds::pair, buds::start, openBluetooth, { open(Sub.Find) }, Modifier.padding(inner))
        val holder = rememberSaveableStateHolder()
        Crossfade(tab, label = "tab") { current ->
            holder.SaveableStateProvider(current) {
                Box(Modifier.padding(inner).fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = 600.dp).padding(horizontal = 16.dp, vertical = 20.dp), Arrangement.spacedBy(14.dp)) {
                        when (current) {
                            Tab.Home -> HomeScreen(s, buds, power, { tab = Tab.Sound }, { open(Sub.Battery) }, openBluetooth, notify)
                            Tab.Sound -> SoundScreen(s, buds, { open(Sub.EqTest) }, notify)
                            Tab.Controls -> BudsScreen(s, buds, { open(Sub.Find) }, openBluetooth)
                        }
                    }
                }
            }
        }
    }
}
