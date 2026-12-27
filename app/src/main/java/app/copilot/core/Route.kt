package app.copilot.core

import org.json.JSONArray
import org.json.JSONObject

data class Maneuver(
    val turn: Turn,
    /** Distance along the route where the turn is made. */
    val at: Double,
    /** Where it is finished: past a roundabout's exit, or just after a normal turn. */
    val end: Double,
    val road: String,
    val lanes: String? = null,
)

/** A place the rider asked to go through. The last one is the destination. */
data class Waypoint(val name: String, val pos: LatLng, val at: Double)

data class Pump(val name: String, val pos: LatLng, val at: Double, val food: String?)

enum class StreetKind(val limitKmh: Int) {
    /** Biggest first: order matters when two are close. MAIN is highways, and big roads outside town. */
    EXPRESS(100), MAIN(80), CITY_MAIN(60), CITY(50), LOCAL(40), COUNTRY(60),
    RESIDENTIAL(35), NARROW(25);

    companion object {
        fun of(highway: String, lanes: String?, width: String?): StreetKind {
            val base = highway.removeSuffix("_link")
            val w = width?.removeSuffix("m")?.trim()?.toDoubleOrNull()
            return when (base) {
                // A ramp is no place for expressway speed.
                "motorway" -> if (highway == base) EXPRESS else MAIN
                "living_street", "service", "track" -> NARROW
                "residential" -> if (lanes == "1" || (w != null && w <= 4)) NARROW else RESIDENTIAL
                "primary" -> CITY_MAIN
                "secondary" -> CITY
                "tertiary", "unclassified" -> if ((lanes?.toIntOrNull() ?: 0) >= 4) CITY else LOCAL
                else -> MAIN
            }
        }
    }
}

/** Tells a town from open country by how many residential streets are close by. */
class BuiltUp(ways: List<JSONObject>) {
    private val cells = HashMap<Pair<Int, Int>, HashSet<Long>>()
    private fun cell(v: Double) = Math.floor(v * 400).toInt() // About 275 m.

    init {
        for (w in ways) if (w.optJSONObject("tags")?.optString("highway") in setOf("residential", "living_street"))
            w.optJSONArray("geometry")?.objects()?.forEach { cells.getOrPut(cell(it.getDouble("lat")) to cell(it.getDouble("lon"))) { HashSet() } += w.getLong("id") }
    }

    fun at(p: LatLng): Boolean {
        val near = HashSet<Long>()
        for (x in -1..1) for (y in -1..1) cells[cell(p.lat) + x to cell(p.lon) + y]?.let { near += it }
        return near.size >= 4
    }

    /** City limits don't fit open country: big roads there are highways, small ones allow more. */
    fun kind(k: StreetKind, p: LatLng) = when (k) {
        StreetKind.CITY_MAIN, StreetKind.CITY -> if (at(p)) k else StreetKind.MAIN
        StreetKind.LOCAL -> if (at(p)) k else StreetKind.COUNTRY
        else -> k
    }
}

data class Street(val key: String, val name: String, val kind: StreetKind,
    /** Roads, lanes and gaps opening onto the next 300 m, from either side. */
    val openings: Int = 0,
    /** The posted limit, where OpenStreetMap has it. */
    val posted: Int? = null) {
    /** The limit when no side roads get in the way. Signs only count on the fast roads, where the kind alone says too little: a city flyover can be posted at 60. */
    val clearKmh get() = if (kind == StreetKind.EXPRESS || kind == StreetKind.MAIN) minOf(kind.limitKmh, posted ?: kind.limitKmh) else kind.limitKmh
    /** People and vehicles can come out of every opening, so a road with many of them gets a lower limit. */
    val busySides get() = openings >= if (clearKmh >= 50) MANY_ON_BIG_ROADS else MANY_ON_SMALL_ROADS
    val limitKmh get() = clearKmh.let { if (!busySides) it else if (it >= 80) it - 20 else if (it >= 50) it - 10 else minOf(it, 30) }

    companion object {
        /** Set from 1,000 points on the rider's own rides: the busiest quarter of big roads, the busiest third or so of small ones. */
        private const val MANY_ON_BIG_ROADS = 5
        private const val MANY_ON_SMALL_ROADS = 9
        fun posted(maxspeed: String?) = maxspeed?.removeSuffix("km/h")?.trim()?.toIntOrNull()?.takeIf { it in 20..120 }
    }
}

