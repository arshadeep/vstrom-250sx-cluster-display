package app.copilot

import app.copilot.core.*
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class MapsTest {
    private val ten = LocalTime.of(10, 0)
    private fun read(title: String?, text: String? = null, sub: String? = null, key: String? = null, learned: Map<String, Turn> = emptyMap()) =
        MapsParser.parse(MapsFields(title, text, sub, iconKey = key), ten, learned)

    @Test fun readsBothLayouts() {
        val a = read("200 m", "Turn left onto MG Road", "12 min · 5.3 km · 18:42")!!
        assertEquals(MapsStep(Turn.LEFT, "MG Road", 200.0, 5_300.0, LocalTime.of(18, 42)), a)
        val b = read("In 1.2 km, keep right", null, "Arrive 8:14 am")!!
        assertEquals(Turn.KEEP_RIGHT, b.turn); assertEquals(1_200.0, b.toTurn!!, 0.1); assertEquals(LocalTime.of(8, 14), b.eta)
        assertEquals(LocalTime.of(11, 5), read("Continue on NH 48", null, "1 hr 5 min · 80 km")!!.eta)
    }

    @Test fun neverGuessesADirection() {
        val cases = mapOf(
            "Turn right onto Left Bank Road" to Turn.RIGHT, "Continue onto Sharp Left Road" to Turn.STRAIGHT, "Use the left 2 lanes to turn right" to Turn.RIGHT,
            "At the roundabout, take the 2nd exit onto Ring Rd" to Turn.ROUNDABOUT_2, "At the roundabout, take the third exit" to Turn.ROUNDABOUT_3, "Make a U-turn" to Turn.U_TURN,
            "Take exit 12 on the left" to Turn.EXIT_LEFT, "Merge onto NH 44" to null, "MG Road" to null, "बाएं मुड़ें" to null, "Your destination is on the right" to Turn.ARRIVE,
            "Head north on Brigade Rd" to Turn.STRAIGHT, "Slight right" to Turn.SLIGHT_RIGHT, "Exit Road" to null, "Wrights Road" to null)
        for ((s, t) in cases) assertEquals(s, t, MapsParser.turnOf(s))
    }

    @Test fun taughtArrowsWorkAndConflictsShowNothing() {
        val k1 = "f0".repeat(32); val k2 = "0f".repeat(32)
        val learned = mapOf(k1 to Turn.LEFT)
        assertEquals(Turn.LEFT, read("200 m", "MG Road", key = k1, learned = learned)!!.turn)
        assertNull(read("200 m", "MG Road", key = k2, learned = learned)!!.turn)
        assertNull(read("200 m", "Turn right", key = k1, learned = learned)!!.turn)
        assertEquals(Turn.LEFT, read("200 m", "Keep left", key = k1, learned = learned)!!.turn)
    }

    @Test fun roadNameIsTheOneAfterOnto() {
        assertEquals("14th Main Rd", read("130 m · Turn right after Some Shop (on the right) onto 14th Main Rd")!!.road)
        assertEquals("", read("130 m · Your destination is on the right")!!.road)
    }

    @Test fun otherMapsNotificationsAreIgnored() {
        assertNull(read("Location sharing is on", "Sharing with a friend"))
        assertNull(read(null))
        assertNull(read("Downloading offline maps"))
    }

    @Test fun destinationAheadIsNotArrival() {
        assertFalse(read("200 m", "Your destination is on the right")!!.arrived)
        assertTrue(read("You have arrived")!!.arrived)
    }

    private fun Output.icon() = nav!![2].toInt()

    @Test fun drivesTheClusterFromMaps() {
        val e = Engine(EngineConfig(textSlot = TextSlot.MESSAGE))
        assertNull(e.tick(0, ten).nav)
        e.onTelemetry(Telemetry(36, 100, 0.0, 0.0, 4, 80))
        e.onMapsStep(read("In 200 m, turn left", null, "5 min · 2 km · 10:05")!!, 1_000)
        val o = e.tick(2_000, ten)
        assertEquals(1, o.icon())
        assertEquals("0190M1005AM", o.nav!!.sliceArray(4..14).toString(Charsets.US_ASCII))
        assertEquals("never runs ahead of what Maps wrote", 190.0, e.tick(60_000, ten).view!!.toNext, 0.1)
        assertTrue("Maps speaks for itself", o.speech.isEmpty())
        e.onMapsStep(read("In 100 m, MG Road")!!, 61_000)
        assertEquals("unknown turn is blank", 46, e.tick(61_000, ten).icon())
        e.onMapsStep(read("Rerouting…")!!, 62_000)
        e.tick(62_000, ten).let { assertEquals('2'.code, it.nav!![23].toInt()); assertFalse(it.offRoute) }
        e.onMapsStep(read("In 100 m, turn right")!!, 63_000)
        assertEquals(4, e.tick(63_000, ten).icon())
        assertEquals("stalled Maps clears the arrow", Frames.NO_ICON, e.tick(200_000, ten).icon())
    }

    @Test fun chillsInALaneButNotBesideAHighway() {
        fun way(id: Int, hw: String, dLon: Double) = org.json.JSONObject("""{"id":$id,"tags":{"highway":"$hw"},"geometry":[{"lat":12.0,"lon":${77 + dLon}},{"lat":12.02,"lon":${77 + dLon}}]}""")
        fun ride(kmh: Int, vararg ways: org.json.JSONObject): List<String> {
            val e = Engine(EngineConfig(textSlot = TextSlot.MESSAGE))
            e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, ways.toList())
            val notes = ArrayList<String>()
            for (t in 0..60) {
                e.onMapsStep(read("In 900 m, turn left")!!, t * 1000L)
                e.onFix(Fix(LatLng(12.001 + t * kmh / 3.6 / 111_195, 77.0), kmh / 3.6, 0.0, 5.0, t * 1000L))
                for (q in 0..3) e.tick(t * 1000L + q * 250, ten).noteLine?.let { if (notes.lastOrNull() != it) notes += it }
            }
            return notes
        }
        assertEquals("on its own, the turn is far", listOf("JUST SLOW"), ride(32, way(1, "living_street", 0.0)))
        assertTrue(ride(20, way(1, "living_street", 0.0)).isEmpty())
        assertTrue("service road beside a highway", ride(60, way(1, "service", 0.00003), way(2, "trunk", 0.0001)).isEmpty())
    }

    /** The texts and pictures one phone really received on 24 December 2026, with Maps 26.50. */
    @Test fun realRideArrivesEvenThoughMapsNeverSaysSo() {
        val pin = "o0000007c00c6008201b20192008212c43b4c3f683bb07f807fc07bc000000000"
        val right = "00000000002000300038001c3ffc301860306020600060006000600000000000"
        val night = LocalTime.of(0, 50)
        fun at(text: String, key: String) = MapsParser.parse(MapsFields(text, null, "Arrive 01:05", iconKey = key), night)!!
        for (last in listOf(120, 50)) {
            val e = Engine(EngineConfig(textSlot = TextSlot.BOTH))
            e.onMapsStep(at("800 m · Some Road", right), 0)
            e.tick(0, night).let { assertEquals(4, it.icon()); assertEquals("0800M0105AM", it.nav!!.sliceArray(4..14).toString(Charsets.US_ASCII)) }
            e.onMapsStep(at("$last m · Some Place", pin), 1_000)
            val seen = ArrayList<Output>()
            for (t in 1_000L..30_000L step 250) { if (t == 3_000L) e.onMapsEnded(t); seen += e.tick(t, night) }
            assertEquals(1, seen.count { "It's done, bro!" in it.speech })
            val eta = seen.mapNotNull { it.nav?.sliceArray(9..14)?.toString(Charsets.US_ASCII)?.trim() }.distinct()
            assertTrue("$eta", eta.containsAll(listOf("ITS", "DONE", "BRO")))
            assertTrue(seen.mapNotNull { it.text }.any { "ITS DONE BRO" in it.toString(Charsets.US_ASCII) })
            assertTrue("never DESTINATION REACHED", seen.mapNotNull { it.nav }.none { it[23] == '5'.code.toByte() })
            assertNull("goes quiet afterwards", seen.last().nav)
        }
        val e = Engine(EngineConfig())
        e.onMapsStep(at("2 km · Some Place", pin), 0); e.tick(0, night); e.onMapsEnded(1_000)
        assertFalse("ended far away", (1..40).any { "It's done, bro!" in e.tick(1_000L + it * 250, night).speech })
    }

    /** Read from a real trip while Maps itself showed "2.5 km". */
    @Test fun distanceLeftComesFromTheProgressBar() {
        val s = MapsParser.parse(MapsFields("220 m · Slight left onto Main Rd", null, "Arrive 01:26", progressLeft = 2669.0 - 168), LocalTime.of(1, 20))!!
        val e = Engine(EngineConfig())
        e.onMapsStep(s, 0)
        assertEquals("0220M0126AM", e.tick(0, LocalTime.of(1, 20)).nav!!.sliceArray(4..14).toString(Charsets.US_ASCII))
        assertEquals("02.5K", e.tick(0, LocalTime.of(1, 20)).nav!!.sliceArray(18..22).toString(Charsets.US_ASCII))
    }

    private fun maps(title: String, left: Double, eta: String = "Arrive 10:09") = MapsParser.parse(MapsFields(title, null, eta, progressLeft = left), ten)!!
    private fun Output.text(r: IntRange) = nav!!.sliceArray(r).toString(Charsets.US_ASCII)

    /** The pattern of a real ride: Maps stops writing the distance 50 m before every turn. */
    @Test fun distanceKeepsFallingWhenMapsStopsWritingIt() {
        val e = Engine(EngineConfig(textSlot = TextSlot.NONE))
        e.onTelemetry(Telemetry(36, 100, 0.0, 0.0, 4, 80))
        val shown = ArrayList<Int>()
        for (t in 0..12) {
            val d = 120 - t * 10
            e.onMapsStep(maps(if (d >= 50) "$d m · Turn left onto Temple Rd" else "Turn left onto Temple Rd", 2_000.0 - t * 10), t * 1_000L)
            for (q in 0..3) shown += e.tick(t * 1_000L + q * 250, ten).text(4..7).toInt()
        }
        assertEquals(shown.sortedDescending(), shown)
        assertEquals(0, shown.last())
        assertTrue("$shown", shown.zipWithNext().all { (a, b) -> a - b <= 20 })
        // The next step already starts inside 50 m.
        e.onMapsStep(maps("Turn right onto Second Rd", 1_870.0), 13_000)
        assertEquals("0050M", e.tick(13_000, ten).text(4..8))
    }

    @Test fun slowingDownNeverMakesTheDistanceGrow() {
        val e = Engine(EngineConfig(textSlot = TextSlot.NONE))
        e.onMapsStep(maps("950 m · Turn left", 2_000.0), 0)
        val shown = (0..60).map { t -> e.onTelemetry(Telemetry(if (t < 12) 50 else 0, 100, 0.0, 0.0, 4, 80)); e.tick(t * 250L, ten).view!!.toNext }
        assertEquals(shown.sortedDescending(), shown)
        assertTrue(shown.last() in 900.0..915.0)
    }

    @Test fun reroutingKeepsTheArrivalTimeAndSendsNoBlanks() {
        val e = Engine(EngineConfig(textSlot = TextSlot.NONE))
        e.onMapsStep(maps("80 m · Turn left", 2_000.0), 0)
        e.tick(0, ten)
        e.onMapsStep(MapsParser.parse(MapsFields("Rerouting...", null, "Arrive ", progressLeft = 2_517.0), ten)!!, 1_000)
        e.tick(1_000, ten).let { assertEquals("0000M1009AM", it.text(4..14)); assertEquals("02.0K", it.text(18..22)) }
        e.onMapsStep(maps("Head towards First Rd", 2_100.0), 1_500)
        assertEquals("0000M1009AM", e.tick(1_500, ten).text(4..14))
    }

    /** On 24 December Maps closed at the destination with a turn still written on it. */
    @Test fun endingOnATurnAtTheDestinationIsArriving() {
        fun done(left: Double, clock: LocalTime): Boolean {
            val e = Engine(EngineConfig())
            e.onMapsStep(maps("Turn right onto Last Rd", left), 0); e.tick(0, clock); e.onMapsEnded(1_000)
            return (1..8).any { "It's done, bro!" in e.tick(1_000L + it * 250, clock).speech }
        }
        assertTrue(done(120.0, ten)); assertTrue(done(400.0, LocalTime.of(10, 9))); assertFalse("given up on the way", done(1_500.0, ten))
    }

    @Test fun chillShowsAtOnceEvenBetweenCloseTurns() {
        val lane = org.json.JSONObject("""{"id":1,"tags":{"highway":"living_street"},"geometry":[{"lat":12.0,"lon":77.0},{"lat":12.02,"lon":77.0}]}""")
        fun firstShown(title: String): Long? {
            val e = Engine(EngineConfig(textSlot = TextSlot.BOTH))
            e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, listOf(lane))
            for (q in 0..80) {
                val t = q * 250L
                if (q % 4 == 0) {
                    e.onMapsStep(maps(title, 2_000.0), t)
                    // Speeding starts at 10 s.
                    val v = if (t < 10_000) 5.0 else 10.0
                    e.onFix(Fix(LatLng(12.001 + q * 1e-5, 77.0), v, 0.0, 5.0, t))
                }
                if (q == 38) e.post(Note(NoteKind.APP, listOf("SOMETHING"), listOf("ELSE"), t + 60_000))
                val o = e.tick(t, ten)
                if (o.text(9..14).trim() == "JUST") { assertEquals("JUST SLOW", o.noteLine); return t - 10_000 }
            }
            return null
        }
        assertTrue("${firstShown("150 m · Turn left")}", firstShown("150 m · Turn left")!! in 1_000..2_000)
        assertNull("not right at the turn", firstShown("Turn left onto Some Rd"))
    }

    @Test fun chillTakesTheScreenOnlyWhenTheTurnIsFar() {
        val lane = org.json.JSONObject("""{"id":1,"tags":{"highway":"living_street"},"geometry":[{"lat":12.0,"lon":77.0},{"lat":12.02,"lon":77.0}]}""")
        fun ride(title: String, slot: TextSlot = TextSlot.BOTH, turnSoon: Boolean = false): List<Output> {
            val e = Engine(EngineConfig(textSlot = slot))
            e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, listOf(lane))
            return (0..40).map { q ->
                val t = q * 250L
                if (q % 4 == 0) { e.onMapsStep(maps(if (turnSoon && q >= 8) "100 m · Turn right" else title, 2_000.0), t); e.onFix(Fix(LatLng(12.001 + q * 1e-5, 77.0), 10.0, 0.0, 5.0, t)) }
                e.tick(t, ten)
            }
        }
        val far = ride("800 m · Turn left")
        val from = far.indexOfFirst { it.noteLine == "JUST SLOW" }
        fun full(o: Output) = o.nav!!.sliceArray(4..22).toString(Charsets.US_ASCII).let { "JUST" in it && "SLOW" in it && "DOWN" in it }
        assertEquals("words for 3 s", (from until from + 12).toList(), far.indices.filter { full(far[it]) })
        assertTrue("never the exclamation mark", far.all { it.icon() == 1 })
        assertEquals("the arrow is back after 3 s", 1, far[from + 12].icon())
        assertTrue("small version", ride("150 m · Turn left").none(::full))
        assertTrue("a turn coming up ends it", ride("800 m · Turn left", turnSoon = true).count(::full) < 12)
    }

    /** The rider's report of 25 December 2026: the words were cramped into the clock, and the arrow stayed beside them. */
    @Test fun callDisplayReplacesTheArrow() {
        val lane = org.json.JSONObject("""{"id":1,"tags":{"highway":"living_street"},"geometry":[{"lat":12.0,"lon":77.0},{"lat":12.02,"lon":77.0}]}""")
        fun ride(title: String, turnSoon: Boolean = false, label: Frames.CallLabel = Frames.CallLabel.CALLER): List<Output> {
            val e = Engine(EngineConfig(textSlot = TextSlot.CALL_SCREEN, callLabel = label))
            e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, listOf(lane))
            return (0..40).map { q ->
                val t = q * 250L
                if (q % 4 == 0) { e.onMapsStep(maps(if (turnSoon && q >= 8) "90 m · Turn right" else title, 2_000.0), t); e.onFix(Fix(LatLng(12.001 + q * 1e-5, 77.0), 10.0, 0.0, 5.0, t)) }
                e.tick(t, ten)
            }
        }
        fun Output.call() = text?.takeIf { it[1] == '2'.code.toByte() }
        for ((title, hides) in listOf("800 m · Turn left" to true, "250 m · Turn left" to true, "120 m · Turn left" to false)) {
            val r = ride(title)
            val from = r.indexOfFirst { it.call() != null }; val to = r.indexOfLast { it.call() != null }
            assertEquals(title, listOf('1', '1', '1', '2'), r.mapNotNull { it.call() }.map { it[23].toInt().toChar() })
            assertEquals("JUST SLOW", r[from].text!!.sliceArray(2..21).toString(Charsets.US_ASCII).trimEnd('\u0000'))
            assertEquals("three seconds", 12, to - from)
            assertEquals("$title: navigation is closed, so the arrow goes", hides, r[from].nav?.get(24) == '0'.code.toByte())
            assertTrue("nothing draws over the words", r.subList(from + 2, to + 1).all { it.nav == null })
            assertEquals("the arrow is back", 1, r[to + 1].icon())
            assertTrue("never in the clock", r.mapNotNull { it.nav }.none { "JUST" in it.toString(Charsets.US_ASCII) })
        }
        assertEquals("the chosen label starts and ends the call", setOf('X'), ride("800 m · Turn left", label = Frames.CallLabel.OTHER).mapNotNull { it.call() }.map { it[22].toInt().toChar() }.toSet())
        val soon = ride("800 m · Turn left", turnSoon = true)
        val end = soon.indexOfFirst { it.call()?.get(23) == '2'.code.toByte() }
        assertTrue("a turn coming up ends it", end in 1..9 && soon[end + 1].icon() == 4)
    }

    private fun Output.pop() = text?.takeIf { it[1] == '5'.code.toByte() }?.also { assertEquals("Y pops it up", 'Y'.code.toByte(), it[3]) }?.sliceArray(5..24)?.toString(Charsets.US_ASCII)?.trimEnd('\u0000')

    /** The rider didn't want CALLER above CHILL BRO, nor the arrow beside it. */
    @Test fun chillPopsUpWithoutLookingLikeACall() {
        val lane = org.json.JSONObject("""{"id":1,"tags":{"highway":"living_street"},"geometry":[{"lat":12.0,"lon":77.0},{"lat":12.02,"lon":77.0}]}""")
        for ((title, hides) in listOf("800 m · Turn left" to true, "120 m · Turn left" to false)) {
            val e = Engine(EngineConfig())
            e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, listOf(lane))
            val r = (0..60).map { q ->
                val t = q * 250L
                if (q % 4 == 0) { e.onMapsStep(maps(title, 2_000.0), t); e.onFix(Fix(LatLng(12.001 + q * 1e-5, 77.0), 10.0, 0.0, 5.0, t)) }
                e.tick(t, ten)
            }
            assertTrue("never a call", r.none { it.text?.get(1) == '2'.code.toByte() })
            assertTrue("$title: no message, so no SMS and no lamp", r.none { it.text != null || it.lamp })
            val from = r.indexOfFirst { it.noteLine != null }
            assertEquals(title, listOf("JUST", "SLOW", "DOWN"), r.drop(from).map { it.text(9..14).trim() }.distinct().take(3))
            assertTrue("navigation goes on, so the distance stays", r.drop(1).all { it.nav != null && it.nav!![24] == '1'.code.toByte() })
            assertEquals("$title: ! for three seconds", if (hides) (from until from + 12).toList() else emptyList<Int>(), r.indices.filter { r[it].nav?.get(2)?.toInt() == 46 })
            assertEquals("the arrow is back", 1, r[from + 12].icon())
        }
    }

    /** The rider's rule of 2 January 2027: the lamp is only for a warning ignored twice, and then only briefly. */
    @Test fun lampOnlyAfterTwoIgnoredWarnings() {
        val lane = org.json.JSONObject("""{"id":1,"tags":{"highway":"living_street"},"geometry":[{"lat":12.0,"lon":77.0},{"lat":12.02,"lon":77.0}]}""")
        for (guided in listOf(true, false)) for (heeds in listOf(false, true)) {
            val e = Engine(EngineConfig())
            e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, listOf(lane))
            var warnings = 0
            val lamps = ArrayList<Pair<Int, String>>()
            for (q in 0..1_600) {
                val t = q * 250L
                if (q % 4 == 0) {
                    if (guided) e.onMapsStep(maps("800 m · Turn left", 2_000.0), t)
                    e.onFix(Fix(LatLng(12.005, 77.0), if (heeds && q / 4 % 30 >= 15) 3.0 else 10.0, 0.0, 5.0, t))
                }
                val o = e.tick(t, ten)
                warnings += o.speech.count { it == Engine.SAY_SLOW_DOWN }
                o.pop()?.let { lamps += warnings to it }
            }
            assertTrue("$warnings", warnings >= 6)
            assertEquals("guided=$guided heeds=$heeds: one message on every third ignored warning", if (heeds) emptyList<Pair<Int, String>>() else listOf(3 to "SLOW DOWN", 6 to "SLOW DOWN"), lamps)
        }
    }

    /** The rider is fine with the lamp for bumps, 2 January 2027. */
    @Test fun bumpsUseTheLampOnceAndFuelDoesNot() {
        for (k in listOf(NoteKind.BUMP, NoteKind.FUEL)) {
            val e = Engine(EngineConfig())
            e.onMapsStep(maps("800 m · Turn left", 2_000.0), 0); e.onFix(Fix(LatLng(12.0, 77.0), 8.0, 0.0, 5.0, 0))
            e.post(Note(k, listOf("LONG WORDS"), listOf("WORD"), 9_000))
            val r = (1..40).map { e.tick(it * 250L, ten) }
            assertEquals(if (k == NoteKind.BUMP) listOf("LONG WORDS") else emptyList<String>(), r.mapNotNull { it.pop() })
            if (k == NoteKind.FUEL) assertEquals("WORD", r[0].text(9..14).trim())
        }
    }

    @Test fun streetNamePopsUpBeforeTheTurn() {
        fun names(title: String): List<String> {
            val e = Engine(EngineConfig(chill = false, roadNames = true))
            return (0..60).flatMap { q ->
                val t = q * 250L
                if (q % 4 == 0) { e.onMapsStep(maps(title, 2_000.0), t); e.onFix(Fix(LatLng(12.001, 77.0), 8.0, 0.0, 5.0, t)) }
                listOfNotNull(e.tick(t, ten).pop())
            }.distinct()
        }
        assertEquals(listOf("LINK RD"), names("300 m · Turn right onto Link Rd"))
        assertEquals(listOf("SILVER", "COUNTY RD"), names("300 m · Turn left at Birla Circle onto Silver County Rd"))
        assertEquals("where a shop is isn't a street", emptyList<String>(), names("300 m · Turn right after Some Shop (on the right)"))
    }

    @Test fun songNamesFitAndWaitForTurns() {
        fun song(t: String, a: String = "") = Engine.songNote(t, a, 12, 30_000)?.lines
        assertEquals(listOf("KESARIYA"), song("Kesariya (From \"Brahmastra\")"))
        assertEquals(listOf("TUM HI HO"), song("Tum Hi Ho - From Aashiqui 2"))
        assertEquals(listOf("BOHEMIAN", "RHAPSODY"), song("Bohemian Rhapsody - Remastered 2011"))
        assertEquals("a title it can't draw", listOf("ARIJIT SINGH"), song("केसरिया", "Arijit Singh"))
        assertNull(song("केसरिया", "अरिजीत")); assertNull(song("Advertisement", "Spotify"))
        fun shown(title: String): Boolean {
            val e = Engine(EngineConfig(chill = false, roadNames = false))
            e.onMapsStep(maps(title, 2_000.0), 0); e.onFix(Fix(LatLng(12.0, 77.0), 8.0, 0.0, 5.0, 0)); e.post(Engine.songNote("Kesariya", "", 12, 30_000)!!)
            return e.tick(250, ten).pop() == "KESARIYA"
        }
        assertTrue(shown("800 m · Turn left")); assertFalse("a turn comes first", shown("80 m · Turn left"))
    }

    /** On 24 December Maps drew its pin a little differently, and the cluster showed "!" for the last 2 km. */
    @Test fun destinationIsRecognisedEvenWithANewPin() {
        val key = "x00003e00630041004d8049804100234832dc16fc0ddc01fe03fe03de00000000"
        fun step(d: String, left: Double, k: String) = MapsParser.parse(MapsFields("$d · Some Shop", null, "Arrive 10:05", iconKey = k, progressLeft = left), ten)!!
        assertEquals(Turn.ARRIVE, step("2.0 km", 1_996.0, key).turn)
        val unseen = "x" + "a5".repeat(32)
        for ((d, left) in listOf("2.0 km" to 1_996.0, "1.1 km" to 1_149.0, "700 m" to 675.0, "120 m" to 119.0)) assertEquals(d, Turn.ARRIVE, step(d, left, unseen).turn)
        assertNull("still not guessed when the trip goes on", step("200 m", 900.0, unseen).turn)
        val e = Engine(EngineConfig(textSlot = TextSlot.BOTH))
        e.onMapsStep(step("60 m", 63.0, key), 0); e.tick(0, ten); e.onMapsEnded(1_000)
        val o = e.tick(1_000, ten)
        assertEquals("ITS  DONE  ", o.text(4..14)); assertEquals("BRO", o.text(18..22).trim()); assertEquals(9, o.icon())
    }

    @Test fun arrivalTimeWithoutAmOrPm() {
        fun eta(now: LocalTime, s: String) = MapsParser.parse(MapsFields("200 m · A", null, s), now)!!.eta
        assertEquals(LocalTime.of(13, 5), eta(LocalTime.of(12, 50), "Arrive 1:05"))
        assertEquals(LocalTime.of(1, 5), eta(LocalTime.of(0, 50), "Arrive 01:05"))
        assertEquals(LocalTime.of(0, 57), eta(LocalTime.of(0, 50), "Arrive 00:57"))
        assertEquals(LocalTime.of(12, 57), eta(LocalTime.of(12, 58), "Arrive 12:57"))
    }

    @Test fun everyKindOfRoadHasALimit() {
        fun way(id: Int, hw: String, lat: Double, dLon: Double) = org.json.JSONObject("""{"id":$id,"tags":{"highway":"$hw"},"geometry":[{"lat":$lat,"lon":${77 + dLon}},{"lat":${lat + 0.02},"lon":${77 + dLon}}]}""")
        val town = (2..6).map { org.json.JSONObject("""{"id":$it,"tags":{"highway":"residential"},"geometry":[{"lat":12.005,"lon":${77 + it * 0.0004}},{"lat":12.006,"lon":${77 + it * 0.0004}}]}""") }
        val p = LatLng(12.005, 77.0)
        fun limit(hw: String, inTown: Boolean) = StreetMap(p, 1_200.0, (if (inTown) town else emptyList()) + way(1, hw, 12.0, 0.0)).streetAt(p, 0.0)!!.kind.limitKmh
        assertEquals(listOf(100, 80, 80, 60, 50, 40, 40, 35, 25), listOf("motorway", "motorway_link", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "living_street").map { limit(it, true) })
        assertEquals(listOf(100, 80, 80, 80, 60, 60), listOf("motorway", "trunk", "primary", "secondary", "tertiary", "unclassified").map { limit(it, false) })
        fun signed(hw: String, sign: String) = way(1, hw, 12.0, 0.0).also { it.getJSONObject("tags").put("maxspeed", sign) }.let { StreetMap(p, 1_200.0, town + it).streetAt(p, 0.0)!!.limitKmh }
        assertEquals("a lower sign wins, a higher one doesn't", listOf(60, 100, 60, 80), listOf(signed("motorway", "60"), signed("motorway", "120"), signed("trunk", "60"), signed("trunk", "100")))
        fun beside(dLon: Double) = StreetMap(p, 1_200.0, listOf(way(1, "motorway", 12.0, 0.0), way(2, "service", 12.0, 0.00008))).streetAt(LatLng(12.005, 77 + dLon), 0.0)!!.kind
        assertEquals("on the road beside an expressway", StreetKind.NARROW, beside(0.00007))
        assertEquals(StreetKind.EXPRESS, beside(0.00001))
    }

    /** The rider saw that a road with many cuts is dangerous at a speed that is fine on a clear one. */
    @Test fun manySideRoadsLowerTheLimit() {
        val p = LatLng(12.005, 77.0)
        fun way(id: Int, hw: String, vararg pts: Pair<Double, Double>) = org.json.JSONObject("""{"id":$id,"tags":{"highway":"$hw"},"geometry":[${pts.joinToString { "{\"lat\":${it.first},\"lon\":${it.second}}" }}]}""")
        val town = (2..6).map { way(it, "residential", 12.005 to 77 + it * 0.0004, 12.006 to 77 + it * 0.0004) }
        // 27 m apart, beginning just ahead of the rider. The main road is split in two halfway, as it is on real maps.
        val nodes = (0..9).map { 12.0052 + it * 0.00025 }
        fun road(hw: String, sides: Int, heading: Double = 0.0): Street {
            val main = listOf(way(100, hw, 12.0 to 77.0, *nodes.take(5).map { it to 77.0 }.toTypedArray()), way(101, hw, *nodes.drop(4).map { it to 77.0 }.toTypedArray(), 12.02 to 77.0))
            val side = nodes.take(sides).mapIndexed { i, n -> way(200 + i, "service", n to 77.0, n to if (i % 2 == 0) 77.0003 else 76.9997) }
            return StreetMap(p, 1_200.0, town + main + side).streetAt(p, heading)!!
        }
        assertEquals("the road going on isn't an opening", 0, road("primary", 0).openings)
        assertEquals("both sides count", 7, road("primary", 7).openings)
        assertEquals("those behind don't", 0, road("primary", 7, heading = 180.0).openings)
        assertEquals(listOf(60, 50), listOf(road("primary", 4), road("primary", 5)).map { it.limitKmh })
        assertEquals(listOf(40, 30), listOf(road("tertiary", 8), road("tertiary", 9)).map { it.limitKmh })
        assertEquals(listOf(80, 60), listOf(road("motorway", 6), road("trunk", 6)).map { it.limitKmh })
        fun said(sides: Int, kmh: Double): List<String> {
            val e = Engine(EngineConfig()); val s = (0 until sides).mapIndexed { i, n -> way(200 + i, "service", nodes[n] to 77.0, nodes[n] to 77.0003) }
            e.streets = StreetMap(p, 1_200.0, town + way(100, "primary", 12.0 to 77.0, *nodes.map { it to 77.0 }.toTypedArray(), 12.02 to 77.0) + s)
            return (0..12).flatMap { q -> val t = q * 250L; if (q % 4 == 0) { e.onMapsStep(maps("800 m · Turn left", 2_000.0), t); e.onFix(Fix(p, kmh / 3.6, 0.0, 5.0, t)) }; e.tick(t, ten).speech }
        }
        assertEquals("55 on the dash is fine on a clear road", emptyList<String>(), said(0, 50.0))
        assertEquals(listOf("Side lanes. Ride slow."), said(7, 50.0))
        assertEquals(listOf("Just slow down a bit."), said(7, 65.0))
    }

    /** The rider wants the warnings on every ride, also on known roads without Google Maps. */
    @Test fun warnsWithoutDirections() {
        val lane = org.json.JSONObject("""{"id":1,"tags":{"highway":"living_street"},"geometry":[{"lat":12.0,"lon":77.0},{"lat":12.02,"lon":77.0}]}""")
        val e = Engine(EngineConfig())
        e.streets = StreetMap(LatLng(12.005, 77.0), 1_200.0, listOf(lane))
        // Fast for 5 s, then slow.
        val r = (0..100).map { q ->
            val t = q * 250L
            if (q % 4 == 0) e.onFix(Fix(LatLng(12.001 + q * 1e-5, 77.0), if (q < 20) 10.0 else 3.0, 0.0, 5.0, t))
            e.tick(t, ten)
        }
        assertEquals(listOf(Engine.SAY_SLOW_DOWN), r.flatMap { it.speech })
        assertTrue("no message, so no SMS and no lamp", r.none { it.text != null })
        val from = r.indexOfFirst { it.noteLine != null }
        assertTrue("nothing before", r.take(from).all { it.nav == null })
        assertEquals("a warning picture, never an arrow", setOf(Frames.NO_ICON), r.mapNotNull { it.nav }.map { it[2].toInt() }.toSet())
        assertEquals("on screen with the words", '1'.code.toByte(), r[from].nav!![24])
        assertEquals("closed afterwards", 3, r.count { it.nav?.get(24) == '0'.code.toByte() })
        assertNull("then left alone", r.last().nav)
    }

    @Test fun remindersAreRecordedAndFitTheRow() {
        assertTrue(app.copilot.android.CLIPS.keys.containsAll(listOf(Engine.SAY_SIDE_LANES, Engine.SAY_SLOW_DOWN, "Bump ahead.", "It's done, bro!")))
        assertTrue((Engine.SIDE_LANES + Engine.SLOW_DOWN).all { it.length <= 12 })
    }

    @Test fun mapsArrivalSaysItsDoneBro() {
        val e = Engine(EngineConfig(textSlot = TextSlot.MESSAGE))
        e.onMapsStep(read("In 100 m, your destination is on the left")!!, 0)
        e.tick(0, ten)
        e.onMapsStep(read("You have arrived")!!, 5_000)
        val o = e.tick(5_000, ten)
        assertEquals(listOf("It's done, bro!"), o.speech)
        assertEquals("ITS DONE BRO", o.noteLine)
        e.onMapsEnded(6_000)
        assertNotNull("message outlives the notification", e.tick(9_000, ten).nav)
        assertTrue((0..60).map { e.tick(26_000L + it * 250, ten) }.last().nav == null)
    }
}
