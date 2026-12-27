package app.copilot.core

/** One GPS reading. [timeMs] is on the same steady clock as every other time in the engine. */
data class Fix(val pos: LatLng, val speed: Double, val bearing: Double?, val accuracyM: Double, val timeMs: Long)

enum class NavStatus { JOINING, ON_ROUTE, OFF_ROUTE, GPS_LOST, ARRIVED }

data class NavView(
    val status: NavStatus,
    val along: Double,
    val next: Maneuver?,
    val afterNext: Maneuver?,
    val toNext: Double,
    val remaining: Double,
    val secondsLeft: Double,
)

/**
 * Follows the rider along a route. Between GPS readings the position is carried forward at the last
 * speed, so the countdown stays smooth, but never for more than [MAX_COAST_MS].
 */
class Tracker(val route: Route) {
    private var matched = 0.0
    private var matchedAt: Long? = null
    private var speed = 0.0
    private var shown = 0.0
    private var bad = 0
    private var joined = false
    private var off = false
    private var arrived = false
    private var nextStop = 0
    private var lastFixAt: Long? = null

    /** Stops not reached yet, for planning a new route. */
    val stopsLeft: List<Waypoint> get() = route.waypoints.drop(nextStop)

    fun onFix(f: Fix) {
        if (arrived || f.accuracyM > MAX_ACCURACY_M) return
        if (lastFixAt?.let { f.timeMs <= it } == true) return
        lastFixAt = f.timeMs
        val line = route.line
        val moving = f.speed > 2.5
        val since = matchedAt?.let { (f.timeMs - it) / 1000.0 } ?: 0.0
        val predicted = matched + f.speed * since
        // Don't jump past a stop that hasn't been visited: loops cross themselves.
        val limit = (route.waypoints.getOrNull(nextStop)?.at ?: line.length)

        fun headingOff(along: Double) =
            if (moving && f.bearing != null) angleDiff(f.bearing, line.bearingAt(along)) else 0.0

        fun search(from: Double, to: Double) = line.match(f.pos, from, minOf(to, limit)) {
            (headingOff(it) - 50).coerceAtLeast(0.0) * 0.4 + Math.abs(it - predicted) * 0.02
        }

        val reach = if (joined) maxOf(120.0, f.speed * since * 1.6 + 60) else JOIN_WINDOW_M
        val near = search(matched - 60, matched + reach)
        val allowed = 22 + f.accuracyM.coerceAtMost(25.0)
        val good = near != null && near.lateral <= allowed && headingOff(near.along) < 100

        if (good && !off) {
            accept(near.along, f)
        } else if (off || bad >= 2) {
            // Already lost: accept a rejoin anywhere between the last stop and the next one.
            val floor = if (nextStop == 0) 0.0 else route.waypoints[nextStop - 1].at
            val again = line.match(f.pos, floor, limit) { headingOff(it) * 0.4 + Math.abs(it - matched) * 0.002 }
            if (again != null && again.lateral <= 20 && headingOff(again.along) < 45 && (moving || again.lateral <= 12)) accept(again.along, f)
            else if (moving) miss(near?.lateral)
        } else if (moving) {
            miss(near?.lateral)
        }
        speed = f.speed

        val stop = route.waypoints.getOrNull(nextStop) ?: return
        val last = nextStop == route.waypoints.lastIndex
        val close = distM(f.pos, stop.pos)
        val reached = joined && !off && matched >= stop.at - 15 ||
            joined && matched >= stop.at - 400 && (close < 35 || close < 90 && !moving)
        if (reached) {
            nextStop++
            if (last) arrived = true else {
                matched = maxOf(matched, stop.at)
                off = false
                bad = 0
            }
        }
    }

    private fun accept(along: Double, f: Fix) {
        if (off || !joined) shown = along
        matched = along
        matchedAt = f.timeMs
        bad = 0
        off = false
        joined = true
    }

    private fun miss(lateral: Double?) {
        bad++
        val needed = if (!joined) 8 else if (lateral == null || lateral > 45) 2 else 3
        if (bad >= needed) off = true
    }

    fun view(now: Long): NavView {
        val age = lastFixAt?.let { now - it } ?: Long.MAX_VALUE
        val status = when {
            arrived -> NavStatus.ARRIVED
            age > LOST_AFTER_MS -> NavStatus.GPS_LOST
            off -> NavStatus.OFF_ROUTE
            !joined -> NavStatus.JOINING
            else -> NavStatus.ON_ROUTE
        }
        if (status == NavStatus.ON_ROUTE) {
            val coast = (now - (matchedAt ?: now)).coerceIn(0, MAX_COAST_MS) / 1000.0
            val est = (matched + speed * coast).coerceAtMost(route.length)
            // Small backward steps are GPS noise; a large one is a real correction.
            shown = if (est >= shown || shown - est > 25) est else shown
        }
        val i = route.maneuvers.indexOfFirst { it.end > shown || it.turn == Turn.ARRIVE || it.turn == Turn.STOP && it.at > stopFloor() }
        val next = route.maneuvers.getOrNull(i)
        val target = when {
            next == null -> route.length
            shown > next.at -> next.end
            else -> next.at
        }
        val remaining = (route.length - shown).coerceAtLeast(0.0)
        return NavView(
            status, shown, next, if (i < 0) null else route.maneuvers.getOrNull(i + 1),
            (target - shown).coerceAtLeast(0.0), remaining,
            if (route.length > 0) route.durationS * remaining / route.length else 0.0,
        )
    }

    private fun stopFloor() = if (nextStop == 0) -1.0 else route.waypoints[nextStop - 1].at

    companion object {
        const val MAX_ACCURACY_M = 50.0
        const val MAX_COAST_MS = 2_500L
        const val LOST_AFTER_MS = 5_000L
        private const val JOIN_WINDOW_M = 500.0
    }
}