/** Pumps and street types fetched after the route itself; the route works without them. */
class RouteExtras(val streets: List<Street>, val streetOf: IntArray, val pumps: List<Pump>, val complete: Boolean,
    /** Nearby roads, only drawn in grey on the road view. */
    val side: List<List<LatLng>> = emptyList())

class Route(
    val id: String,
    val name: String,
    val line: Line,
    val maneuvers: List<Maneuver>,
    val waypoints: List<Waypoint>,
    val durationS: Double,
    val extras: RouteExtras? = null,
) {
    val length get() = line.length
    val destination get() = waypoints.last()

    fun streetAt(s: Double): Street? {
        val x = extras ?: return null
        return x.streets.getOrNull(x.streetOf.getOrElse(line.segmentAt(s)) { -1 })
    }

    fun with(extras: RouteExtras) = Route(id, name, line, maneuvers, waypoints, durationS, extras)
    fun renamed(newId: String, newName: String) = Route(newId, newName, line, maneuvers, waypoints, durationS, extras)

    fun toJson(): JSONObject = JSONObject().apply {
        put("v", 1); put("id", id); put("name", name); put("durationS", durationS)
        put("points", JSONArray().also { a -> line.points.forEach { a.put(it.lat); a.put(it.lon) } })
        put("maneuvers", JSONArray(maneuvers.map {
            JSONObject().put("turn", it.turn.name).put("at", it.at).put("end", it.end).put("road", it.road).putOpt("lanes", it.lanes)
        }))
        put("waypoints", JSONArray(waypoints.map {
            JSONObject().put("name", it.name).put("lat", it.pos.lat).put("lon", it.pos.lon).put("at", it.at)
        }))
        extras?.let { x ->
            put("extras", JSONObject().apply {
                put("complete", x.complete)
                put("side", JSONArray(x.side.map { w -> JSONArray(w.flatMap { listOf(it.lat, it.lon) }) }))
                put("streets", JSONArray(x.streets.map { JSONObject().put("key", it.key).put("name", it.name).put("kind", it.kind.name).putOpt("posted", it.posted) }))
                put("streetOf", JSONArray(x.streetOf.toList()))
                put("pumps", JSONArray(x.pumps.map {
                    JSONObject().put("name", it.name).put("lat", it.pos.lat).put("lon", it.pos.lon).put("at", it.at).putOpt("food", it.food)
                }))
            })
        }
    }

    companion object {
        fun fromJson(o: JSONObject): Route {
            val p = o.getJSONArray("points")
            val extras = o.optJSONObject("extras")?.let { x ->
                val of = x.getJSONArray("streetOf")
                RouteExtras(
                    streets = x.getJSONArray("streets").objects().map {
                        Street(it.getString("key"), it.getString("name"), StreetKind.valueOf(it.getString("kind")), posted = it.optInt("posted").takeIf { v -> v > 0 })
                    },
                    streetOf = IntArray(of.length()) { of.getInt(it) },
                    pumps = x.getJSONArray("pumps").objects().map {
                        Pump(it.getString("name"), it.pos(), it.getDouble("at"), it.optString("food").ifEmpty { null })
                    },
                    complete = x.getBoolean("complete"),
                    side = x.optJSONArray("side")?.let { a -> List(a.length()) { i -> a.getJSONArray(i).let { w -> List(w.length() / 2) { LatLng(w.getDouble(2 * it), w.getDouble(2 * it + 1)) } } } }.orEmpty(),
                )
            }
            return Route(
                id = o.getString("id"),
                name = o.getString("name"),
                line = Line(List(p.length() / 2) { LatLng(p.getDouble(2 * it), p.getDouble(2 * it + 1)) }),
                maneuvers = o.getJSONArray("maneuvers").objects().map {
                    Maneuver(Turn.valueOf(it.getString("turn")), it.getDouble("at"), it.getDouble("end"),
                        it.getString("road"), it.optString("lanes").ifEmpty { null })
                },
                waypoints = o.getJSONArray("waypoints").objects().map { Waypoint(it.getString("name"), it.pos(), it.getDouble("at")) },
                durationS = o.getDouble("durationS"),
                extras = extras,
            )
        }

        private fun JSONObject.pos() = LatLng(getDouble("lat"), getDouble("lon"))
    }
}

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

