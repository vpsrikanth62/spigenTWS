package app.spud

import android.Manifest
import android.annotation.SuppressLint
import android.content.*
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.*
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.roundToInt

enum class Ear(val title: String) { Both("Both"), Left("Left"), Right("Right") }

/** [time] is in milliseconds since 1970, or null if never seen. */
data class FinderState(val playing: Ear? = null, val problem: String? = null, val time: Long? = null, val latitude: Double? = null, val longitude: Double? = null, val remembers: Boolean = false)

/** Plays the find tone, and remembers when and (if allowed) where the earbuds were last connected. */
class Finder(private val context: Context) {
    private val scope = MainScope()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("finder", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<FinderState> = _state.asStateFlow()
    private var job: Job? = null

    /** Android announces this just before sound would move to the phone's speaker. */
    private val unplugged = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = stop() }

    private fun output() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

    fun play(ear: Ear) {
        stop()
        val device = output() ?: return _state.update { it.copy(problem = "The earbuds’ audio isn’t connected to this phone.") }
        _state.update { it.copy(playing = ear, problem = null) }
        job = scope.launch {
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).build()
            val stream = AudioManager.STREAM_MUSIC
            val before = audio.getStreamVolume(stream)
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(unplugged, filter, Context.RECEIVER_NOT_EXPORTED) else context.registerReceiver(unplugged, filter)
            audio.requestAudioFocus(focus)
            val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val size = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(RATE)
            val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format).setBufferSizeInBytes(size).build()
            try {
                track.preferredDevice = device
                val loud = (audio.getStreamMaxVolume(stream) * 0.85).roundToInt()
                if (before < loud) audio.setStreamVolume(stream, loud, 0)
                track.play()
                withContext(Dispatchers.IO) {
                    val chunk = ShortArray(RATE / 10 * 2)
                    var n = 0L
                    while (isActive && n < RATE * 60L) {
                        for (i in 0 until chunk.size / 2) {
                            val v = (FindTone.sample(n++, RATE.toDouble()) * Short.MAX_VALUE).toInt().toShort()
                            chunk[2 * i] = if (ear != Ear.Right) v else 0
                            chunk[2 * i + 1] = if (ear != Ear.Left) v else 0
                        }
                        // Never let the tone end up on the phone's speaker.
                        val routed = track.routedDevice
                        if (routed != null && routed.type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) break
                        track.write(chunk, 0, chunk.size)
                    }
                }
            } finally {
                runCatching { track.pause(); track.flush(); track.release() }
                audio.setStreamVolume(stream, before, 0)
                audio.abandonAudioFocusRequest(focus)
                runCatching { context.unregisterReceiver(unplugged) }
                if (job == null || job == coroutineContext[Job]) _state.update { it.copy(playing = null) }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.update { it.copy(playing = null) }
    }

    // MARK: Last seen

    private fun load() = FinderState(
        time = prefs.getLong("time", 0).takeIf { it > 0 }, remembers = prefs.getBoolean("remembers", false),
        latitude = prefs.getString("lat", null)?.toDoubleOrNull(), longitude = prefs.getString("lon", null)?.toDoubleOrNull(),
    )

    fun canLocate() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Notes that the earbuds are here now. The place updates only while Spud is open. */
    fun saw(locate: Boolean = false) {
        val time = System.currentTimeMillis()
        prefs.edit().putLong("time", time).apply()
        _state.update { it.copy(time = time) }
        if (locate && _state.value.remembers && canLocate()) findPlace()
    }

    fun setRemembers(on: Boolean) {
        prefs.edit().putBoolean("remembers", on).apply { if (!on) remove("lat").remove("lon") }.apply()
        _state.update { if (on) it.copy(remembers = true) else it.copy(remembers = false, latitude = null, longitude = null) }
    }

    @SuppressLint("MissingPermission")
    private fun findPlace() {
        val manager = context.getSystemService(LocationManager::class.java)
        val provider = listOf(if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) manager.getCurrentLocation(provider, null, context.mainExecutor) { it?.let(::store) }
            else manager.getLastKnownLocation(provider)?.let(::store)
        }
    }

    private fun store(l: Location) {
        if (!_state.value.remembers) return
        prefs.edit().putString("lat", l.latitude.toString()).putString("lon", l.longitude.toString()).apply()
        _state.update { it.copy(latitude = l.latitude, longitude = l.longitude) }
    }

    private companion object { const val RATE = 44_100 }
}
