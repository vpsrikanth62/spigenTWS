package app.spud

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.*

// Platform-neutral logic for the features above the protocol. Mirrors
// Sources/P10Core/Features.swift in the Mac app; change both together.

// MARK: Find my EQ

/**
 * Builds an equalizer from blind comparisons. Each round plays two curves that differ in one
 * trait. The first pass takes big steps, the second refines. Pairs are matched in loudness,
 * because people reliably prefer whichever is louder.
 *
 * [aIsMore] says whether A is the stronger version in each round. It is random, so position
 * gives nothing away.
 */
data class EqFinder(val answers: List<Answer> = emptyList(), val aIsMore: List<Boolean> = List(ROUNDS) { kotlin.random.Random.nextBoolean() }) {
    enum class Answer { A, B, Same }

    val round get() = answers.size
    val isDone get() = round >= ROUNDS
    fun answer(a: Answer) = if (isDone) this else copy(answers = answers + a)
    fun undo() = copy(answers = answers.dropLast(1))

    private val amounts: DoubleArray
        get() = DoubleArray(TRAITS.size).also { p ->
            answers.forEachIndexed { i, a -> if (a != Answer.Same) p[i % p.size] += if ((a == Answer.A) == aIsMore[i]) step(i) else -step(i) }
        }

    /** The curves for A and B now, or null when finished. */
    val pair: Pair<List<Int>, List<Int>>?
        get() {
            if (isDone) return null
            val more = amounts.also { it[round % it.size] += step(round) }
            val less = amounts.also { it[round % it.size] -= step(round) }
            val (m, l) = matched(curve(more), curve(less))
            return if (aIsMore[round]) m to l else l to m
        }

    val result: List<Int> get() = curve(amounts)

    companion object {
        const val ROUNDS = 8
        private val TRAITS = listOf(
            doubleArrayOf(1.0, 1.0, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), // bass
            doubleArrayOf(0.0, 0.0, 0.5, 1.0, 0.7, 0.0, 0.0, 0.0, 0.0, 0.0), // body
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.3, 1.0, 0.7, 0.0, 0.0), // presence
            doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 1.0, 1.0), // treble
        )
        /** Rough share of perceived loudness per band in typical music. */
        private val WEIGHTS = doubleArrayOf(0.02, 0.08, 0.12, 0.14, 0.16, 0.16, 0.14, 0.10, 0.06, 0.02)
        private fun step(round: Int) = if (round < TRAITS.size) 2.5 else 1.25

        /** Adds traits to the Reference curve, then lowers it so nothing up to 8 kHz is boosted. */
        private fun curve(amounts: DoubleArray): List<Int> {
            val bands = DoubleArray(10) { i -> Preset.tuned[0].eq.bands[i] + TRAITS.indices.sumOf { TRAITS[it][i] * amounts[it] } }
            val top = bands.take(9).max()
            return bands.mapIndexed { i, v -> (v - top).roundAway().coerceIn(-8, if (i == 9) 3 else 0) }
        }
        /** Rounds halves away from zero, as Swift does, so both apps give the same curve. */
        private fun Double.roundAway() = (sign(this) * floor(abs(this) + 0.5)).toInt()

        fun loudness(bands: List<Int>) = 10 * log10(bands.indices.sumOf { 10.0.pow(bands[it] / 10.0) * WEIGHTS[it] })

        /** Lowers the louder curve until the two are within about half a decibel. */
        fun matched(a: List<Int>, b: List<Int>): Pair<List<Int>, List<Int>> {
            fun lower(x: List<Int>, target: Double) = (0..8).map { s -> x.map { max(it - s, -8) } }.minBy { abs(loudness(it) - target) }
            val la = loudness(a); val lb = loudness(b)
            return if (la > lb) lower(a, lb) to b else a to lower(b, la)
        }
    }
}

// MARK: Scenes

/** A named set of settings applied together. */
data class BudScene(val name: String, val noise: Noise, val eq: Eq, val gaming: Boolean = false, val sleep: Boolean = false, val id: String = UUID.randomUUID().toString()) {
    fun matches(s: BudsState) = s.noise == noise && s.eq == eq && s.gaming == gaming && s.sleep == sleep

    val summary: String
        get() {
            val noiseText = when (noise) { Noise.Off -> "Noise off"; is Noise.Anc -> "ANC ${noise.scene.title.lowercase()}"; else -> "Transparency" }
            val eqText = (Preset.builtIn + Preset.tuned).firstOrNull { it.eq == eq || (eq.id != Eq.CUSTOM && it.eq.id == eq.id) }?.name ?: "Custom EQ"
            return listOfNotNull(noiseText, eqText, "gaming".takeIf { gaming }, "sleep".takeIf { sleep }).joinToString(", ")
        }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("noise", noise.code).put("eq", eq.id).put("bands", JSONArray(eq.bands)).put("gaming", gaming).put("sleep", sleep)

