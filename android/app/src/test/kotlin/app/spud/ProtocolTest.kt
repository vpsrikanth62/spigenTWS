package app.spud

import org.junit.Assert.*
import org.junit.Test

/** Byte strings were captured from a real SA-TW P10 on firmware 2.0.1. */
class ProtocolTest {
    private fun bytes(s: String) = s.split(" ").map { it.toInt(16) }.toIntArray().toBytes()
    private fun hex(b: ByteArray?) = b?.joinToString(" ") { "%02x".format(it) }

    @Test fun commands() {
        assertEquals("ff 03 0c 01 63", hex(P10.setNoise(Noise.Anc(Scene.Noisy, 3))))
        assertEquals("ff 03 0c 01 a4", hex(P10.setNoise(Noise.Transparency(4))))
        assertEquals("ff 03 09 01 01", hex(P10.setGaming(true)))
        assertEquals("ff 03 10 01 02", hex(P10.setSleep(false)))
        assertEquals("ff 03 16 01 28", hex(P10.setBalance(40)))
        assertEquals("ff 03 16 01 64", hex(P10.setBalance(900)))
        assertEquals("ff 03 fe 01 18", hex(P10.queryName()))
        assertEquals("ff 02 01 00", hex(P10.reset()))
        assertEquals("ff 04 18 02 61 62", hex(P10.setName(" ab ")))
        assertNull(P10.setName("  "))
        assertNull(P10.setName("é".repeat(17)))
        assertEquals("06 01", hex(TouchKey.TripleRight.set(TouchAction.PlayPause)))
    }

    @Test fun status() {
        val s = P10.parseStatus(bytes("ff 14 06 01 01 08 03 37 37 0f 09 01 02 0c 01 a4 10 01 00 16 01 32"))!!
        assertEquals(2, s[P10.Feature.GAMING]!![0])
        assertEquals(Noise.Transparency(4), Noise.from(s[P10.Feature.NOISE]!![0]))
        assertEquals(50, s[P10.Feature.BALANCE]!![0])
        listOf("ff 14 06 01", "ff 03 0c 09 01", "ff 04 0c 01 01 09", "00 01 02").forEach { assertNull(it, P10.parseStatus(bytes(it))) }
        val name = P10.parseStatus(bytes("ff 22 18 20 70 6f 74 61 74 6f 20 62 75 64 73" + " 00".repeat(21)))!!
        assertEquals("potato buds", P10.parseName(name[P10.Feature.NAME]!!))
    }

    @Test fun noiseCodes() {
        (listOf(2, 113, 160) + (65..67) + (81..83) + (97..99) + (161..166)).forEach { assertEquals(it, Noise.from(it)?.code) }
        listOf(0, 68, 114, 167).forEach { assertNull(Noise.from(it)) }
    }

    @Test fun equalizer() {
        val raw = bytes("ff 01 00 fe fe 01 01 ff 00 01 02")
        assertEquals(listOf(1, 0, -2, -2, 1, 1, -1, 0, 1, 2), Eq.parse(raw)!!.bands)
        assertArrayEquals(raw, Eq.parse(raw)!!.bytes)
        assertEquals("03 06 05 04 03 00 00 00 00 00 00", hex(Preset.builtIn[2].eq.bytes))
        Preset.tuned.forEach { p ->
            assertTrue(p.name, p.eq.bands.take(9).all { it in -Eq.LIMIT..0 } && p.eq.bands[9] in -Eq.LIMIT..3)
        }
        assertEquals(Preset.tuned.size, Preset.tuned.map { it.eq }.toSet().size)
    }

    @Test fun batteryTouchVersion() {
        assertEquals(Battery(Level(76, true), Level(80, false), null), Battery.parse(bytes("cc 50 00")))
        val keys = TouchKey.parse(bytes("01 00 02 00 03 0b 04 01 05 02 06 03 07 00 08 00 00 00 00 00"))
        assertEquals(6, keys.size)
        assertEquals(TouchAction.NoiseControl, keys[TouchKey.DoubleLeft])
        assertEquals("2.0.1", P10.parseVersion(bytes("02 00 01 02 00 01")))
    }

    @Test fun advertisement() {
        // Synthetic addresses, in the byte order seen on the real device.
        val adv = bytes("4d 4d 2d 00 6e 4c 50 00 d1 ce 84 11 02 22 55 44 33 03 11 02 22 88 77 66")
        assertEquals(listOf("02:11:22:33:44:55", "02:11:22:66:77:88"), P10.advertisedAddresses(adv))
        assertNull(P10.advertisedAddresses(bytes("00 00 2d")))
        assertEquals(Battery(Level(76, false), Level(80, false), null), P10.advertisedBattery(adv))
    }
}
