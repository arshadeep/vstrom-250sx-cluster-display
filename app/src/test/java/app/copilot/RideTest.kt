package app.copilot

import app.copilot.core.*
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class RideTest {
    private val r = Sim.route()
    private fun engine(slot: TextSlot = TextSlot.MESSAGE) = Engine(EngineConfig(textSlot = slot))

    @Test fun arrivalText() {
        for (slot in listOf(TextSlot.MESSAGE, TextSlot.NONE)) {
            val e = engine(slot); e.start(r)
            val said = ArrayList<String>(); val texts = ArrayList<String>(); val statuses = HashSet<Char>()
            var last: Output? = null
            Sim.ride(e, r.line) { s ->
                said += s.out.speech; last = s.out
                s.out.text?.let { texts += it.sliceArray(5..24).toString(Charsets.US_ASCII).trimEnd('\u0000') }
                s.out.nav?.let { statuses += it[23].toInt().toChar() }
            }
            assertEquals(1, said.count { it == "It's done, bro!" })
            assertEquals(slot == TextSlot.MESSAGE, "ITS DONE BRO" in texts)
            assertFalse("never DESTINATION REACHED", '5' in statuses)
            assertNull("goes quiet afterwards", last!!.nav)
        }
    }

    @Test fun everyTurnIsSpokenBeforeItIsReached() {
        val e = engine(); e.start(r)
        val near = ArrayList<Double>()
        var next: Maneuver? = null
        Sim.ride(e, r.line, topKmh = 60.0) { s ->
            next = s.out.view!!.next
            if (next?.turn !in listOf(Turn.ARRIVE, Turn.STOP) && s.out.speech.any { !it.startsWith("In ") && it.lowercase().startsWith(next!!.turn.spoken) }) near += next!!.at - s.trueS
        }
        assertEquals(r.maneuvers.count { it.turn != Turn.ARRIVE && it.turn != Turn.STOP }, near.size)
        assertTrue("$near", near.all { it > 5 })
    }

    @Test fun tunnelClearsTheArrowAndRecovers() {
        val e = engine(); e.start(r)
        var lost = 0; var after: NavStatus? = null; var badArrow = false
        Sim.ride(e, r.line, gpsOk = { it !in 3_000.0..3_400.0 }) { s ->
            val v = s.out.view!!
            if (v.status == NavStatus.GPS_LOST) { lost++; if (s.out.nav!![2].toInt() != Frames.NO_ICON) badArrow = true }
            if (s.trueS in 3_460.0..3_480.0) after = v.status
        }
        assertTrue(lost > 10); assertFalse(badArrow); assertEquals(NavStatus.ON_ROUTE, after)
    }

    @Test fun missedTurnIsNoticedAndArrowCleared() {
        // Follow the route, then carry straight on where it turns.
        val m = r.maneuvers.first { it.turn == Turn.LEFT || it.turn == Turn.RIGHT }
        val before = r.line.points.filterIndexed { i, _ -> r.line.cum[i] < m.at } + r.line.pointAt(m.at)
        val wrong = Line(before + offset(r.line.pointAt(m.at), r.line.bearingAt(m.at - 12), 500.0))
        for (seed in 1L..5L) {
            val e = engine(); e.start(r)
            var at: Double? = null; var said = false
            Sim.ride(e, wrong, seed) { s ->
                if (s.out.offRoute) { if (at == null) at = s.trueS - m.at; assertEquals(Frames.NO_ICON, s.out.nav!![2].toInt()); assertNull(s.out.text) }
                if ("Rerouting." in s.out.speech) said = true
            }
            assertNotNull("seed $seed", at); assertTrue("noticed after $at m", at!! < 120); assertTrue(said)
            e.reroute(r); assertFalse(e.tick(10_000_000, LocalTime.NOON).offRoute)
        }
    }

    @Test fun textStaysAwayFromTurns() {
        val e = engine(); e.start(r)
        Sim.ride(e, r.line) { s ->
            e.post(Note(NoteKind.MESSAGE, listOf("MSG TEST"), listOf("MSG"), s.now + 60_000))
            val v = s.out.view!!
            if (s.out.text != null && v.status == NavStatus.ON_ROUTE) assertTrue(v.toNext > 100)
        }
    }

    private fun street(k: StreetKind) = Street("s", "S", k)

    @Test fun chillRules() {
        fun run(kmh: (Int) -> Double, s: Street?, canShow: (Int) -> Boolean = { true }, muted: Set<String> = emptySet(), secs: Int = 400) =
            Chill().let { c -> (0..secs).mapNotNull { t -> c.update(t * 1000L, kmh(t), s, canShow(t), muted)?.let { t to it } } }
        assertEquals(listOf(1, 61, 121), run({ 40.0 }, street(StreetKind.RESIDENTIAL), secs = 150).map { it.first })
        assertEquals("a dip just under the limit doesn't restart the count", 1, run({ if (it == 1) 34.0 else 36.0 }, street(StreetKind.RESIDENTIAL)).first().first)
        assertTrue(run({ 34.0 }, street(StreetKind.RESIDENTIAL)).isEmpty())
        assertEquals(1, run({ 27.0 }, street(StreetKind.NARROW)).first().first)
        assertTrue(run({ 78.0 }, street(StreetKind.MAIN)).isEmpty())
        assertEquals("highways are 80", 1, run({ 85.0 }, street(StreetKind.MAIN)).first().first)
        assertTrue("an empty expressway is 100", run({ 98.0 }, street(StreetKind.EXPRESS)).isEmpty())
        assertEquals(1, run({ 105.0 }, street(StreetKind.EXPRESS)).first().first)
        assertEquals("a busy one is 80", 61 to Chill.Reason.TRAFFIC, run({ if (it < 60) 35.0 else 90.0 }, street(StreetKind.EXPRESS)).first())
        assertTrue("joining from slow streets isn't a busy expressway", Chill().let { c -> (0..200).mapNotNull { t ->
            c.update(t * 1000L, if (t < 60) 28.0 else 95.0, street(if (t < 60) StreetKind.LOCAL else StreetKind.EXPRESS), true, emptySet()) } }.isEmpty())
        assertEquals("waits until it can be seen, and isn't used up", 30, run({ 40.0 }, street(StreetKind.RESIDENTIAL), canShow = { it >= 30 }).first().first)
        val burst = { t: Int -> if (t < 60) 12.0 else 34.0 }
        assertEquals("speeding up in a crowded street", 61 to Chill.Reason.TRAFFIC, run(burst, street(StreetKind.CITY)).first())
        assertTrue("traffic clearing on a highway", run(burst, street(StreetKind.MAIN)).isEmpty())
        assertTrue("leaving a signal", run({ if (it < 30) 45.0 else if (it < 90) 0.0 else 45.0 }, street(StreetKind.CITY)).isEmpty())
        assertTrue(run({ 40.0 }, street(StreetKind.RESIDENTIAL), muted = setOf("s")).isEmpty())
        assertEquals(Chill.Reason.STOP_START, run({ if (it % 20 < 8) 29.0 else 4.0 + it % 2 }, null).first().second)
        assertTrue("smooth traffic", run({ 15.0 + it % 5 }, null).isEmpty())
    }

    /** Dash speeds every 5 s from 19:54:15 on 25 December 2026. The burst to 46 on a 40 street came 35 s after a reminder and got none. */
    @Test fun speedingUpAgainIsRemindedAgain() {
        val dash = listOf(16, 27, 34, 29, 22, 41, 13, 12, 28, 46, 34, 28, 10, 23, 26, 23, 21, 6, 18, 35, 42, 53, 40, 40, 42, 33, 24)
        val c = Chill()
        val at = (0 until (dash.size - 1) * 5).mapNotNull { t ->
            val a = dash[t / 5]; val b = dash[t / 5 + 1]
            // The app had already given a reminder at 19:54:25, for the traffic.
            val street = street(if (t in 8..11) StreetKind.NARROW else StreetKind.LOCAL)
            c.update(t * 1000L, a + (b - a) * (t % 5) / 5.0, street, true, emptySet())?.let { t }
        }
        assertTrue("$at", at.first() in 8..11)
        assertTrue("the burst at 19:55:00: $at", at.any { it in 43..48 })
        assertTrue("and the one at 19:56:00: $at", at.any { it in 100..108 })
        assertTrue("never nagging: $at", at.zipWithNext().all { (x, y) -> y - x >= 15 })
    }

    private fun tel(odo: Int, bars: Int) = Telemetry(50, odo, 0.0, 0.0, bars, 80)

    @Test fun fuelLearnsAndIgnoresSlosh() {
        val f = Fuel()
        repeat(10) { f.onTelemetry(tel(1000, 6)) }
        repeat(3) { f.onTelemetry(tel(1000, 5)) }; f.onTelemetry(tel(1000, 6))
        assertEquals("slosh", 6, f.barsShown)
        for (km in 1000..1400) repeat(8) { f.onTelemetry(tel(km, 6 - (km - 1000) / 80)) }
        assertTrue(f.learnedBars >= 3)
        val range = f.rangeKm()!!
        assertTrue("$range", range in 60.0..160.0)
        assertEquals(range, Fuel(f.toJson()).rangeKm()!!, 0.01)
    }

    @Test fun picksTheLastSensiblePump() {
        fun p(km: Int) = Pump("P$km", LatLng(0.0, km / 100.0), km * 1000.0, null)
        val pumps = listOf(p(10), p(40), p(90))
        assertNull("enough fuel", Fuel.suggest(200.0, 0.0, 100_000.0, pumps))
        assertNull("a later pump is in range", Fuel.suggest(70.0, 0.0, 100_000.0, pumps))
        assertEquals("P40", Fuel.suggest(70.0, 30_000.0, 100_000.0, pumps)!!.name)
        assertEquals("P10", Fuel.suggest(30.0, 0.0, 100_000.0, pumps)!!.name)
    }

    @Test fun remembersBumpsAfterTwoRides() {
        val m = RoadMemory(); val spot = LatLng(12.0, 77.0)
        fun ride(id: String, hit: Boolean): Int {
            m.startRide(); var warnings = 0
            for (i in -20..20) {
                val f = Fix(offset(spot, 0.0, i * 10.0), 10.0, 0.0, 5.0, (id.hashCode().toLong() and 0xffff) * 100_000 + (i + 20) * 1000L)
                if (m.check(f, id)) warnings++
                if (hit && i == 0) m.record(f.pos, 0.0, id, false)
            }
            return warnings
        }
        assertEquals(0, ride("a", true)); assertEquals("one jolt isn't enough", 0, ride("b", true)); assertEquals(1, ride("c", true))
        repeat(8) { ride("smooth$it", false) }
        assertEquals("repaired road is forgotten", 0, ride("z", false))
    }

    /** From 26 to 30 December 2026 the app stayed running, so eight rides counted as one and old bumps were never warned of. */
    @Test fun eachRideCountsForBumpsWhileTheAppKeepsRunning() {
        val e = Engine(EngineConfig(chill = false)); val spot = LatLng(12.0, 77.0)
        fun ride(n: Int): Int {
            e.newRide("ride$n")
            return (-20..20).count { i ->
                val t = n * 1_000_000L + (i + 20) * 1000L
                e.onFix(Fix(offset(spot, 0.0, i * 10.0), 10.0, 0.0, 5.0, t))
                if (i == 0) e.recordBump(spot, 0.0, false)
                e.tick(t, LocalTime.of(10, 0)).speech.any { it == "Bump ahead." }
            }
        }
        assertEquals("two rides to trust it, then a warning on every ride", listOf(0, 0, 1, 1, 1), (1..5).map(::ride))
        assertEquals(0, e.memory.bumps.single().misses)
    }

    @Test fun understandsRequests() {
        assertEquals(Request.FindFuel(true, 30.0), Request.parse("Find a fuel stop with food in the next 30 km"))
        assertEquals(Request.FindFuel(false, 10.0), Request.parse("petrol pump within ten kilometres"))
        assertEquals(Request.MarkBump, Request.parse("mark a pothole here"))
        assertEquals(Request.FuelLeft, Request.parse("how much petrol is left"))
        assertEquals(Request.MuteStreet, Request.parse("mute this street"))
        assertEquals(Request.EndRide, Request.parse("end navigation"))
        assertEquals(Request.HowFar, Request.parse("how far to go"))
        assertNull(Request.parse("what is the weather"))
    }
}
