package app.spud

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class Link {
    NeedsPermission, BluetoothOff, Searching, Connecting,
    /** Earbuds are nearby but not paired with this phone. */
    Unpaired, Pairing, PairingFailed, NotFound, Ready
}

data class SavedEq(val name: String, val bands: List<Int>)

data class BudsState(
    val link: Link = Link.Searching,
    val name: String = "SA-TW P10",
    val firmware: String? = null,
    val battery: Battery? = null,
    val noise: Noise? = null,
    val eq: Eq? = null,
    val gaming: Boolean? = null,
    val sleep: Boolean? = null,
    val balance: Int? = null,
    val touch: Map<TouchKey, TouchAction> = emptyMap(),
    val saved: List<SavedEq> = emptyList(),
    val lastCustom: List<Int> = List(Eq.FREQUENCIES.size) { 0 },
    val lastAnc: Noise = Noise.defaultAnc,
    val lastTransparency: Noise = Noise.defaultTransparency,
    /** Whether audio is connected to this phone. Null while unknown. */
    val audioHere: Boolean? = null,
    /** Whether calls and apps can use the earbuds' microphone. Null while unknown. */
    val micInUse: Boolean? = null,
    /** Smoothed signal strength in dBm while it is being tracked. */
    val signal: Double? = null,
    val scenes: List<BudScene> = BudScene.defaults,
    val eqTest: EqTest? = null,
)

/** A Find my EQ session. [playing] is 0 for A (or "before") and 1 for B (or "new"). */
data class EqTest(val finder: EqFinder = EqFinder(), val before: Eq, val playing: Int = 0, val heard: Set<Int> = emptySet()) {
    val curves: Pair<List<Int>, List<Int>> get() = finder.pair ?: EqFinder.matched(before.bands, finder.result)
    val current: List<Int> get() = if (playing == 0) curves.first else curves.second
}

/**
 * Single owner of the link to the earbuds. Call on the main thread only.
 *
 * Changes show at once, are sent, then read back; if the earbuds disagree, their answer wins
 * and [messages] explains. The link is dropped shortly after the last user leaves, so another
 * device running Spud can connect.
 */
