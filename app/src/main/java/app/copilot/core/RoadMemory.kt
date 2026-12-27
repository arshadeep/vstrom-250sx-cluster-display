package app.copilot.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

data class Bump(val pos: LatLng, val bearing: Double, val hits: Int, val misses: Int, val manual: Boolean, val lastRide: String) {
    /** One jolt could be anything; two rides hitting the same spot is a pothole or speed breaker. */
    val trusted get() = manual || hits >= 2
}

/** Potholes and speed breakers felt or marked on earlier rides. */
class RoadMemory(json: JSONArray? = null) {
    val bumps = ArrayList<Bump>()
    private val warned = HashSet<LatLng>()
    private val passing = HashMap<LatLng, Long>()

    init {
        json?.objects()?.forEach {
            bumps += Bump(LatLng(it.getDouble("lat"), it.getDouble("lon")), it.getDouble("b"), it.getInt("h"), it.getInt("m"), it.getBoolean("x"), it.getString("r"))
        }
    }

    fun toJson() = JSONArray(bumps.map {
        JSONObject().put("lat", it.pos.lat).put("lon", it.pos.lon).put("b", it.bearing).put("h", it.hits).put("m", it.misses).put("x", it.manual).put("r", it.lastRide)
    })

    fun startRide() { warned.clear(); passing.clear() }

    fun record(pos: LatLng, bearing: Double, ride: String, manual: Boolean) {
        val i = bumps.indexOfFirst { angleDiff(it.bearing, bearing) < 60 && distM(it.pos, pos) < 25 }
        if (i < 0) { bumps += Bump(pos, bearing, 1, 0, manual, ride); warned += pos; return }
        val b = bumps[i]
        passing.remove(b.pos)
        bumps[i] = b.copy(hits = if (b.lastRide == ride) b.hits else b.hits + 1, manual = b.manual || manual, lastRide = ride)
    }

    /** Returns true once when a trusted bump is a few seconds ahead. */
    fun check(f: Fix, ride: String): Boolean {
        val dir = f.bearing ?: return false
        if (f.speed < 4) return false
        settle(f.timeMs, ride)
        var warn = false
        for (b in bumps) {
            if (abs(b.pos.lat - f.pos.lat) > 0.003 || angleDiff(b.bearing, dir) > 45) continue
            val d = distM(f.pos, b.pos)
            if (d > 250) continue
            val a = Math.toRadians(bearing(f.pos, b.pos) - dir)
            val ahead = d * cos(a)
            if (abs(d * sin(a)) > 18) continue
            if (ahead in 0.0..15.0 && b.lastRide != ride) passing.putIfAbsent(b.pos, f.timeMs)
            val seconds = ahead / f.speed
            if (b.trusted && seconds in 2.0..7.0 && warned.add(b.pos)) warn = true
        }
        return warn
    }

    /** Forget spots that have been ridden over smoothly several times: the road was fixed. */
    private fun settle(now: Long, ride: String) {
        val done = passing.filterValues { now - it > 5_000 }.keys.toList()
        for (p in done) {
            passing.remove(p)
            val i = bumps.indexOfFirst { it.pos == p }
            if (i < 0) continue
            val b = bumps[i].copy(misses = bumps[i].misses + 1, lastRide = ride)
            if (b.misses >= b.hits + 3) bumps.removeAt(i) else bumps[i] = b
        }
    }
}

/** Finds jolts in raw accelerometer data, judged against the engine's own vibration. */
class JoltDetector {
    private var baseline = 2.0
    private var last = 0L

    fun onSample(x: Float, y: Float, z: Float, now: Long, speed: Double): Boolean {
        val dev = abs(kotlin.math.sqrt((x * x + y * y + z * z).toDouble()) - 9.81)
        val jolt = dev > maxOf(9.0, baseline * 4.5) && speed >= 4 && now - last > 3_000
        baseline += (minOf(dev, 12.0) - baseline) * 0.004
        if (jolt) last = now
        return jolt
    }
}
