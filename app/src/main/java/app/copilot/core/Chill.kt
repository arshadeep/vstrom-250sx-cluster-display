package app.copilot.core

/** Decides when a rider is going needlessly fast for the street or the traffic. */
class Chill {
    enum class Reason { STREET, SIDE_ROADS, TRAFFIC, STOP_START }

    private var overStreetSince: Long? = null
    private var overTrafficSince: Long? = null
    private var lastShown: Long? = null
    private var expressSince: Long? = null
    /** The rider has slowed down since the last reminder, so going fast again is a new event. */
    private var slowed = false
    /** Warnings in a row without the rider staying under the limit for [HEEDED_MS]. */
    private var unheeded = 0
    private var underSince: Long? = null
    /** The warning just returned comes after [IGNORED] that were ignored, so it may use the lamp. */
    var insist = false
        private set
    /** About one speed a second, for judging the traffic. */
    private val speeds = ArrayDeque<Pair<Long, Double>>()
    private val swings = ArrayDeque<Long>()
    private var low = Double.MAX_VALUE
    private var high = 0.0

    /**
     * Call a few times a second. While [canShow] is false nothing is used up: the reminder comes as soon as it can be seen.
     */
    fun update(now: Long, kmh: Double, street: Street?, canShow: Boolean, muted: Set<String>): Reason? {
        // Judged before this moment's speed is added, so a burst doesn't hide the crawl it came out of.
        val crawl = crawlSpeed()
        if (speeds.isEmpty() || now - speeds.last().first >= 1_000) speeds.addLast(now to kmh)
        while (speeds.first().first < now - WINDOW_MS) speeds.removeFirst()
        while (swings.isNotEmpty() && swings.first() < now - WINDOW_MS) swings.removeFirst()
        trackSwings(now, kmh)

        val quiet = street != null && street.key in muted
        val limit = street?.limitKmh?.takeIf { !quiet }
        if (street?.kind == StreetKind.EXPRESS) { if (expressSince == null) expressSince = now } else if (street != null) expressSince = null
        // The full limit is for an empty expressway. Traffic can only be told from how slow the rider has had to go on it.
        val full = limit != null && expressSince?.let { slowSince(it) } == true && limit > BUSY_EXPRESS_KMH
        overStreetSince = since(overStreetSince, now, kmh, if (full) BUSY_EXPRESS_KMH.toDouble() else limit?.toDouble())
        // Traffic moving off on a highway or an open country road isn't a crowded lane.
        val crowded = crawl != null && !quiet && street?.kind != StreetKind.EXPRESS && street?.kind != StreetKind.MAIN && street?.kind != StreetKind.COUNTRY
        overTrafficSince = since(overTrafficSince, now, kmh, if (crowded) maxOf(30.0, crawl!! * 1.6) else null)

        if (overStreetSince == null && overTrafficSince == null) {
            slowed = true
            val from = underSince ?: now.also { underSince = it }
            if (now - from >= HEEDED_MS) unheeded = 0
        } else underSince = null

        val reason = when {
            overStreetSince?.let { now - it >= HOLD_MS } == true -> when {
                kmh > street!!.clearKmh -> Reason.STREET
                kmh > street.limitKmh -> Reason.SIDE_ROADS
                else -> if (full) Reason.TRAFFIC else Reason.SIDE_ROADS
            }
            overTrafficSince?.let { now - it >= HOLD_MS } == true -> Reason.TRAFFIC
            swings.size >= 3 && crowded && kmh > 25 -> Reason.STOP_START
            else -> null
        } ?: return null
        if (!canShow || lastShown?.let { now - it < quietFor(reason) } == true) return null
        lastShown = now
        slowed = false
        swings.clear()
        insist = unheeded >= IGNORED
        // After the lamp, the count starts again, so it never blinks for every warning.
        unheeded = if (insist) 0 else unheeded + 1
        return reason
    }

    /** Staying fast is repeated once a minute, but speeding up again after slowing down is told soon. */
    private fun quietFor(next: Reason) = if (slowed && next != Reason.STOP_START) AGAIN_MS else QUIET_MS

    /** Dipping just under the limit, as GPS speeds do, doesn't start the count again. */
    private fun since(was: Long?, now: Long, kmh: Double, limit: Double?): Long? = when {
        limit == null || kmh < limit - 2 -> null
        kmh > limit -> was ?: now
        else -> was
    }

    /** Average speed while moving, if that has been slow for long enough to be traffic. Waiting at a signal doesn't count. */
    private fun crawlSpeed(): Double? {
        val moving = speeds.filter { it.second > 4 }
        if (moving.size < 25) return null
        return (moving.sumOf { it.second } / moving.size).takeIf { it < 20 }
    }

    private fun slowSince(t: Long): Boolean {
        val moving = speeds.filter { it.first >= t && it.second > 4 }
        return moving.size >= 25 && moving.sumOf { it.second } / moving.size < 50
    }

    private fun trackSwings(now: Long, kmh: Double) {
        if (kmh < low) low = kmh
        if (kmh > high) high = kmh
        if (kmh - low >= 25) { swings.addLast(now); high = kmh; low = kmh }
        else if (high - kmh >= 25) { swings.addLast(now); low = kmh; high = kmh }
    }

    companion object {
        /** Two GPS readings in a row over the limit. */
        const val HOLD_MS = 1_000L
        const val BUSY_EXPRESS_KMH = 80
        const val QUIET_MS = 60_000L
        const val AGAIN_MS = 15_000L
        /** A shorter dip than this is the same bout of speeding, so the warning counts as ignored. */
        const val HEEDED_MS = 5_000L
        const val IGNORED = 2
        /** This bike's speedometer over GPS speed, the same on seven rides. Limits mean what the rider reads on the dash. */
        const val DASH_OVER_GPS = 1.1
        private const val WINDOW_MS = 90_000L
    }
}