    companion object {
        private fun tuned(name: String) = Preset.tuned.first { it.name == name }.eq
        val defaults = listOf(
            BudScene("Commute", Noise.Anc(Scene.Commuting, 3), tuned("Deep Reference"), id = "commute"),
            BudScene("Focus", Noise.Anc(Scene.Indoor, 2), tuned("Reference"), id = "focus"),
            BudScene("Outdoors", Noise.Transparency(4), tuned("Reference"), id = "outdoors"),
            BudScene("Gaming", Noise.Anc(Scene.Indoor, 3), tuned("Fine Detail"), gaming = true, id = "gaming"),
            BudScene("Bedtime", Noise.Anc(Scene.Indoor, 1), tuned("Warm Analog"), sleep = true, id = "bedtime"),
        )

        fun fromJson(o: JSONObject): BudScene? {
            val bands = o.getJSONArray("bands").let { a -> List(a.length()) { a.getInt(it) } }
            if (bands.size != Eq.FREQUENCIES.size) return null
            return BudScene(o.getString("name"), Noise.from(o.getInt("noise")) ?: return null, Eq(o.getInt("eq"), bands), o.getBoolean("gaming"), o.getBoolean("sleep"), o.getString("id"))
        }
    }
}

// MARK: Battery history

enum class Side(val title: String) { Left("Left"), Right("Right") }

/** [time] is in seconds since 1970. */
data class BatterySample(val time: Long, val left: Int?, val right: Int?, val leftCharging: Boolean = false, val rightCharging: Boolean = false) {
    constructor(time: Long, b: Battery) : this(time, b.left?.percent, b.right?.percent, b.left?.charging ?: false, b.right?.charging ?: false)

    fun level(side: Side) = if (side == Side.Left) left else right
    fun charging(side: Side) = if (side == Side.Left) leftCharging else rightCharging
}

object BatteryHistory {
    /** Readings further apart than this are treated as separate listening sessions. */
    const val MAX_GAP = 45L * 60
    const val KEEP = 90L * 86_400

    fun adding(sample: BatterySample, list: List<BatterySample>): List<BatterySample> {
        if (sample.left == null && sample.right == null) return list
        list.lastOrNull()?.let { last ->
            if (sample.time < last.time || (sample.copy(time = last.time) == last && sample.time - last.time < 15 * 60)) return list
        }
        return list.filter { it.time > sample.time - KEEP } + sample
    }

    private data class Run(val start: Long, val end: Long, val drop: Int) { val hours get() = (end - start) / 3600.0 }

    /** Stretches where an earbud was in use: not charging, no long gap, level not rising. */
    private fun runs(list: List<BatterySample>, side: Side): List<Run> {
        val out = mutableListOf<Run>()
        var first: BatterySample? = null
        var last: BatterySample? = null
        fun close() {
            val f = first; val l = last
            if (f != null && l != null && l.time > f.time) out += Run(f.time, l.time, f.level(side)!! - l.level(side)!!)
            first = null; last = null
        }
        for (s in list) {
            val level = s.level(side)
            if (level == null || s.charging(side)) { close(); continue }
            last?.let { if (s.time - it.time > MAX_GAP || level > it.level(side)!!) close() }
            if (first == null) first = s
            last = s
        }
        close()
        return out
    }

    /** Percent per hour, or null without enough listening to judge. */
    private fun rate(runs: List<Run>, minHours: Double): Double? {
        val hours = runs.sumOf { it.hours }; val drop = runs.sumOf { it.drop }
        return if (hours >= minHours && drop >= 3) drop / hours else null
    }

    data class Summary(
        /** Listening time left for the earbud that will run out first. */
        val hoursLeft: Double? = null,
        /** Hours a full charge lasts, from the last 30 days. */
        val fullCharge: Double? = null,
        /** The same from more than 30 days ago, for spotting wear. */
        val fullChargeBefore: Double? = null,
        /** The earbud that drains clearly faster, and by what percentage. */
        val faster: Side? = null,
        val fasterBy: Int? = null,
    )

