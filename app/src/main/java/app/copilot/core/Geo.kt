package app.copilot.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLng(val lat: Double, val lon: Double)

private const val EARTH_M = 6_371_008.8
private const val RAD = Math.PI / 180

fun distM(a: LatLng, b: LatLng): Double {
    val dLat = (b.lat - a.lat) * RAD
    val dLon = (b.lon - a.lon) * RAD
    val h = sin(dLat / 2).let { it * it } + cos(a.lat * RAD) * cos(b.lat * RAD) * sin(dLon / 2).let { it * it }
    return 2 * EARTH_M * atan2(sqrt(h), sqrt(1 - h))
}

/** Bearing in degrees, 0 = north, clockwise. */
fun bearing(a: LatLng, b: LatLng): Double {
    val x = (b.lon - a.lon) * cos((a.lat + b.lat) / 2 * RAD)
    val y = b.lat - a.lat
    return (atan2(x, y) / RAD + 360) % 360
}

/** Smallest angle between two bearings, 0..180. */
fun angleDiff(a: Double, b: Double): Double = abs(((a - b) % 360 + 540) % 360 - 180)

fun offset(p: LatLng, bearingDeg: Double, meters: Double): LatLng {
    val dLat = meters * cos(bearingDeg * RAD) / (EARTH_M * RAD)
    val dLon = meters * sin(bearingDeg * RAD) / (EARTH_M * RAD * cos(p.lat * RAD))
    return LatLng(p.lat + dLat, p.lon + dLon)
}

data class Projection(val segment: Int, val along: Double, val lateral: Double)

/** Closest point to [p] on segment a-b: fraction along it and distance from it in metres. */
fun projectOn(p: LatLng, a: LatLng, b: LatLng): Pair<Double, Double> {
    val k = EARTH_M * RAD
    val c = cos(p.lat * RAD)
    val ax = (a.lon - p.lon) * k * c
    val ay = (a.lat - p.lat) * k
    val dx = (b.lon - a.lon) * k * c
    val dy = (b.lat - a.lat) * k
    val len2 = dx * dx + dy * dy
    val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
    return t to hypot(ax + t * dx, ay + t * dy)
}

/** A line with the running distance to each of its points. */
class Line(val points: List<LatLng>) {
    init { require(points.size >= 2) { "A line needs at least two points" } }

    val cum = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) c[i] = c[i - 1] + distM(points[i - 1], points[i])
    }
    val length: Double get() = cum.last()

    /** Index of the segment containing distance [s]. */
    fun segmentAt(s: Double): Int {
        var lo = 0
        var hi = points.size - 2
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (cum[mid] <= s) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun pointAt(s: Double): LatLng {
        val d = s.coerceIn(0.0, length)
        val i = segmentAt(d)
        val len = cum[i + 1] - cum[i]
        val t = if (len == 0.0) 0.0 else (d - cum[i]) / len
        val a = points[i]
        val b = points[i + 1]
        return LatLng(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
    }

    /** Direction of travel at [s], measured over a few metres so tiny segments don't skew it. */
    fun bearingAt(s: Double): Double {
        val from = (s - 4).coerceIn(0.0, length)
        val to = (s + 4).coerceIn(0.0, length)
        return bearing(pointAt(from), pointAt(to))
    }

    /** Best match for [p] between distances [from] and [to]; [cost] adds a penalty per candidate. */
    fun match(p: LatLng, from: Double, to: Double, cost: (along: Double) -> Double = { 0.0 }): Projection? {
        val last = segmentAt(to.coerceIn(0.0, length))
        var best: Projection? = null
        var bestCost = Double.MAX_VALUE
        for (i in segmentAt(from.coerceIn(0.0, length))..last) {
            val (t, lateral) = projectOn(p, points[i], points[i + 1])
            if (lateral >= bestCost) continue
            val along = cum[i] + t * (cum[i + 1] - cum[i])
            if (along < from - 1 || along > to + 1) continue
            val c = lateral + cost(along)
            if (c < bestCost) {
                bestCost = c
                best = Projection(i, along, lateral)
            }
        }
        return best
    }
}

fun decodePolyline6(s: String): List<LatLng> {
    val out = ArrayList<LatLng>()
    var i = 0
    var lat = 0L
    var lon = 0L
    fun next(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val b = s[i++].code - 63
            result = result or ((b and 31).toLong() shl shift)
            shift += 5
            if (b < 32) break
        }
        return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
    }
    while (i < s.length) {
        lat += next()
        lon += next()
        out += LatLng(lat / 1e6, lon / 1e6)
    }
    return out
}

/** Douglas-Peucker, iterative so a 200 km route can't overflow the stack. Returns kept indices. */
fun simplify(points: List<LatLng>, toleranceM: Double): List<Int> {
    if (points.size <= 2) return points.indices.toList()
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.size - 1] = true
    val stack = ArrayDeque<Pair<Int, Int>>()
    stack.addLast(0 to points.size - 1)
    while (stack.isNotEmpty()) {
        val (a, b) = stack.removeLast()
        var worst = -1
        var worstD = toleranceM
        for (k in a + 1 until b) {
            val d = projectOn(points[k], points[a], points[b]).second
            if (d > worstD) { worstD = d; worst = k }
        }
        if (worst >= 0) {
            keep[worst] = true
            stack.addLast(a to worst)
            stack.addLast(worst to b)
        }
    }
    return points.indices.filter { keep[it] }
}