object Osrm {
    /** Metres past a turn at which it counts as finished. */
    const val CLEAR_M = 6.0

    private const val MAX_SNAP_M = 5_000.0

    class NoRoute(message: String) : Exception(message)

    /** [stops] are the requested stops in order, without the start point. */
    fun parse(json: String, id: String, name: String, stops: List<Pair<String, LatLng>>): Route {
        val root = JSONObject(json)
        if (root.optString("code") != "Ok") throw NoRoute(root.optString("message", root.optString("code", "No route")))
        // The server moves each point to the nearest road it knows, even one on another continent.
        root.optJSONArray("waypoints")?.objects()?.forEachIndexed { i, w ->
            if (w.optDouble("distance", 0.0) > MAX_SNAP_M) throw NoRoute(if (i == 0) "there's no road near you on the map. Your location may be wrong." else "there's no road near that place.")
        }
        val route = root.getJSONArray("routes").getJSONObject(0)
        val legs = route.getJSONArray("legs").objects()
        if (legs.size != stops.size) throw NoRoute("Unexpected answer from the route server")

        class Step(val o: JSONObject, val leg: Int, val first: Int)

        val points = ArrayList<LatLng>()
        val steps = ArrayList<Step>()
        legs.forEachIndexed { li, leg ->
            for (o in leg.getJSONArray("steps").objects()) {
                val g = decodePolyline6(o.getString("geometry"))
                g.forEachIndexed { i, p ->
                    if (points.isEmpty() || points.last() != p) points += p
                    if (i == 0) steps += Step(o, li, points.size - 1)
                }
            }
        }
        if (points.size < 2) throw NoRoute("Start and destination are the same place")
        val line = Line(points)

        val maneuvers = ArrayList<Maneuver>()
        val waypoints = ArrayList<Waypoint>()
        steps.forEachIndexed { i, st ->
            val m = st.o.getJSONObject("maneuver")
            val type = m.getString("type")
            val at = line.cum[st.first]
            if (type == "arrive") {
                val last = st.leg == legs.lastIndex
                val (label, pos) = stops[st.leg]
                waypoints += Waypoint(label, pos, at)
                maneuvers += Maneuver(if (last) Turn.ARRIVE else Turn.STOP, at, at, label)
                return@forEachIndexed
            }
            val round = type == "roundabout" || type == "rotary"
            val turn = turnOf(type, m.optString("modifier"), if (m.has("exit")) m.getInt("exit") else null) ?: return@forEachIndexed
            // A roundabout's own step ends at its exit, and the exit step carries the new road's name.
            val exitStep = if (round) steps.getOrNull(i + 1)?.takeIf { it.o.getJSONObject("maneuver").getString("type").startsWith("exit") } else null
            val end = if (exitStep != null) line.cum[exitStep.first] else at
            maneuvers += Maneuver(turn, at, end + CLEAR_M, roadName((exitStep ?: st).o), lanes(st.o))
        }
        return Route(id, name, line, maneuvers, waypoints, route.getDouble("duration"))
    }

    private fun roadName(o: JSONObject): String = o.optString("name").ifBlank { o.optString("ref") }.substringBefore(';').trim()

