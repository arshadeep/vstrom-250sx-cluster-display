package app.copilot

import app.copilot.core.*
import java.time.LocalTime
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class ArrowsTest {
    @Test fun knownArrowsAreFarApart() {
        val all = Arrows.KNOWN.entries.toList()
        for (a in all) for (b in all) if (a.value != b.value && (a.key.length > 64) == (b.key.length > 64))
            assertTrue("${a.value} ${b.value}", Arrows.distance(a.key, b.key) >= 26)
    }

    /** Another screen density changes a few edge cells. That must never change the meaning. */
    @Test fun smallDifferencesNeverChangeTheTurn() {
        val rnd = Random(3)
        for ((k, t) in Arrows.KNOWN) repeat(300) { n ->
            val mark = k.dropLast(64)
            val cells = k.takeLast(64).toCharArray()
            repeat(n % 24) { val i = rnd.nextInt(64); cells[i] = (cells[i].digitToInt(16) xor (1 shl rnd.nextInt(4))).toString(16)[0] }
            val got = Arrows.match(mark + String(cells))
            assertTrue("$t read as $got", got == t || got == null || got == Turn.ROUNDABOUT && mark == "o")
            if (n % 24 <= 9) assertEquals(t, got)
        }
    }

    @Test fun unknownPicturesGiveNoArrow() {
        val rnd = Random(1)
        repeat(500) { assertNull(Arrows.match(String(CharArray(64) { "0123456789abcdef"[rnd.nextInt(16)] }))) }
        assertNull(Arrows.key(IntArray(96 * 96)))
        assertNull(Arrows.key(IntArray(96 * 96) { 255 }))
    }

    @Test fun findsRoundaboutsByTheirRing() {
        fun ring(pale: Int) = IntArray(96 * 96) { val d = Math.hypot(it % 96 - 48.0, it / 96 - 48.0); if (d in 15.0..25.0) (if (it % 96 < 48) 255 else pale) else 0 }
        assertEquals("pale half still closes the ring", Turn.ROUNDABOUT, Arrows.match(Arrows.key(ring(110))!!))
        assertFalse(Arrows.key(ring(0))!!.startsWith("o"))
        assertNull("a loop that isn't a roundabout is never guessed", Arrows.match(Arrows.key(ring(255))!!))
        // The road-and-pin picture that once drew a circle at the end of a real trip.
        assertEquals(Turn.ARRIVE, Arrows.match("x0000007c00c6008201b20192008212c43b4c3f683bb07f807fc07bc000000000"))
    }

    /** Maps never says "arrived": it keeps the pin, drops the distance and repeats itself. */
    @Test fun realArrival() {
        val pin = Arrows.KNOWN.entries.first { it.value == Turn.ARRIVE }.key
        val e = Engine(EngineConfig(textSlot = TextSlot.MESSAGE))
        fun step(title: String, left: Int, now: Long) = e.onMapsStep(MapsParser.parse(MapsFields(title, "Gate number 3", "0 min · $left\u00a0m · 12:14 AM ETA", iconKey = pin), LocalTime.of(0, 13))!!, now)
        step("80\u00a0m", 80, 0)
        assertTrue(e.tick(0, LocalTime.of(0, 13)).speech.isEmpty())
        val said = ArrayList<String>(); var text = 0
        for (t in 1L..240L) {
            if (t % 8 == 0L) step(if (t % 16 == 0L) "" else "20\u00a0m", 40, t * 250)
            val o = e.tick(t * 250, LocalTime.of(0, 14)); said += o.speech; if (o.text != null) text++
        }
        assertEquals(listOf("It's done, bro!"), said)
        assertTrue(text in 1..8)
        e.onMapsEnded(61_000)
        step("200\u00a0m", 200, 100_000); step("", 40, 120_000)
        assertEquals("a second trip announces again", listOf("It's done, bro!"), e.tick(120_000, LocalTime.NOON).speech)
    }

    /** The exact fields Google Maps 26.38 produced on an emulator in Bangalore. */
    @Test fun realNotifications() {
        val left = Arrows.KNOWN.entries.first { it.value == Turn.LEFT }.key
        val ahead = Arrows.KNOWN.entries.first { it.value == Turn.STRAIGHT }.key
        fun p(title: String, text: String, sub: String, key: String) = MapsParser.parse(MapsFields(title, text, sub, iconKey = key), LocalTime.of(23, 57))
        assertEquals(MapsStep(Turn.LEFT, "Cubbon Rd", 110.0, 2_600.0, LocalTime.of(0, 2), iconKey = left), p("110\u00a0m", "Cubbon Rd", "6 min · 2.6\u00a0km · 12:02 AM ETA", left))
        p("", "toward Mahatma Gandhi Rd", "6 min · 2.6\u00a0km · 12:02 AM ETA", ahead)!!.let { assertEquals(Turn.STRAIGHT, it.turn); assertNull(it.toTurn); assertEquals("Mahatma Gandhi Rd", it.road) }
        assertTrue(p("", "Rerouting...", "", ahead)!!.rerouting)
        assertEquals("a road's name never overrides the picture", Turn.LEFT, p("50 m", "Straight Rd", "", left)!!.turn)
        for (road in listOf("Straight Rd", "Headquarters Rd", "Windsor Roundabout", "Continental Rd")) assertNull(road, p("50 m", road, "", "0".repeat(63) + "1")!!.turn)
    }
}
