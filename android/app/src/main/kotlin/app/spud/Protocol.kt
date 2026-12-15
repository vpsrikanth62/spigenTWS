package app.spud

/**
 * Wire format of the Spigen SA-TW P10 (a rebadged QCY HT07), BLE service A001.
 * Commands go to 1001 as `FF len id n data`; state arrives on 1002 as `FF len (id n data)*`.
 * Mirrors Sources/P10Core/Protocol.swift in the Mac app.
 */
object P10 {
    const val MAX_NAME_BYTES = 32
    /** Bluetooth company id and model bytes found in the earbuds' advertisement. */
    const val COMPANY = 0x522C
    val MODEL = byteArrayOf(0x4D, 0x4D)

    enum class Channel(val code: String) {
        Version("0007"), Battery("0008"), Equalizer("000b"), Touch("000d"), Command("1001"), Status("1002")
    }

    object Feature { const val RESET = 0x01; const val GAMING = 0x09; const val NOISE = 0x0C; const val SLEEP = 0x10; const val BALANCE = 0x16; const val NAME = 0x18; const val QUERY = 0xFE }

    private fun command(feature: Int, vararg payload: Int) =
        (intArrayOf(0xFF, payload.size + 2, feature, payload.size) + payload).toBytes()

    fun setNoise(mode: Noise) = command(Feature.NOISE, mode.code)
    fun setGaming(on: Boolean) = command(Feature.GAMING, if (on) 1 else 2)
    fun setSleep(on: Boolean) = command(Feature.SLEEP, if (on) 1 else 2)
    /** 0 is fully left, 50 is centred, 100 is fully right. */
    fun setBalance(value: Int) = command(Feature.BALANCE, value.coerceIn(0, 100))
    fun queryName() = command(Feature.QUERY, Feature.NAME)
    fun reset() = command(Feature.RESET)

    /** Null when the name is blank or longer than the earbuds can store. */
    fun setName(name: String): ByteArray? {
        val bytes = name.trim().toByteArray()
        if (bytes.isEmpty() || bytes.size > MAX_NAME_BYTES) return null
        return command(Feature.NAME, *bytes.ints())
    }

    /** Feature id to payload, or null if the packet is malformed. */
    fun parseStatus(data: ByteArray): Map<Int, IntArray>? {
        val b = data.ints()
        if (b.size <= 2 || b[0] != 0xFF || b.size != b[1] + 2) return null
        val out = mutableMapOf<Int, IntArray>()
        var i = 2
        while (i < b.size) {
            if (i + 1 >= b.size) return null
            val end = i + 2 + b[i + 1]
            if (end > b.size) return null
            out[b[i]] = b.copyOfRange(i + 2, end)
            i = end
        }
        return out
    }

    fun parseName(payload: IntArray): String? =
        payload.takeWhile { it != 0 }.toIntArray().toBytes().decodeToString().ifEmpty { null }

    fun parseVersion(data: ByteArray): String? {
        val b = data.ints()
        if (b.size != 6) return null
        val left = b.take(3).joinToString("."); val right = b.drop(3).joinToString(".")
        return if (left == right) left else "L $left / R $right"
    }

    /**
     * Bluetooth Classic (audio) addresses of both earbuds, hidden in the advertisement.
     * [data] excludes the two company id bytes, as Android delivers it.
     */
    fun advertisedAddresses(data: ByteArray): List<String>? {
        if (data.size < 24 || data[0] != MODEL[0] || data[1] != MODEL[1]) return null
        val order = intArrayOf(1, 0, 2, 5, 4, 3)
        return listOf(11, 18).map { start -> order.joinToString(":") { "%02X".format(data[start + it].toInt() and 0xFF) } }
    }
}

/** Battery levels carried in the advertisement, so they can be read without connecting. */
fun P10.advertisedBattery(data: ByteArray): Battery? = if (advertisedAddresses(data) == null) null else Battery.parse(data.copyOfRange(5, 8))

fun ByteArray.ints() = IntArray(size) { this[it].toInt() and 0xFF }
fun IntArray.toBytes() = ByteArray(size) { this[it].toByte() }

enum class Scene(val title: String, val note: String, val base: Int, val levels: Int) {
    Indoor("Indoor", "Quiet rooms", 65, 3),
    Commuting("Commuting", "Street, bus and train", 81, 3),
    Noisy("Noisy", "Very loud places", 97, 3),
    Wind("Anti-wind", "Outdoors in wind", 113, 1),
}

sealed interface Noise {
    val code: Int

    data object Off : Noise { override val code = 2 }
    data class Anc(val scene: Scene, val level: Int) : Noise {
        override val code get() = scene.base + level.coerceIn(1, scene.levels) - 1
    }
    data class Transparency(val level: Int) : Noise { override val code get() = 160 + level.coerceIn(1, LEVELS) }
    data object Voices : Noise { override val code = 160 }

    companion object {
        const val LEVELS = 6
        val defaultAnc = Anc(Scene.Noisy, 3)
        val defaultTransparency = Transparency(4)

        fun from(code: Int): Noise? = when (code) {
            2 -> Off
            160 -> Voices
            in 161..166 -> Transparency(code - 160)
            else -> Scene.entries.firstOrNull { code in it.base until it.base + it.levels }?.let { Anc(it, code - it.base + 1) }
        }
    }
}