    /** Null for steps that need nothing from the rider, such as a road changing its name. */
    fun turnOf(type: String, modifier: String, exit: Int?): Turn? {
        val left = modifier.contains("left")
        val right = modifier.contains("right")
        val byModifier = when (modifier) {
            "left" -> Turn.LEFT
            "right" -> Turn.RIGHT
            "sharp left" -> Turn.SHARP_LEFT
            "sharp right" -> Turn.SHARP_RIGHT
            "slight left" -> Turn.SLIGHT_LEFT
            "slight right" -> Turn.SLIGHT_RIGHT
            "uturn" -> Turn.U_TURN
            else -> null
        }
        return when (type) {
            "depart", "notification", "exit roundabout", "exit rotary" -> null
            "new name" -> byModifier.takeUnless { modifier.startsWith("slight") }
            "roundabout", "rotary" -> Turn.roundabout(exit)
            "merge" -> if (left) Turn.MERGE_LEFT else if (right) Turn.MERGE_RIGHT else null
            "off ramp" -> if (left) Turn.EXIT_LEFT else if (right) Turn.EXIT_RIGHT else null
            "fork" -> if (left) Turn.KEEP_LEFT else if (right) Turn.KEEP_RIGHT else Turn.STRAIGHT
            else -> byModifier
        }
    }

    private fun lanes(step: JSONObject): String? {
        val lanes = step.optJSONArray("intersections")?.optJSONObject(0)?.optJSONArray("lanes")?.objects() ?: return null
        val ok = lanes.map { it.getBoolean("valid") }
        val n = ok.count { it }
        if (ok.size < 2 || n == 0 || n == ok.size) return null
        val which = if (n == 1) "lane" else "$n lanes"
        return when {
            ok.take(n).all { it } -> "use the left $which"
            ok.takeLast(n).all { it } -> "use the right $which"
            n == 1 -> "use lane ${ok.indexOf(true) + 1} from the left"
            else -> "use the middle lanes"
        }
    }
}

object Extras {
    private const val DRIVABLE = "motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|track|road"
    private const val POINTS_PER_QUERY = 60

    /** Overpass limits query size, so the route is asked about in pieces. */
    fun chunks(line: Line, toleranceM: Double): List<List<LatLng>> {
        // Long straight stretches need intermediate points only for progress, not accuracy.
        val kept = simplify(line.points, toleranceM).map { line.points[it] }
        return (0 until kept.size - 1 step POINTS_PER_QUERY).map { kept.subList(it, minOf(kept.size, it + POINTS_PER_QUERY + 1)) }
    }

    private fun coords(p: List<LatLng>) = p.joinToString(",") { "%.6f,%.6f".format(java.util.Locale.ROOT, it.lat, it.lon) }

    fun streetQuery(chunk: List<LatLng>) =
        "[out:json][timeout:25];way(around:12,${coords(chunk)})[highway~\"^($DRIVABLE)(_link)?\$\"];out tags geom;"

    fun pumpQuery(chunk: List<LatLng>) =
        "[out:json][timeout:25];nwr[amenity=fuel](around:250,${coords(chunk)})->.f;" +
            "nwr[amenity~\"^(restaurant|cafe|fast_food|food_court)\$\"](around.f:200)->.e;(.f;.e;);out center tags;"

    private class Seg(val a: LatLng, val b: LatLng, val bearing: Double, val street: Int)