@SuppressLint("MissingPermission") // Every entry point goes through start(), which checks.
class Buds(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("spud", Context.MODE_PRIVATE)
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _state = MutableStateFlow(BudsState(saved = loadSaved(), lastCustom = loadCustom(), scenes = loadScenes()))
    val state: StateFlow<BudsState> = _state.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var users = 0
    private var releaseJob: Job? = null
    private var searchJob: Job? = null
    private var retries = 0
    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private var channels = emptyMap<P10.Channel, BluetoothGattCharacteristic>()
    private var addresses = emptyList<String>()
    private var pairing: BluetoothDevice? = null
    private var a2dp: BluetoothProfile? = null
    private var headset: BluetoothProfile? = null
    private var signalJob: Job? = null

    /** Called with each battery reading while connected. */
    var onBattery: (Battery) -> Unit = {}
    private var demo = false

    // MARK: Lifecycle

    /** Registers a user of the link. Balance each call with [release]. */
    fun acquire() {
        users++
        releaseJob?.cancel()
        start()
    }

    fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0) return
        releaseJob?.cancel()
        // Choosing a song in another app is part of the EQ test, so that gets longer.
        releaseJob = scope.launch {
            delay(if (_state.value.eqTest != null) 10 * 60_000L else 10_000L)
            if (_state.value.eqTest != null) { endEqTest(null); delay(1_000) }
            if (_state.value.link != Link.Pairing) shutDown(Link.Searching)
        }
    }

    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun permitted() = requiredPermissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Searches if not already connected. Safe to call repeatedly. */
    fun start() {
        if (demo) return
        if (!permitted()) return setLink(Link.NeedsPermission)
        registerReceiver()
        if (adapter?.isEnabled != true) return setLink(Link.BluetoothOff)
        openAudioProfile()
        if (gatt != null || scanning || _state.value.link == Link.Pairing) return
        retries = 0
        search()
    }

    private fun search() {
        setLink(Link.Searching)
        val scanner = adapter?.bluetoothLeScanner ?: return setLink(Link.BluetoothOff)
        scanning = true
        val filter = ScanFilter.Builder().setManufacturerData(P10.COMPANY, P10.MODEL).build()
        scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        searchJob?.cancel()
        searchJob = scope.launch {
            delay(25_000)
            stopScan()
            if (_state.value.link in listOf(Link.Searching, Link.Connecting)) shutDown(Link.NotFound)
        }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        if (permitted()) adapter?.bluetoothLeScanner?.stopScan(scanCallback)
    }

    private fun shutDown(next: Link) {
        searchJob?.cancel()
        stopScan()
        closeGatt()
        setLink(next)
    }

    private fun closeGatt() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        channels = emptyMap()
        queue.clear()
        inFlight = null
        refreshJobs.values.forEach { it.cancel() }
        refreshJobs.clear()
    }

    private fun setLink(link: Link) = _state.update { it.copy(link = link) }

    // MARK: Finding and pairing

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            scope.launch { found(result) }
        }
        override fun onScanFailed(code: Int) {
            Log.w(TAG, "scan failed $code")
            scope.launch { shutDown(Link.NotFound) }
        }
    }

    private fun found(result: ScanResult) {
        if (!scanning) return
        val data = result.scanRecord?.getManufacturerSpecificData(P10.COMPANY) ?: return
        val found = P10.advertisedAddresses(data) ?: return
        val paired = adapter?.bondedDevices.orEmpty().map { it.address.uppercase() }
        if (found.none { it in paired }) {
            // Never control earbuds that are not the user's. Offer pairing, and keep looking.
            if (_state.value.link == Link.Searching) { addresses = found; setLink(Link.Unpaired) }
            return
        }
        addresses = found
        prefs.edit().putStringSet("addresses", found.toSet()).apply()
        stopScan()
        refreshAudio()
        connect(result.device)
    }

    /** Pairs audio using the address from the advertisement, so the user need not pick the right entry. */
    fun pair() {
        val address = addresses.firstOrNull() ?: return start()
        stopScan()
        searchJob?.cancel()
        val device = adapter?.getRemoteDevice(address) ?: return
        pairing = device
        setLink(Link.Pairing)
        if (!device.createBond()) { pairing = null; return setLink(Link.PairingFailed) }
        searchJob = scope.launch {
            delay(45_000)
            if (_state.value.link == Link.Pairing) { pairing = null; setLink(Link.PairingFailed) }
        }
    }

    private fun connect(device: BluetoothDevice) {
        setLink(Link.Connecting)
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    // MARK: System events

    private var receiverRegistered = false
    private fun registerReceiver() {
        if (receiverRegistered) return
        receiverRegistered = true
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        // System broadcasts still arrive at a receiver that is closed to other apps.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_ON -> if (users > 0) start()
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> { scanning = false; a2dp = null; headset = null; shutDown(Link.BluetoothOff) }
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED, BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> refreshAudio()
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    @Suppress("DEPRECATION") val device: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (device?.address != pairing?.address || pairing == null) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                        BluetoothDevice.BOND_BONDED -> { pairing = null; retries = 0; search() }
                        BluetoothDevice.BOND_NONE -> { pairing = null; searchJob?.cancel(); setLink(Link.PairingFailed) }
                    }
                }
            }
        }
    }

    private fun openAudioProfile() {
        if (a2dp == null) openProfile(BluetoothProfile.A2DP) { a2dp = it }
        if (headset == null) openProfile(BluetoothProfile.HEADSET) { headset = it }
    }

    private fun openProfile(kind: Int, store: (BluetoothProfile?) -> Unit) {
        adapter?.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { store(proxy); refreshAudio() }
            override fun onServiceDisconnected(profile: Int) { store(null) }
        }, kind)
    }

    private fun refreshAudio() {
        if (demo || addresses.isEmpty() || !permitted()) return
        fun BluetoothProfile.hasBuds() = connectedDevices.any { it.address.uppercase() in addresses }
        _state.update { it.copy(audioHere = a2dp?.hasBuds() ?: it.audioHere, micInUse = headset?.hasBuds() ?: it.micInUse) }
    }

    // MARK: Settings

    fun setNoise(mode: Noise) = change(P10.Channel.Command, P10.setNoise(mode)) { it.withNoise(mode) }
    fun setGaming(on: Boolean) = change(P10.Channel.Command, P10.setGaming(on)) { it.copy(gaming = on) }
    fun setSleep(on: Boolean) = change(P10.Channel.Command, P10.setSleep(on)) { it.copy(sleep = on) }
    fun setBalance(value: Int) = change(P10.Channel.Command, P10.setBalance(value)) { it.copy(balance = value) }
    fun setEq(eq: Eq) = change(P10.Channel.Equalizer, eq.bytes) { it.withEq(eq) }
    fun setTouch(key: TouchKey, action: TouchAction) = change(P10.Channel.Touch, key.set(action)) { it.copy(touch = it.touch + (key to action)) }

    fun rename(name: String): Boolean {
        val packet = P10.setName(name) ?: return false
        change(P10.Channel.Command, packet) { it.copy(name = name.trim()) }
        queryNameSoon()
        return true
    }

    fun reset() {
        change(P10.Channel.Command, P10.reset()) { it }
        scope.launch { delay(2_000); readAll() }
    }

    // MARK: Scenes

    /** Applies [scene] and returns what was active before, for undo. */
    fun apply(scene: BudScene): BudScene? {
        val before = currentAsScene("Previous")
        setNoise(scene.noise); setEq(scene.eq); setGaming(scene.gaming); setSleep(scene.sleep)
        return before
    }

    fun currentAsScene(name: String): BudScene? = _state.value.run {
        BudScene(name, noise ?: return null, eq ?: return null, gaming ?: return null, sleep ?: return null)
    }

    fun setScenes(scenes: List<BudScene>) {
        _state.update { it.copy(scenes = scenes) }
        prefs.edit().putString("scenes", JSONArray(scenes.map { it.toJson() }).toString()).apply()
    }

    private fun loadScenes(): List<BudScene> = runCatching {
        val json = JSONArray(prefs.getString("scenes", null))
        List(json.length()) { json.getJSONObject(it) }.mapNotNull(BudScene::fromJson)
    }.getOrDefault(BudScene.defaults)

    // MARK: Find my EQ
    // The user's own equalizer is stored first and put back on the next connection, so quitting
    // or losing the earbuds halfway never leaves a test curve behind.

    fun startEqTest() {
        val eq = _state.value.eq ?: return
        prefs.edit().putString("eqBeforeTest", JSONArray(eq.bytes.ints().toList()).toString()).apply()
        updateTest(EqTest(before = eq), 0)
    }

    fun listen(choice: Int) { _state.value.eqTest?.let { updateTest(it, choice) } }

    fun answerEqTest(answer: EqFinder.Answer) {
        val test = _state.value.eqTest ?: return
        val finder = test.finder.answer(answer)
        updateTest(test.copy(finder = finder, heard = emptySet()), if (finder.isDone) 1 else 0)
    }

    fun backEqTest() { _state.value.eqTest?.let { updateTest(it.copy(finder = it.finder.undo(), heard = emptySet()), 0) } }

    private fun updateTest(test: EqTest, choice: Int) {
        val next = test.copy(playing = choice, heard = test.heard + choice)
        _state.update { it.copy(eqTest = next) }
        setEq(Eq.custom(next.current))
    }

    /** Saves the result as [name] and uses it, or with null puts the old equalizer back. */
    fun endEqTest(name: String?) {
        val test = _state.value.eqTest ?: return
        _state.update { it.copy(eqTest = null) }
        val final = if (name != null) Eq.custom(test.finder.result).also { saveEq(name, it.bands) } else test.before
        if (_state.value.link == Link.Ready) { setEq(final); prefs.edit().remove("eqBeforeTest").apply() }
        else prefs.edit().putString("eqBeforeTest", JSONArray(final.bytes.ints().toList()).toString()).apply()
    }

    private fun resumeOrRestoreEq() {
        _state.value.eqTest?.let { return setEq(Eq.custom(it.current)) }
        val stored = runCatching { JSONArray(prefs.getString("eqBeforeTest", null)) }.getOrNull() ?: return
        Eq.parse(List(stored.length()) { stored.getInt(it) }.toIntArray().toBytes())?.let(::setEq)
        prefs.edit().remove("eqBeforeTest").apply()
    }

    // MARK: Signal strength

    fun trackSignal(on: Boolean) {
        signalJob?.cancel()
        if (demo) return
        _state.update { it.copy(signal = null) }
        if (on) signalJob = scope.launch {
            while (true) {
                if (_state.value.link == Link.Ready) enqueue(Op.Signal) else _state.update { it.copy(signal = null) }
                delay(900)
            }
        }
    }

    fun saveEq(name: String, bands: List<Int>) = persist(_state.value.saved.filterNot { it.name == name } + SavedEq(name, bands))
    fun deleteEq(item: SavedEq) = persist(_state.value.saved - item)
    fun restoreEq(items: List<SavedEq>) = persist(items)

    private fun BudsState.withNoise(mode: Noise) = copy(
        noise = mode,
        lastAnc = if (mode is Noise.Anc) mode else lastAnc,
        lastTransparency = if (mode is Noise.Transparency || mode is Noise.Voices) mode else lastTransparency,
    )

    /** Only hand-made curves are remembered, so "Custom" returns to them after trying a preset. */
    private fun BudsState.withEq(eq: Eq): BudsState {
        val handMade = eqTest == null && !prefs.contains("eqBeforeTest") && eq.id == Eq.CUSTOM && Preset.tuned.none { it.eq == eq } && saved.none { it.bands == eq.bands }
        if (handMade) prefs.edit().putString("custom", JSONArray(eq.bands).toString()).apply()
        return copy(eq = eq, lastCustom = if (handMade) eq.bands else lastCustom)
    }

    private fun change(channel: P10.Channel, data: ByteArray, optimistic: (BudsState) -> BudsState) {
        if (_state.value.link != Link.Ready) return
        _state.update(optimistic)
        if (demo) return
        enqueue(Op.Write(channel, data))
        val target = if (channel == P10.Channel.Command) P10.Channel.Status else channel
        refreshJobs[target]?.cancel()
        refreshJobs[target] = scope.launch {
            delay(450)
            refreshJobs.remove(target)
            verifying += target
            enqueue(Op.Read(target))
        }
    }

    // MARK: Incoming data

    /** While a channel awaits its read-back, older values are ignored so controls do not flicker. */
    private val refreshJobs = mutableMapOf<P10.Channel, Job>()
    private val verifying = mutableSetOf<P10.Channel>()

    private fun handle(channel: P10.Channel, data: ByteArray) {
        val items = if (channel == P10.Channel.Status) P10.parseStatus(data) ?: return else emptyMap()
        items[P10.Feature.NAME]?.let(P10::parseName)?.let { name -> _state.update { it.copy(name = name) }; return }
        if (channel in refreshJobs) return
        val before = _state.value
        when (channel) {
            P10.Channel.Battery -> {
                val battery = Battery.parse(data)
                _state.update { it.copy(battery = battery) }
                battery?.let(onBattery)
            }
            P10.Channel.Version -> _state.update { it.copy(firmware = P10.parseVersion(data)) }
            P10.Channel.Touch -> _state.update { it.copy(touch = TouchKey.parse(data)) }
            P10.Channel.Equalizer -> Eq.parse(data)?.let { eq -> _state.update { it.withEq(eq) } }
            P10.Channel.Status -> _state.update { s ->
                fun value(feature: Int) = items[feature]?.firstOrNull()
                var next = value(P10.Feature.NOISE)?.let(Noise::from)?.let { s.withNoise(it) } ?: s
                value(P10.Feature.GAMING)?.let { next = next.copy(gaming = it == 1) }
                value(P10.Feature.SLEEP)?.let { next = next.copy(sleep = it == 1) }
                value(P10.Feature.BALANCE)?.let { next = next.copy(balance = it) }
                next
            }
            P10.Channel.Command -> Unit
        }
        if (verifying.remove(channel)) {
            val after = _state.value
            if (listOf(before.noise, before.gaming, before.sleep, before.balance, before.eq, before.touch) !=
                listOf(after.noise, after.gaming, after.sleep, after.balance, after.eq, after.touch)
            ) _messages.tryEmit("Your earbuds didn’t accept that change.")
        }
    }

    private fun readAll() {
        listOf(P10.Channel.Status, P10.Channel.Battery, P10.Channel.Equalizer, P10.Channel.Touch, P10.Channel.Version).forEach { enqueue(Op.Read(it)) }
        queryNameSoon()
    }

    private fun queryNameSoon() {
        scope.launch { delay(700); enqueue(Op.Write(P10.Channel.Command, P10.queryName())) }
    }

    // MARK: GATT. Android allows one operation at a time, so they are queued.

    private sealed interface Op {
        data class Read(val channel: P10.Channel) : Op
        data class Write(val channel: P10.Channel, val data: ByteArray) : Op
        data class Notify(val channel: P10.Channel) : Op
        data object Signal : Op
    }

    private val queue = ArrayDeque<Op>()
    private var inFlight: Job? = null

    private fun enqueue(op: Op) { if (gatt != null) { queue += op; pump() } }

    private fun pump() {
        if (inFlight != null) return
        val g = gatt ?: return
        while (true) {
            val op = queue.removeFirstOrNull() ?: return
            if (perform(g, op)) break
            Log.w(TAG, "could not start $op")
        }
        // Guards against a callback that never comes.
        inFlight = scope.launch { delay(2_500); inFlight = null; pump() }
    }

    private fun done() { inFlight?.cancel(); inFlight = null; pump() }

    @Suppress("DEPRECATION")
    private fun perform(g: BluetoothGatt, op: Op): Boolean = when (op) {
        Op.Signal -> g.readRemoteRssi()
        is Op.Read -> channels[op.channel]?.let { g.readCharacteristic(it) } ?: false
        is Op.Write -> channels[op.channel]?.let { c ->
            val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, op.data, type) == BluetoothStatusCodes.SUCCESS
            else { c.writeType = type; c.value = op.data; g.writeCharacteristic(c) }
        } ?: false
        is Op.Notify -> channels[op.channel]?.let { c ->
            g.setCharacteristicNotification(c, true)
            c.getDescriptor(CCC)?.let { d ->
                val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, on) == BluetoothStatusCodes.SUCCESS
                else { d.value = on; g.writeDescriptor(d) }
            }
        } ?: false
    }

    private val gattCallback = object : BluetoothGattCallback() {
        private fun on(g: BluetoothGatt, block: () -> Unit) { scope.launch { if (g === gatt) block() } }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = on(g) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                // Names need 36-byte packets; the default allows 20.
                if (!g.requestMtu(185)) g.discoverServices()
            } else {
                Log.i(TAG, "disconnected, status $status")
                closeGatt()
                if (_state.value.link == Link.Ready) retries = 0
                if (users > 0 && retries++ < 4) scope.launch { setLink(Link.Searching); delay(600); if (gatt == null && !scanning) search() }
                else setLink(Link.NotFound)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = on(g) { if (channels.isEmpty()) g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = on(g) {
            val service = g.getService(uuid("a001"))
            channels = P10.Channel.entries.mapNotNull { c -> service?.getCharacteristic(uuid(c.code))?.let { c to it } }.toMap()
            if (P10.Channel.Command !in channels || P10.Channel.Status !in channels) { g.disconnect(); return@on }
            searchJob?.cancel()
            enqueue(Op.Notify(P10.Channel.Status))
            enqueue(Op.Notify(P10.Channel.Battery))
            setLink(Link.Ready)
            resumeOrRestoreEq()
            readAll()
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) = on(g) {
            if (status == BluetoothGatt.GATT_SUCCESS && signalJob?.isActive == true) _state.update { it.copy(signal = Proximity.smooth(it.signal, rssi.toDouble())) }
            done()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = on(g) { done() }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = on(g) { done() }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = received(g, c, value, status, true)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = received(g, c, value, BluetoothGatt.GATT_SUCCESS, false)

        @Deprecated("Used before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) received(g, c, c.value ?: ByteArray(0), status, true)
        }

        @Deprecated("Used before Android 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) received(g, c, c.value ?: ByteArray(0), BluetoothGatt.GATT_SUCCESS, false)
        }

        private fun received(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int, wasRead: Boolean) {
            val data = value.copyOf()
            on(g) {
                val channel = P10.Channel.entries.firstOrNull { uuid(it.code) == c.uuid }
                if (status == BluetoothGatt.GATT_SUCCESS && channel != null) handle(channel, data)
                if (wasRead) done()
            }
        }
    }

    // MARK: Storage

    private fun persist(items: List<SavedEq>) {
        _state.update { it.copy(saved = items) }
        val json = JSONArray(items.map { JSONObject().put("name", it.name).put("bands", JSONArray(it.bands)) })
        prefs.edit().putString("saved", json.toString()).apply()
    }

    private fun JSONArray.bands() = List(length()) { getInt(it) }.takeIf { it.size == Eq.FREQUENCIES.size }

    private fun loadSaved(): List<SavedEq> = runCatching {
        val json = JSONArray(prefs.getString("saved", "[]"))
        List(json.length()) { json.getJSONObject(it) }.mapNotNull { o -> o.getJSONArray("bands").bands()?.let { SavedEq(o.getString("name"), it) } }
    }.getOrDefault(emptyList())

    private fun loadCustom(): List<Int> =
        runCatching { JSONArray(prefs.getString("custom", null)).bands() }.getOrNull() ?: List(Eq.FREQUENCIES.size) { 0 }

    // MARK: Demo

    /** Debug builds only: shows the interface without earbuds. */
    fun startDemo(link: Link) {
        if (!BuildConfig.DEBUG) return
        demo = true
        _state.update {
            it.copy(
                link = link, name = "potato buds", firmware = "2.0.1", battery = Battery(Level(67, false), Level(75, true), null),
                noise = Noise.defaultAnc, eq = Preset.tuned[0].eq, gaming = true, sleep = false, balance = 50, audioHere = link == Link.Ready, micInUse = true, signal = (-62.0).takeIf { link == Link.Ready },
                touch = TouchKey.entries.zip(listOf(TouchAction.None, TouchAction.None, TouchAction.NoiseControl, TouchAction.PlayPause, TouchAction.Previous, TouchAction.Next)).toMap(),
            )
        }
    }

    private companion object {
        const val TAG = "Spud"
        val CCC: UUID = uuid("2902")
        fun uuid(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
    }
}