    fun summary(list: List<BatterySample>, now: Long): Summary {
        val recent = mutableMapOf<Side, Double>(); val before = mutableListOf<Double>(); val left = mutableListOf<Double>()
        val split = now - 30 * 86_400
        for (side in Side.entries) {
            val all = runs(list, side)
            rate(all.filter { it.end >= split }, 1.0)?.let { recent[side] = it }
            rate(all.filter { it.end < split }, 3.0)?.let { before += it }
            val last = list.lastOrNull() ?: continue
            val level = last.level(side) ?: continue
            if (last.charging(side) || now - last.time > MAX_GAP) continue
            val current = all.lastOrNull()?.takeIf { it.end == last.time }?.let { rate(listOf(it), 1.0 / 3) }
            (current ?: recent[side])?.let { left += level / it }
        }
        val l = recent[Side.Left]; val r = recent[Side.Right]
        val ratio = if (l != null && r != null) max(l, r) / min(l, r) else 1.0
        return Summary(
            left.minOrNull(), recent.values.maxOrNull()?.let { 100 / it }, before.maxOrNull()?.let { 100 / it },
            if (ratio >= 1.25) (if (l!! > r!!) Side.Left else Side.Right) else null,
            if (ratio >= 1.25) ((ratio - 1) * 100).roundToInt() else null,
        )
    }

    /** Points for a chart line, split where there is no data so gaps are not drawn over. */
    fun segments(list: List<BatterySample>, side: Side, since: Long): List<List<Pair<Long, Int>>> {
        val out = mutableListOf<MutableList<Pair<Long, Int>>>()
        var lastTime: Long? = null
        for (s in list) {
            if (s.time < since) continue
            val level = s.level(side)
            if (level == null) { lastTime = null; continue }
            if (lastTime.let { it == null || s.time - it > MAX_GAP }) out += mutableListOf<Pair<Long, Int>>()
            out.last() += s.time to level
            lastTime = s.time
        }
        return out
    }

    /** "3 h 20 min", rounded to what the estimate can support. */
    fun duration(hours: Double): String {
        val minutes = max(5, (hours * 60 / 5).roundToInt() * 5)
        if (minutes < 60) return "$minutes min"
        val rounded = if (minutes >= 180) (minutes / 15.0).roundToInt() * 15 else minutes
        return if (rounded % 60 == 0) "${rounded / 60} h" else "${rounded / 60} h ${rounded % 60} min"
    }
}

// MARK: Battery alerts

/** Decides when to warn, once per discharge, so a level hovering at the limit stays quiet. */
class BatteryAlerts(var warned: Set<Side> = emptySet(), var warnedUneven: Boolean = false) {
    data class Message(val title: String, val body: String)

    fun check(s: BatterySample, threshold: Int): Message? {
        val low = mutableListOf<Pair<Side, Int>>()
        for (side in Side.entries) {
            val level = s.level(side) ?: continue
            if (s.charging(side) || level >= threshold + 5) warned = warned - side
            else if (level <= threshold && side !in warned) { warned = warned + side; low += side to level }
        }
        val l = s.left; val r = s.right
        val uneven = l != null && r != null && abs(l - r) >= 25 && !s.leftCharging && !s.rightCharging
        if (l != null && r != null && abs(l - r) <= 10) warnedUneven = false
        if (low.size == 2) return Message("Earbuds are low", "Left ${low[0].second}%, right ${low[1].second}%. Put them in the case to charge.")
        low.firstOrNull()?.let { (side, level) ->
            if (uneven) warnedUneven = true
            return Message("${side.title} earbud is at $level%", "Put it in the case to charge.")
        }
        if (uneven && !warnedUneven) {
            warnedUneven = true
            return Message("${(if (l < r) Side.Left else Side.Right).title} earbud is running down faster", "Left $l%, right $r%.")
        }
        return null
    }

    companion object { val THRESHOLDS = listOf(10, 20, 30) }
}

// MARK: Find my buds

/** Bluetooth signal strength only hints at distance; walls and bodies weaken it. */
enum class Proximity(val title: String) {
    Here("Right here"), Close("Close"), Nearby("Nearby"), Far("Far away");

    companion object {
        fun of(rssi: Double) = when { rssi >= -55 -> Here; rssi >= -68 -> Close; rssi >= -82 -> Nearby; else -> Far }
        fun smooth(old: Double?, new: Double) = if (old == null) new else old * 0.6 + new * 0.4
        /** 0 (far) to 1 (here), for a meter. */
        fun strength(rssi: Double) = ((rssi + 95) / 45).coerceIn(0.0, 1.0)
    }
}

/** Two rising chirps, then a pause. Starts quiet and grows, in case the earbuds are being worn. */
object FindTone {
    private const val RAMP_SECONDS = 8.0
    fun sample(n: Long, rate: Double): Float {
        val t = n / rate
        val inCycle = t % 1.3
        val chirp = if (inCycle < 0.35) inCycle else if (inCycle >= 0.45 && inCycle < 0.8) inCycle - 0.45 else return 0f
        val phase = 2 * PI * (900 * chirp + (2800 - 900) / (2 * 0.35) * chirp * chirp)
        val edge = min(1.0, min(chirp, 0.35 - chirp) / 0.01)
        return (sin(phase) * edge * (0.03 + 0.87 * min(t / RAMP_SECONDS, 1.0).pow(2))).toFloat()
    }
}
