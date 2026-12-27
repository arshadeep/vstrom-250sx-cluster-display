package app.copilot

import app.copilot.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RouteTest {
    @Test fun parsesBangaloreRoute() {
        val r = Sim.route()
        assertEquals(10_972.0, r.length, 40.0)
        assertEquals(listOf("Lalbagh", "Cubbon Park"), r.waypoints.map { it.name })
        assertEquals(1, r.maneuvers.count { it.turn == Turn.STOP })
        assertEquals(Turn.ARRIVE, r.maneuvers.last().turn)
        assertEquals("Kamaraj Road", r.maneuvers.first().road)
        assertEquals(110.0, r.maneuvers.first().at, 2.0)
        r.maneuvers.zipWithNext { a, b -> assertTrue(b.at >= a.at) }
        assertTrue("name changes are not turns", r.maneuvers.none { it.road == "Raj Bhavan Road" })
    }

    @Test fun survivesSaveAndLoad() {
        val r = Sim.route()
        val x = RouteExtras(listOf(Street("a", "A", StreetKind.NARROW)), IntArray(r.line.points.size - 1) { it % 2 - 1 }, listOf(Pump("P", LatLng(1.0, 2.0), 5.0, null)), true)
        val b = Route.fromJson(JSONObject(r.with(x).toJson().toString()))
        assertEquals(r.maneuvers, b.maneuvers)
        assertEquals(r.waypoints, b.waypoints)
        assertEquals(r.line.points, b.line.points)
        assertEquals(x.pumps, b.extras!!.pumps)
        assertArrayEquals(x.streetOf, b.extras!!.streetOf)
    }

    @Test fun badServerAnswersAreReported() {
        for (j in listOf("""{"code":"NoRoute","message":"none"}""", """{"code":"Ok","routes":[{"duration":1,"legs":[]}]}"""))
            assertThrows(Osrm.NoRoute::class.java) { Osrm.parse(j, "x", "x", listOf("End" to LatLng(0.0, 0.0))) }
    }

    @Test fun refusesRoutesFromTheWrongPlace() {
        val good = JSONObject(javaClass.getResource("/blr.json")!!.readText())
        val stops = Sim.route().waypoints.map { it.name to it.pos }
        fun with(vararg d: Double) = JSONObject(good.toString()).put("waypoints", org.json.JSONArray(d.map { JSONObject().put("distance", it) })).toString()
        Osrm.parse(with(12.0, 40.0, 900.0), "x", "x", stops)
        assertThrows(Osrm.NoRoute::class.java) { Osrm.parse(with(8_000_000.0, 4.0, 4.0), "x", "x", stops) }
        assertThrows(Osrm.NoRoute::class.java) { Osrm.parse(with(4.0, 4.0, 9_000.0), "x", "x", stops) }
    }

    @Test fun matchesStreetAndIgnoresCrossRoads() {
        val line = Line(listOf(LatLng(12.0, 77.0), LatLng(12.001, 77.0), LatLng(12.002, 77.0)))
        fun way(id: Int, hw: String, vararg p: Pair<Double, Double>) = JSONObject().put("id", id).put("tags", JSONObject().put("highway", hw).put("name", hw))
            .put("geometry", org.json.JSONArray(p.map { JSONObject().put("lat", it.first).put("lon", it.second) }))
        val (streets, of) = Extras.matchStreets(line, listOf(
            way(1, "residential", 12.0 to 77.0, 12.002 to 77.0),
            way(2, "service", 12.0005 to 76.999, 12.0005 to 77.001),
            way(3, "primary", 12.0 to 77.0001, 12.002 to 77.0001)))
        assertTrue(of.all { streets[it].kind == StreetKind.RESIDENTIAL })
    }

    /** The spec's targets: within 20 m, the next turn inside a second, and the right arrival text. */
    @Test fun ridesBangaloreWithinTargets() {
        val r = Sim.route()
        for (seed in 1L..8L) {
            val e = Engine(EngineConfig(textSlot = TextSlot.MESSAGE))
            e.start(r)
            var worst = 0.0
            var arrived = false
            Sim.ride(e, r.line, seed) { s ->
                val v = s.out.view!!
                assertFalse("seed $seed left the route at ${s.trueS}", s.out.offRoute)
                if (v.status == NavStatus.ON_ROUTE && s.now > 5_000) worst = maxOf(worst, Math.abs(v.along - s.trueS))
                if (v.status == NavStatus.ARRIVED) arrived = true
                val next = r.maneuvers.first { it.end > v.along || it.turn == Turn.ARRIVE }
                if (v.status == NavStatus.ON_ROUTE && s.out.text != null) assertTrue("text near a turn", v.toNext > 100)
                if (v.status == NavStatus.ON_ROUTE && next.turn != Turn.STOP) assertSame(next, v.next)
            }
            assertTrue("seed $seed arrived", arrived)
            assertTrue("seed $seed worst error $worst m", worst < 20)
        }
    }
}