/** [id] is a built-in preset number, or [CUSTOM] for a free-form curve. */
data class Eq(val id: Int, val bands: List<Int>) {
    init { require(bands.size == FREQUENCIES.size) }
    val bytes get() = (listOf(id) + bands.map { it.coerceIn(-LIMIT, LIMIT) }).toIntArray().toBytes()

    companion object {
        const val CUSTOM = 0xFF
        const val LIMIT = 8
        val FREQUENCIES = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
        fun custom(bands: List<Int>) = Eq(CUSTOM, bands)
        fun parse(data: ByteArray): Eq? =
            if (data.size == FREQUENCIES.size + 1) Eq(data[0].toInt() and 0xFF, data.drop(1).map { it.toInt() }) else null
    }
}

data class Preset(val name: String, val note: String, val eq: Eq) {
    companion object {
        private fun tuned(name: String, note: String, vararg bands: Int) = Preset(name, note, Eq.custom(bands.toList()))
        private fun builtIn(id: Int, name: String, vararg bands: Int) = Preset(name, "Built into your earbuds.", Eq(id, bands.toList()))

        /**
         * Based on what reviews of this hardware agree on, because no measurement is published.
         * Bands up to 8 kHz are only cut, since the equalizer has no preamp to prevent clipping.
         */
        val tuned = listOf(
            tuned("Reference", "Most neutral. Tightens mid-bass and eases sharp treble.", -1, -2, -4, -3, -1, 0, -1, -3, -2, 1),
            tuned("Deep Reference", "Reference with fuller sub-bass that stays out of the vocals.", 0, -3, -7, -6, -4, -3, -4, -6, -5, -2),
            tuned("Warm Analog", "Rich and relaxed, with soft treble for long sessions.", 0, 0, -1, -1, 0, 0, -2, -5, -5, -2),
            tuned("Clear Vocals", "Brings singers and acoustic instruments forward.", -6, -6, -7, -5, -2, 0, -1, -5, -5, -2),
            tuned("Fine Detail", "Bright and airy. Can sound sharp on harsh recordings.", -2, -3, -5, -4, -2, 0, 0, 0, 0, 3),
            tuned("Club", "Strong sub-bass and punch for electronic and hip-hop.", 0, -1, -6, -8, -7, -6, -5, -6, -5, -2),
            tuned("ANC Balance", "Leaner bass, for when ANC makes the low end heavy.", -5, -5, -5, -3, -1, 0, -1, -3, -2, 2),
            tuned("Spoken Word", "Podcasts, audiobooks and calls. Not for music.", -8, -8, -8, -6, -3, 0, -1, -4, -6, -6),
        )
        val builtIn = listOf(
            builtIn(1, "Default", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            builtIn(2, "Pop", -6, 5, -3, -2, 5, 4, -4, -3, 6, 4),
            builtIn(3, "Bass", 6, 5, 4, 3, 0, 0, 0, 0, 0, 0),
            builtIn(4, "Rock", 5, 4, 2, 1, -3, -4, 2, 1, 4, 5),
            builtIn(5, "Soft", 5, -5, -4, -4, 3, 2, 4, 4, 0, 0),
            builtIn(6, "Classic", 5, 5, 1, 2, -1, 1, -4, -6, -7, -8),
        )
    }
}

data class Level(val percent: Int, val charging: Boolean)

/** A null part is not reporting, for example the case while it is shut. */
data class Battery(val left: Level?, val right: Level?, val case: Level?) {
    companion object {
        fun parse(data: ByteArray): Battery? {
            if (data.size != 3) return null
            val (l, r, c) = data.ints().map { b -> if (b and 0x7F == 0) null else Level(b and 0x7F, b and 0x80 != 0) }
            return Battery(l, r, c)
        }
    }
}

enum class TouchAction(val code: Int, val title: String) {
    None(0, "None"), PlayPause(1, "Play or pause"), Previous(2, "Previous track"), Next(3, "Next track"), Assistant(4, "Voice assistant"),
    VolumeUp(5, "Volume up"), VolumeDown(6, "Volume down"), Gaming(7, "Gaming mode"), NoiseControl(11, "Noise control")
}

enum class TouchKey(val code: Int, val gesture: String, val side: String) {
    SingleLeft(1, "Single tap", "Left"), SingleRight(2, "Single tap", "Right"),
    DoubleLeft(3, "Double tap", "Left"), DoubleRight(4, "Double tap", "Right"),
    TripleLeft(5, "Triple tap", "Left"), TripleRight(6, "Triple tap", "Right");

    fun set(action: TouchAction) = intArrayOf(code, action.code).toBytes()

    companion object {
        fun parse(data: ByteArray): Map<TouchKey, TouchAction> = data.ints().toList().chunked(2).mapNotNull { pair ->
            val key = entries.firstOrNull { it.code == pair[0] }
            val action = TouchAction.entries.firstOrNull { it.code == pair.getOrNull(1) }
            if (key != null && action != null) key to action else null
        }.toMap()
    }
}
