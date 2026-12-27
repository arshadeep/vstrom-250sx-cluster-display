package app.copilot.core

import org.json.JSONObject

/** Streets around the rider, for telling a lane from a main road when no planned route is running. */
class StreetMap(val centre: LatLng, val radiusM: Double, ways: List<JSONObject>) {
    private class Way(val street: Street, val points: List<LatLng>)

    private val town = BuiltUp(ways)
    private val all = ways.mapNotNull { w ->
        val tags = w.optJSONObject("tags") ?: return@mapNotNull null
        val name = tags.optString("name")
        val points = (w.optJSONArray("geometry") ?: return@mapNotNull null).objects().map { LatLng(it.getDouble("lat"), it.getDouble("lon")) }
        Way(Street(name.ifEmpty { "way/${w.getLong("id")}" }, name, StreetKind.of(tags.getString("highway"), tags.optString("lanes"), tags.optString("width")), posted = Street.posted(tags.optString("maxspeed"))), points)
    }

    private class Spot(val way: Way, val i: Int)
    /** Roads that meet share a point in OpenStreetMap. */
    private val meets = HashMap<LatLng, MutableList<Spot>>().apply { for (w in all) w.points.forEachIndexed { i, p -> getOrPut(p) { ArrayList(2) }.add(Spot(w, i)) } }

    fun covers(p: LatLng) = distM(p, centre) < radiusM - 100

    /** Null when unsure. A main road nearly as close as a lane wins, so a service road beside a highway never nags. An expressway must be the closest: bikes often have to use the road beside it. */
    fun streetAt(p: LatLng, heading: Double): Street? {
        val near = all.mapNotNull { w ->
            var on: Near? = null
            for (i in 0 until w.points.size - 1) {
                val turn = angleDiff(heading, bearing(w.points[i], w.points[i + 1]))
                if (minOf(turn, 180 - turn) > 30) continue
                val d = projectOn(p, w.points[i], w.points[i + 1]).second
                if (d <= 18 && d < (on?.d ?: 99.0)) on = Near(w, i, turn <= 90, d)
            }
            on
        }
        val best = near.minByOrNull { it.d } ?: return null
        val at = near.filter { it.d <= best.d + 12 && (it === best || it.way.street.kind != StreetKind.EXPRESS) }.minBy { it.way.street.kind.ordinal }
        return at.way.street.copy(kind = town.kind(at.way.street.kind, p), openings = openings(p, at))
    }

    private class Near(val way: Way, val i: Int, val forward: Boolean, val d: Double)

    /** Follows the road ahead, bends included, and counts what joins it. A crossing counts twice: once for each side. */
    private fun openings(p: LatLng, from: Near): Int {
        var way = from.way; var next = if (from.forward) from.i + 1 else from.i
        var at = p; var gone = 0.0; var count = 0
        var course = way.points.let { if (from.forward) bearing(it[from.i], it[from.i + 1]) else bearing(it[from.i + 1], it[from.i]) }
        val seen = HashSet<LatLng>()
        while (true) {
            val here = way.points[next]
            val step = distM(at, here)
            gone += step
            if (gone > AHEAD_M || !seen.add(here)) return count
            if (step > 0.5) course = bearing(at, here)
            var on: Pair<Way, Int>? = null
            var least = 35.0
            for (s in meets[here].orEmpty()) for (d in intArrayOf(1, -1)) {
                val to = s.way.points.getOrNull(s.i + d) ?: continue
                if (to == here) continue
                val turn = angleDiff(bearing(here, to), course)
                if (turn in 35.0..150.0) count++ else if (turn < least) { least = turn; on = s.way to s.i + d }
            }
            val (w, n) = on ?: return count
            way = w; next = n; at = here
        }
    }

    companion object {
        private const val AHEAD_M = 300.0
        fun query(p: LatLng, radiusM: Int) = "[out:json][timeout:25];way(around:$radiusM,${"%.3f,%.3f".format(java.util.Locale.ROOT, p.lat, p.lon)})" +
            "[highway~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service)(_link)?\$\"];out tags geom;"
    }
}
