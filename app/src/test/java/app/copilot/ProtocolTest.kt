package app.copilot

import app.copilot.core.*
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    private fun bytes(hex: String) = hex.split('-').map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.ascii(r: IntRange) = sliceArray(r).toString(Charsets.US_ASCII)

    /** Frames captured from a real V-Strom SX, published in StromX's test suite. */
    @Test fun readsRealFrames() {
        val parked = Telemetry.parse(bytes("A5-37-30-30-30-30-30-38-38-38-35-30-30-38-36-34-30-30-30-32-31-36-31-4E-34-28-FF-FF-08-7F"))!!
        assertEquals(Telemetry(0, 8885, 864.0, 216.1, 4, 40), parked)
        val moving = Telemetry.parse(bytes("A5-37-30-33-33-30-30-38-38-38-34-30-30-38-36-33-32-30-30-32-31-35-33-4E-34-57-FF-FF-3E-7F"))!!
        assertEquals(33, moving.speedKmh)
        assertEquals(87, moving.engineTempC)
    }

    @Test fun rejectsDamagedFrames() {
        val good = bytes("A5-37-30-30-30-30-30-38-38-38-35-30-30-38-36-34-30-30-30-32-31-36-31-4E-34-28-FF-FF-08-7F")
        for (i in good.indices) assertNull("byte $i", Telemetry.parse(good.clone().also { it[i] = (it[i] + 1).toByte() }))
        assertNull(Telemetry.parse(ByteArray(0)))
        assertNull(Telemetry.parse(good.copyOf(29)))
    }

    @Test fun navLayout() {
        val f = Frames.nav(4, 450.0, "0642PM", 5_300.0)
        assertTrue(Frames.isValid(f))
        assertEquals(4, f[2].toInt())
        assertEquals("0450M0642PM", f.ascii(4..14))
        assertEquals("05.3K11", f.ascii(18..24))
        for (i in listOf(3, 15, 16, 17, 25, 26, 27)) assertEquals(0xFF.toByte(), f[i])
    }

    @Test fun iconIsBlankedWheneverStatusIsNotNormal() {
        for (s in listOf(Frames.Status.REROUTING, Frames.Status.GPS_LOST, Frames.Status.EXIT))
            assertEquals(Frames.NO_ICON, Frames.nav(4, 10.0, "", 10.0, s)[2].toInt())
    }

    @Test fun everyBuilderMakesValidFrames() {
        val nasty = listOf("", "ಬೆಂಗಳೂರು", "Café Ünïcode", "x".repeat(99), "\u0000\n\t", "😀 emoji")
        for (n in nasty) for (f in listOf(Frames.message(n), Frames.missedCall(n, 300), Frames.call(n, true), Frames.identity(n, true), Frames.nav(1, 5.0, n, 5.0)))
            assertTrue(n, Frames.isValid(f))
        assertTrue(Frames.isValid(Frames.navEnd()))
        for (h in 0..23) assertTrue(Frames.isValid(Frames.heartbeat(h * 4, true, 2, LocalTime.of(h, 5, 9))))
    }

    @Test fun callLabelChangesOnlyItsOwnByte() {
        val usual = Frames.call("CHILL BRO", true)
        assertEquals('N'.code.toByte(), usual[22])
        for (l in Frames.CallLabel.entries) {
            val f = Frames.call("CHILL BRO", true, l)
            assertTrue(Frames.isValid(f))
            assertEquals(l.code.code.toByte(), f[22])
            for (i in f.indices) if (i != 22 && i != 28) assertEquals(usual[i], f[i])
        }
    }

    @Test fun distances() {
        val cases = mapOf(0.0 to "0000M", 4.0 to "0000M", 449.0 to "0450M", 994.0 to "0990M", 996.0 to "01.0K", 1_240.0 to "01.2K",
            12_500.0 to "12.5K", 99_949.0 to "99.9K", 99_960.0 to "0100K", 150_000.0 to "0150K", 2e7 to "9999K")
        for ((m, want) in cases) assertEquals("$m", want, Frames.distance(m).let { it.first + it.second })
        for (bad in listOf(null, -5.0, Double.NaN, Double.POSITIVE_INFINITY)) assertEquals("the cluster draws blanks as *", "0000", Frames.distance(bad).first)
        assertEquals("0085", Frames.distance(86.0, 5).first)
        var m = 0.0
        while (m < 2e5) { assertEquals(4, Frames.distance(m).first.length); m += 7.3 }
    }

    @Test fun etaIsTwelveHour() {
        assertEquals("0642PM", Frames.eta(LocalTime.of(18, 42)))
        assertEquals("1205AM", Frames.eta(LocalTime.of(0, 5)))
        assertEquals("1200PM", Frames.eta(LocalTime.NOON))
    }

    @Test fun iconsFallBackToSimplerOnes() {
        assertEquals(27, Turn.KEEP_LEFT.iconAvoiding(emptySet()))
        assertEquals(3, Turn.KEEP_LEFT.iconAvoiding(setOf(27)))
        assertEquals(1, Turn.KEEP_LEFT.iconAvoiding(setOf(27, 3)))
        assertEquals(Frames.NO_ICON, Turn.KEEP_LEFT.iconAvoiding(setOf(27, 3, 1)))
        for (t in Turn.entries) assertTrue(t.icon in Icons.meanings)
        assertEquals((1..52).toSet(), Icons.meanings.keys)
    }

    @Test fun rowTextFitsAndHasNoDecimalPoint() {
        assertEquals(12, Engine.ARRIVED_TEXT.length)
        for (m in listOf(300.0, 940.0, 960.0, 4_200.0, 99_000.0)) {
            val t = "FUEL IN " + Engine.compact(m)
            assertTrue(t, t.length <= 12 && '.' !in t)
        }
    }
}