    /**
     * Street of every route segment, or -1. Matching is by geometry: the public OSRM server rounds
     * large OSM node ids, so ids can't be trusted, but its lines lie exactly on OSM's.
     */
    fun matchStreets(line: Line, ways: List<JSONObject>): Pair<List<Street>, IntArray> {
        val streets = ArrayList<Street>()
        val grid = HashMap<Long, MutableList<Seg>>()
        val seen = HashSet<Long>()
        val town = BuiltUp(ways)
        for (w in ways) {
            if (!seen.add(w.getLong("id"))) continue
            val tags = w.optJSONObject("tags") ?: continue
            val g = (w.optJSONArray("geometry") ?: continue).objects().map { LatLng(it.getDouble("lat"), it.getDouble("lon")) }
            val name = tags.optString("name")
            streets += Street(name.ifEmpty { "way/${w.getLong("id")}" }, name,
                town.kind(StreetKind.of(tags.getString("highway"), tags.optString("lanes"), tags.optString("width")), g[g.size / 2]), posted = Street.posted(tags.optString("maxspeed")))
            for ((a, b) in g.zipWithNext()) {
                val seg = Seg(a, b, bearing(a, b), streets.lastIndex)
                for (x in cell(minOf(a.lat, b.lat)) - 1..cell(maxOf(a.lat, b.lat)) + 1)
                    for (y in cell(minOf(a.lon, b.lon)) - 1..cell(maxOf(a.lon, b.lon)) + 1)
                        grid.getOrPut(key(x, y)) { ArrayList() } += seg
            }
        }
        val of = IntArray(line.points.size - 1) { i ->
            val a = line.points[i]
            val b = line.points[i + 1]
            val mid = LatLng((a.lat + b.lat) / 2, (a.lon + b.lon) / 2)
            val dir = bearing(a, b)
            var best = -1
            var bestD = 4.0
            for (s in grid[key(cell(mid.lat), cell(mid.lon))].orEmpty()) {
                val turn = angleDiff(dir, s.bearing)
                if (minOf(turn, 180 - turn) > 25) continue
                val d = projectOn(mid, s.a, s.b).second
                if (d < bestD) { bestD = d; best = s.street }
            }
            best
        }
        return streets to of
    }

    /** Roads touching the route, thinned out. Capped so a long tour can't fill the phone's memory. */
    fun sideRoads(ways: List<JSONObject>): List<List<LatLng>> = ways.distinctBy { it.getLong("id") }.take(4_000).mapNotNull { w ->
        val g = w.optJSONArray("geometry")?.objects()?.map { LatLng(it.getDouble("lat"), it.getDouble("lon")) } ?: return@mapNotNull null
        if (g.size < 2) null else simplify(g, 4.0).map { g[it] }
    }

    private fun cell(deg: Double) = Math.floor(deg / 0.002).toLong()
    private fun key(x: Long, y: Long) = x * 1_000_003L + y

    fun matchPumps(line: Line, elements: List<JSONObject>): List<Pump> = pumps(elements) { pos ->
        line.match(pos, 0.0, line.length)?.takeIf { it.lateral <= 300 }?.along
    }

    fun pumpsNear(from: LatLng, elements: List<JSONObject>): List<Pump> = pumps(elements) { distM(from, it) }

    private fun pumps(elements: List<JSONObject>, place: (LatLng) -> Double?): List<Pump> {
        class Place(val name: String, val amenity: String, val pos: LatLng)
        val places = elements.distinctBy { it.getString("type") + it.getLong("id") }.mapNotNull { e ->
            val tags = e.optJSONObject("tags") ?: return@mapNotNull null
            val c = if (e.has("lat")) e else e.optJSONObject("center") ?: return@mapNotNull null
            Place(tags.optString("brand").ifEmpty { tags.optString("name") }, tags.optString("amenity"), LatLng(c.getDouble("lat"), c.getDouble("lon")))
        }
        val food = places.filter { it.amenity != "fuel" }
        return places.filter { it.amenity == "fuel" }.mapNotNull { f ->
            val at = place(f.pos) ?: return@mapNotNull null
            val eat = food.minByOrNull { distM(it.pos, f.pos) }?.takeIf { distM(it.pos, f.pos) <= 220 }
            Pump(f.name.ifEmpty { "Fuel" }, f.pos, at, eat?.name?.ifEmpty { "food" })
        }.sortedBy { it.at }
    }
}
