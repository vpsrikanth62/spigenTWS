package app.spud

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.app.job.*
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PowerState(
    val samples: List<BatterySample> = emptyList(),
    val summary: BatteryHistory.Summary = BatteryHistory.Summary(),
    val alertsOn: Boolean = false,
    val threshold: Int = 20,
)

/** Battery history and alerts. Call on the main thread. */
class Power(private val context: Context) {
    private val prefs = context.getSharedPreferences("power", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "battery.json")
    private val alerts = BatteryAlerts(
        prefs.getStringSet("warned", emptySet()).orEmpty().mapNotNull { n -> Side.entries.firstOrNull { it.name == n } }.toSet(),
        prefs.getBoolean("warnedUneven", false),
    )
    private val _state = MutableStateFlow(PowerState(load(), alertsOn = prefs.getBoolean("alerts", false), threshold = prefs.getInt("threshold", 20)))
    val state: StateFlow<PowerState> = _state.asStateFlow()

    init { refresh() }

    private fun now() = System.currentTimeMillis() / 1000

    fun record(battery: Battery) {
        val sample = BatterySample(now(), battery)
        val updated = BatteryHistory.adding(sample, _state.value.samples)
        if (updated !== _state.value.samples) { _state.update { it.copy(samples = updated) }; save(updated) }
        refresh()
        check(sample)
    }

    fun refresh() = _state.update { it.copy(summary = BatteryHistory.summary(it.samples, now())) }
    fun erase() { file.delete(); _state.update { it.copy(samples = emptyList()) }; refresh() }

    fun setAlerts(on: Boolean) {
        prefs.edit().putBoolean("alerts", on).apply()
        _state.update { it.copy(alertsOn = on) }
        recheck()
    }

    fun setThreshold(value: Int) {
        prefs.edit().putInt("threshold", value).apply()
        _state.update { it.copy(threshold = value) }
        recheck()
    }

    /** A change of setting may make the latest reading worth a warning. */
    private fun recheck() { _state.value.samples.lastOrNull()?.takeIf { now() - it.time < 15 * 60 }?.let(::check) }

    fun canNotify(): Boolean = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    private fun check(sample: BatterySample) {
        if (!_state.value.alertsOn) return
        val message = alerts.check(sample, _state.value.threshold)
        prefs.edit().putStringSet("warned", alerts.warned.map { it.name }.toSet()).putBoolean("warnedUneven", alerts.warnedUneven).apply()
        if (message == null) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Earbud battery", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java).putExtra("open", "battery"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(1, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_tile).setContentTitle(message.title).setContentText(message.body).setContentIntent(open).setAutoCancel(true).build())
    }

    private fun save(list: List<BatterySample>) {
        val json = JSONArray(list.map { JSONArray(listOf(it.time, it.left ?: -1, it.right ?: -1, it.leftCharging, it.rightCharging)) })
        // Written aside first, so an interrupted write cannot lose the history.
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        temp.renameTo(file)
    }

    private fun load(): List<BatterySample> = runCatching {
        val json = JSONArray(file.readText())
        List(json.length()) { json.getJSONArray(it) }.map { a ->
            BatterySample(a.getLong(0), a.getInt(1).takeIf { it >= 0 }, a.getInt(2).takeIf { it >= 0 }, a.getBoolean(3), a.getBoolean(4))
        }
    }.getOrDefault(emptyList())

    /** Debug builds only. */
    fun startDemo() {
        if (!BuildConfig.DEBUG) return
        val samples = listOf(Triple(22.0, 3.5, 100), Triple(14.0, 2.0, 97), Triple(2.6, 2.6, 100)).flatMap { (ago, hours, from) ->
            (0..(hours * 60).toInt() step 8).map { BatterySample(now() - (ago * 3600).toLong() + it * 60, (from - it * 0.21).toInt(), (from - it * 0.16).toInt()) }
        }
        _state.update { it.copy(samples = samples) }
        refresh()
    }

    companion object { private const val CHANNEL = "battery" }
}

/**
 * While the earbuds are connected to this phone, reads their levels about every 15 minutes.
 * The levels are in their Bluetooth advertisement, so this never takes the settings link away
 * from another device.
 */
@SuppressLint("MissingPermission")
class BatteryJob : JobService() {
    private val scope = MainScope()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as SpudApp
        if (app.buds.state.value.link == Link.Ready) return false // Already being recorded.
        scope.launch {
            val battery = withTimeoutOrNull(40_000) { advertisements(this@BatteryJob).first() }
            battery?.let(app.power::record)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { scope.cancel(); return false }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val ID = 1

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(ID) != null) return
            jobs.schedule(JobInfo.Builder(ID, ComponentName(context, BatteryJob::class.java)).setPeriodic(15 * 60_000L).build())
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(ID)

        private fun advertisements(context: Context): Flow<Battery> = callbackFlow {
            val permitted = Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { permitted && it.isEnabled }?.bluetoothLeScanner
            val mine = knownAddresses(context)
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    val data = result.scanRecord?.getManufacturerSpecificData(P10.COMPANY) ?: return
                    if (P10.advertisedAddresses(data).orEmpty().any { it in mine }) P10.advertisedBattery(data)?.let { trySend(it) }
                }
            }
            scanner?.startScan(listOf(ScanFilter.Builder().setManufacturerData(P10.COMPANY, P10.MODEL).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), callback)
            awaitClose { runCatching { scanner?.stopScan(callback) } }
        }
    }
}

/** Audio addresses of the earbuds this app has connected to. */
fun knownAddresses(context: Context): Set<String> = context.getSharedPreferences("spud", Context.MODE_PRIVATE).getStringSet("addresses", emptySet()).orEmpty()

/** Starts and stops background readings as the earbuds come and go. */
class AudioLinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        @Suppress("DEPRECATION") val device: BluetoothDevice = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
        if (device.address.uppercase() !in knownAddresses(context)) return
        (context.applicationContext as SpudApp).finder.saw()
        if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED) BatteryJob.schedule(context) else if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) BatteryJob.cancel(context)
    }
}
