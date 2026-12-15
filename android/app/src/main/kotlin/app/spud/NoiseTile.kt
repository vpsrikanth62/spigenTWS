package app.spud

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class SpudApp : Application() {
    val power by lazy { Power(this) }
    val buds by lazy { Buds(this).also { it.onBattery = power::record } }
    val finder by lazy { Finder(this) }
}

/** Quick Settings tile: each tap steps through ANC, Transparency and Off without opening the app. */
class NoiseTile : TileService() {
    private val scope = MainScope()
    private val buds get() = (application as SpudApp).buds
    private var listening: Job? = null
    private var working: Job? = null

    override fun onStartListening() {
        listening?.cancel()
        listening = scope.launch { buds.state.collect { if (working?.isActive != true) show(it) } }
    }

    override fun onStopListening() { listening?.cancel() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    override fun onClick() {
        if (working?.isActive == true) return
        working = scope.launch {
            buds.acquire()
            try {
                // These need a person to act, which only the app can ask for.
                if (buds.state.value.link in listOf(Link.NeedsPermission, Link.BluetoothOff)) return@launch openApp()
                render("Connecting…", false)
                val ready = withTimeoutOrNull(9_000) { buds.state.first { it.link == Link.Ready && it.noise != null } }
                if (ready == null) { render("Not connected", false); delay(1_500); return@launch }
                buds.setNoise(
                    when (ready.noise) {
                        is Noise.Anc -> ready.lastTransparency
                        is Noise.Transparency, Noise.Voices -> Noise.Off
                        else -> ready.lastAnc
                    }
                )
                show(buds.state.value)
                delay(700) // Lets the change reach the earbuds before the link may close.
            } finally { buds.release() }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        else startActivityAndCollapse(intent)
    }

    private fun show(s: BudsState) {
        val noise = s.noise.takeIf { s.link == Link.Ready }
        render(
            when (noise) { is Noise.Anc -> "ANC"; is Noise.Transparency, Noise.Voices -> "Transparency"; Noise.Off -> "Off"; null -> "Tap to switch" },
            noise != null && noise != Noise.Off,
        )
    }

    private fun render(text: String, active: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = text else tile.label = text
        tile.updateTile()
    }
}
