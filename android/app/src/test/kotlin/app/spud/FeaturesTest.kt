package app.spud

import app.spud.EqFinder.Answer
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** The same cases as Sources/P10Checks/main.swift. */
class FeaturesTest {
    private val reference = Preset.tuned[0].eq.bands
    private fun fine(b: List<Int>) = b.size == 10 && b.take(9).all { it in -8..0 } && b[9] in -8..3

    private fun walk(f: EqFinder, visit: (EqFinder) -> Unit) { visit(f); if (!f.isDone) Answer.entries.forEach { walk(f.answer(it), visit) } }

    @Test fun finderEveryPath() {
        var worst = 0.0
        var checksum = 0L
        walk(EqFinder(aIsMore = List(8) { it % 2 == 0 })) { f ->
            val p = f.pair
            if (p != null) {
                assertNotEquals(p.first, p.second)
                assertTrue(fine(p.first) && fine(p.second))
                worst = maxOf(worst, abs(EqFinder.loudness(p.first) - EqFinder.loudness(p.second)))
            } else { assertTrue(fine(f.result)); f.result.forEach { checksum = (checksum * 31 + it + 8) % 1_000_000_007 } }
        }
        assertTrue("$worst", worst <= 0.75)
        println("finder checksum $checksum")
    }

    @Test fun finderChoices() {
        fun run(more: Boolean, first: Answer) = (1..7).fold(EqFinder(aIsMore = List(8) { more }).answer(first)) { f, _ -> f.answer(Answer.Same) }.result
        val bass = run(true, Answer.A)
        assertTrue(bass[0] - bass[5] > reference[0] - reference[5])
        assertEquals(bass, run(false, Answer.B))
        assertEquals(reference, run(true, Answer.Same))
        assertEquals(0, EqFinder().answer(Answer.A).undo().round)
    }

    private val now = 1_800_000_000L
    private fun drain(start: Long, hours: Int, left: Double, right: Double) = (0..hours * 60 step 10).map {
        BatterySample(start + it * 60, 100 - Math.round(left * it / 60).toInt(), 100 - Math.round(right * it / 60).toInt())
    }
    private val today = drain(now - 7200, 2, 20.0, 15.0)

    @Test fun summary() {
        val s = BatteryHistory.summary(today, now)
        assertEquals(3.0, s.hoursLeft!!, 0.05)
        assertEquals(5.0, s.fullCharge!!, 0.05)
        assertEquals(Side.Left, s.faster); assertEquals(33, s.fasterBy)
        assertNull(BatteryHistory.summary(today.take(2), now - 6600).hoursLeft)
        assertNull(BatteryHistory.summary(today, now + 7200).hoursLeft)
        assertEquals(100 / 14.0, BatteryHistory.summary(drain(now - 60 * 86_400, 4, 14.0, 14.0) + today, now).fullChargeBefore!!, 0.1)
    }

    @Test fun history() {
        val log = listOf(BatterySample(0, 50, 50), BatterySample(60, 50, 50), BatterySample(120, 49, 50), BatterySample(1100, 49, 50), BatterySample(1200, null, null))
            .fold(emptyList<BatterySample>()) { l, s -> BatteryHistory.adding(s, l) }
        assertEquals(listOf(0L, 120L, 1100L), log.map { it.time })
        assertEquals(1, BatteryHistory.adding(BatterySample(91L * 86_400, 1, 1), log).size)
        assertEquals(2, BatteryHistory.segments(today + BatterySample(now + 9000, 40, null), Side.Left, 0).size)
        assertEquals(listOf("5 min", "30 min", "1 h", "2 h 5 min", "3 h 15 min"), listOf(0.02, 0.5, 1.0, 2.1, 3.36).map(BatteryHistory::duration))
    }

    @Test fun alerts() {
        var a = BatteryAlerts()
        fun level(l: Int?, r: Int?, c: Boolean = false) = a.check(BatterySample(0, l, r, c, c), 20)?.title
        assertNull(level(60, 60))
        assertEquals("Left earbud is at 20%", level(20, 40))
        listOf(19 to 39, 22 to 38, 20 to 37).forEach { assertNull(level(it.first, it.second)) }
        assertEquals("Right earbud is at 20%", level(15, 20))
        assertNull(level(15, 20, true))
        assertEquals("Earbuds are low", level(18, 18))
        a = BatteryAlerts()
        assertEquals("Right earbud is running down faster", level(80, 50))
        assertNull(level(78, 47)); assertNull(level(null, 60))
    }

    @Test fun scenes() {
        BudScene.defaults.forEach { assertEquals(it, BudScene.fromJson(it.toJson())) }
        val c = BudScene.defaults[0]
        val s = BudsState(noise = c.noise, eq = c.eq, gaming = false, sleep = false)
        assertTrue(c.matches(s)); assertFalse(c.matches(s.copy(noise = Noise.Off)))
        assertEquals("ANC commuting, Deep Reference", c.summary)
    }

    @Test fun finding() {
        assertEquals(listOf(Proximity.Here, Proximity.Close, Proximity.Nearby, Proximity.Far), listOf(-50.0, -60.0, -80.0, -95.0).map(Proximity::of))
        val tone = (0 until 480_000L).map { abs(FindTone.sample(it, 48_000.0)) }
        assertTrue(tone.take(48_000).max() < 0.06f && tone.max() in 0.85f..0.9001f)
    }
}
