package app.copilot.core

import java.time.LocalTime

/** Where text goes on the cluster. Which of these works on this bike is found out while parked. */
enum class TextSlot(val label: String) {
    NONE("Off (arrows and voice only)"),
    /**
     * The default. A message sent while navigating takes the bottom row for about 10 seconds: 12 letters, no CALLER
     * and no clock colon. The distance to the turn stays above it. The cluster adds the word SMS and blinks its lamp
     * for every message, so slow-down warnings use it only after two were ignored. Until then they are "!" with short
     * words in the arrival-time field. Bumps always use it: the rider is fine with the lamp for those.
     */
    POPUP("Pop-up under the arrow"),
    BOTH("Message row and arrival-time field"),
    MESSAGE("Message row"),
    MISSED_CALL("Missed-call row"),
    ETA_FIELD("Arrival-time field, 5 letters"),
    /** Chill reminders and arrival use the call display, which writes CALLER above them. Lesser notes never look like a call. */
    CALL_SCREEN("Incoming-call screen"),
}

data class EngineConfig(
    val textSlot: TextSlot = TextSlot.POPUP,
    val textChars: Int = 12,
    /** Hold back arrows briefly so text can be read, for clusters that overwrite it at once. */
    val pauseArrowForText: Boolean = false,
    /** Give chill reminders and arrival the whole screen for a moment, when no turn is near. */
    val takeover: Boolean = true,
    val badIcons: Set<Int> = emptySet(),
    /** The word above a reminder on the call display. Real callers always get CALLER. */
    val callLabel: Frames.CallLabel = Frames.CallLabel.CALLER,
    val countdownStepM: Int = 10,
    val chill: Boolean = true,
    /** Off at first: each name is a message to the cluster, which writes SMS and blinks the lamp. Songs too. */
    val roadNames: Boolean = false,
    val bumps: Boolean = true,
    val fuel: Boolean = true,
    /** Show the name of each new song. */
    val songs: Boolean = false,
    /** Show callers' names and light the call lamp. Off until a parked test proves it. */
    val calls: Boolean = false,
    val mutedStreets: Set<String> = emptySet(),
)

/** Most urgent first. */
enum class NoteKind { BUMP, ARRIVED, CHILL, ROAD_NAME, FUEL, CALL, MESSAGE, APP, SONG }

/** Something short to show. [lines] take turns in the text row, [words] (6 letters at most) in the arrival-time field. */
data class Note(val kind: NoteKind, val lines: List<String>, val words: List<String>, val expiresAt: Long, /** Earlier warnings were ignored. */ val insist: Boolean = false)

class Output(
    /** Navigation frame to send now, or null to leave the cluster as it is. */
    val nav: ByteArray?,
    val text: ByteArray?,
    val speech: List<String>,
    /** Set when the rider has left the route and a new one is needed. */
    val offRoute: Boolean,
    val view: NavView?,
    val noteLine: String?,
    /** The note on screen is a message to the cluster, which blinks the lamp. */
    val lamp: Boolean = false,
)

/**
 * Decides what the rider sees and hears. It has no Android code and no clock of its own, so whole
 * rides can be replayed in tests. Call [tick] a few times a second from one thread.
 */
class Engine(
    var config: EngineConfig,
    val fuel: Fuel = Fuel(),
    val memory: RoadMemory = RoadMemory(),
    private var rideId: String = "ride",
) {
    private var tracker: Tracker? = null
    private val maps = MapsGuide()
    private var bikeSpeed = 0.0
    val followingMaps get() = tracker == null && maps.active
    val route: Route? get() = tracker?.route
    val stopsLeft: List<Waypoint> get() = tracker?.stopsLeft.orEmpty()

    private var fix: Fix? = null
    private val chill = Chill()
    private val queue = ArrayList<Note>()
    private val speech = ArrayList<String>()

    private var showing: Note? = null
    private var showingLine = 0
    private var lineSince = 0L
    private var noteSince = 0L
    private var lastTextAt = 0L
    private var noteEndedAt = -10_000L
    /** The note on screen has the cluster to itself, in place of the distances. */
    private var fullScreen = false
    private var callUp = false
    /** Without directions, a warning keeps a navigation screen up until then, because the words were only seen to show on one. */
    private var alertUntil: Long? = null
    /** The arrow is taken off the screen while the call display is up. */
    private var arrowOff = false

    private var farSaid: Maneuver? = null
    private var nearSaid: Maneuver? = null
    private var nameShown: Maneuver? = null
    private var wasOff = false
    private var wasLost = false
    private var arrivedAt: Long? = null
    private var endFrames = 0
    private var saidPump: LatLng? = null
    private var lowFuelSaidAt: Long? = null

    /** The same route with street types and pumps, once they have been fetched. */
    private var extrasRoute: Route? = null
    private val detailed: Route? get() = extrasRoute ?: tracker?.route

    fun details(): Route? = detailed
    /** Streets around the rider, used when Google Maps is leading. */
    var streets: StreetMap? = null
    private fun streetNear(f: Fix) = f.bearing?.let { streets?.takeIf { m -> m.covers(f.pos) }?.streetAt(f.pos, it) }
    /** A planned route knows its streets; the side roads come from the map around the rider. */
    private fun plannedStreet(f: Fix, along: Double) = detailed?.streetAt(along)?.let { s -> s.copy(openings = streetNear(f)?.openings ?: 0) }
    fun currentStreet(): Street? = fix?.let { f -> if (tracker != null) tracker?.view(f.timeMs)?.let { plannedStreet(f, it.along) } else streetNear(f) }

    /** Bumps are trusted after two rides, and warned of once a ride, so each ride needs its own [id]. The app itself can keep running for days. */
    fun newRide(id: String) {
        rideId = id
        memory.startRide()
    }

    fun recordBump(pos: LatLng, bearing: Double, manual: Boolean) = memory.record(pos, bearing, rideId, manual)

    fun start(route: Route) {
        setRoute(route)
        memory.startRide()
        saidPump = null
        lowFuelSaidAt = null
        speech += "Route ready. ${spokenDistance(route.length)} to go."
    }

    /** Replaces the route after leaving it, or after adding a stop. */
    fun reroute(route: Route) {
        setRoute(route)
        speech += "New route."
    }

    fun addExtras(extras: RouteExtras, routeId: String) {
        val t = tracker ?: return
        if (t.route.id == routeId) extrasRoute = t.route.with(extras)
    }

    private fun setRoute(route: Route) {
        tracker = Tracker(route)
        extrasRoute = null
        farSaid = null
        nearSaid = null
        nameShown = null
        wasOff = false
        arrivedAt = null
        endFrames = 0
        queue.removeAll { it.kind == NoteKind.ROAD_NAME || it.kind == NoteKind.ARRIVED }
        fix?.let { tracker?.onFix(it) }
    }

    fun stop() {
        tracker = null
        extrasRoute = null
        queue.clear()
        showing = null
        endFrames = END_FRAMES
    }

    fun onFix(f: Fix) {
        fix = f
        tracker?.onFix(f)
        if (memory.check(f, rideId) && config.bumps) {
            post(Note(NoteKind.BUMP, listOf("BUMP AHEAD"), listOf("BUMP"), f.timeMs + 4_000))
            speech += "Bump ahead."
        }
    }

    fun onTelemetry(t: Telemetry) {
        bikeSpeed = t.speedKmh / 3.6
        fuel.onTelemetry(t)
    }

    /** Guidance read from Google Maps. The app's own route wins if both are running. */
    fun onMapsStep(s: MapsStep, now: Long) {
        val was = maps.active
        maps.onStep(s, now)
        if (!was && maps.active) { arrivedAt = null; nameShown = null }
        if (!s.arrived && s.turn != Turn.ARRIVE) arrivedAt = null
    }

    fun onMapsEnded(now: Long) {
        val was = maps.active
        maps.onEnded(now)
        if (was && !maps.active && tracker == null) endFrames = END_FRAMES
    }

    fun post(n: Note) {
        // One waiting note of each kind is enough; the newest replaces the older.
        queue.removeAll { it.kind == n.kind }
        queue += n
    }

    fun say(text: String) { speech += text }

    fun tick(now: Long, wallClock: LocalTime): Output {
        val f = fix?.takeIf { now - it.timeMs <= Tracker.LOST_AFTER_MS }
        val speed = f?.speed ?: bikeSpeed
        val own = tracker != null
        val v = tracker?.view(now) ?: maps.view(now, wallClock, speed)
        val toTurn = v?.takeIf { it.status == NavStatus.ON_ROUTE && it.next != null }?.toNext?.takeIf { it.isFinite() }
        val secondsToTurn = toTurn?.let { it / maxOf(speed, 3.0) }

        if (v != null) {
            // Google Maps does its own talking.
            if (own) speakTurns(v, speed, secondsToTurn)
            roadName(v, now, secondsToTurn)
            statusChanges(v, now, own)
        }
        if (f != null) {
            checkFuel(v, now)
        }

        // Nothing but the arrow close to a turn, or while the route itself is in doubt.
        val navSettled = v == null || v.status == NavStatus.ON_ROUTE || v.status == NavStatus.JOINING || v.status == NavStatus.ARRIVED
        val textAllowed = navSettled && (toTurn == null || toTurn > 100 && secondsToTurn!! > 6)
        // City turns come every 200 m, so a chill reminder may appear closer to one than other notes.
        val chillSettled = v?.status != NavStatus.OFF_ROUTE
        if (f != null) checkChill(f, v, chillSettled && (toTurn == null || toTurn >= 60), now)
        val onCall = config.textSlot == TextSlot.CALL_SCREEN
        val roomy = toTurn == null || toTurn >= if (onCall || popup) ARROW_OFF_M else ROOMY_M
        var text = runNotes(now, textAllowed, chillSettled && (toTurn == null || toTurn >= 25), roomy)
        if (fullScreen && (showing == null || toTurn != null && (if (onCall) arrowOff && toTurn < ARROW_BACK_M else toTurn < ROOMY_M / 2))) fullScreen = false
        var callEnded = false
        if (callUp && text == null && (showing == null || !fullScreen)) {
            text = Frames.call("", false, config.callLabel)
            callUp = false
            // The call must be gone before the arrow is drawn again.
            callEnded = true
        }
        val inEta = when (config.textSlot) {
            TextSlot.ETA_FIELD, TextSlot.BOTH -> true
            // Hidden under the pop-up. Seen only if this cluster doesn't show it, so a reminder is never lost.
            TextSlot.POPUP -> showing?.let(::quiet) == true || now - noteSince >= POPUP_LEAD_MS
            TextSlot.CALL_SCREEN -> showing?.kind != NoteKind.CHILL && showing?.kind != NoteKind.ARRIVED
            else -> false
        }
        val eta = if (!inEta) null
            else showing?.words?.takeIf { it.isNotEmpty() }?.let { it[((now - noteSince) / WORD_MS % it.size).toInt()] }
        val nav = if (callEnded && v != null) null else navFrame(v, now, wallClock, eta)
        val said = speech.toList()
        speech.clear()
        return Output(nav, text, said, own && v?.status == NavStatus.OFF_ROUTE, v, showing?.lines?.getOrNull(showingLine), popup && showing?.let { !quiet(it) } == true)
    }

    private fun navFrame(v: NavView?, now: Long, clock: LocalTime, etaText: String?): ByteArray? {
        if (v == null) {
            alertUntil?.let {
                // "!" is Suzuki's own warning picture. There is no turn to show, so no arrow.
                if (now < it) return Frames.nav(Frames.NO_ICON, 0.0, etaText?.let { t -> Frames.ascii(t).padEnd(6) } ?: Frames.eta(clock), 0.0)
                alertUntil = null
                endFrames = END_FRAMES
            }
            if (endFrames <= 0) return null
            endFrames--
            return Frames.navEnd()
        }
        val eta = etaText?.let { Frames.ascii(it).padEnd(6) } ?: Frames.eta(clock.plusSeconds(v.secondsLeft.toLong()))
        if (fullScreen) {
            val t = now - noteSince
            val arrived = showing?.kind == NoteKind.ARRIVED
            // The longer arrival message takes turns with the arrival-time field, in case only that is readable.
            val on = !arrived || t < ARRIVED_MS && t % (2 * TAKEOVER_MS) < TAKEOVER_MS
            // Navigation is closed first, which takes the arrow away, then nothing is sent that could draw over the words.
            if (config.textSlot == TextSlot.CALL_SCREEN) return if (arrowOff && t < CLEAR_MS) Frames.navEnd() else null
            // Never the blank icon here: this cluster seems to draw it as an exclamation mark.
            else if (on) return if (arrived) Frames.words(Turn.ARRIVE.iconAvoiding(config.badIcons), "ITS", "DONE", "BRO")
                else Frames.words((v.next?.turn ?: Turn.STRAIGHT).iconAvoiding(config.badIcons), showing!!.words[0], showing!!.words[1], showing!!.words[2])
        }
        return when (v.status) {
            NavStatus.OFF_ROUTE -> Frames.nav(Frames.NO_ICON, null, eta, v.remaining, Frames.Status.REROUTING)
            NavStatus.GPS_LOST -> Frames.nav(Frames.NO_ICON, null, eta, null, Frames.Status.GPS_LOST)
            NavStatus.ARRIVED -> {
                val shownFor = now - (arrivedAt ?: now)
                if (shownFor > ARRIVED_MS) {
                    if (endFrames <= 0) null else { endFrames--; Frames.navEnd() }
                } else {
                    // The cluster's own DESTINATION REACHED status is never sent: the rider wants ITS DONE BRO.
                    Frames.nav(Turn.ARRIVE.iconAvoiding(config.badIcons), 0.0, eta, 0.0)
                }
            }
            else -> {
                if (config.pauseArrowForText && showing != null && config.textSlot != TextSlot.ETA_FIELD && config.textSlot != TextSlot.BOTH && now - lineSince < 1_800) return null
                // As in Suzuki's own speed warning, "!" takes the arrow's place for a moment when the turn is far enough.
                val warn = popup && showing?.kind == NoteKind.CHILL && now - noteSince < TAKEOVER_MS && arrowOff && !(v.toNext < ARROW_BACK_M)
                val icon = if (warn) Frames.NO_ICON else (v.next?.turn ?: Turn.STRAIGHT).iconAvoiding(config.badIcons)
                Frames.nav(icon, v.toNext, eta, v.remaining, stepM = config.countdownStepM)
            }
        }
    }

    private val popup get() = config.textSlot == TextSlot.POPUP

    /** In pop-up mode, notes of the app's own with short words do without the message, and so without SMS and the lamp. */
    private fun quiet(n: Note) = popup && !n.insist && n.kind != NoteKind.BUMP && n.words.isNotEmpty()

    private fun statusChanges(v: NavView, now: Long, own: Boolean) {
        val off = v.status == NavStatus.OFF_ROUTE
        if (off && !wasOff && own) speech += "Rerouting."
        wasOff = off
        val lost = v.status == NavStatus.GPS_LOST && fix != null
        if (lost && !wasLost && own) speech += "GPS signal lost."
        wasLost = lost
        if (v.status == NavStatus.ARRIVED && arrivedAt == null) {
            arrivedAt = now
            endFrames = END_FRAMES
            queue.clear()
            showing = null
            noteEndedAt = -10_000L
            post(Note(NoteKind.ARRIVED, listOf(ARRIVED_TEXT), listOf("ITS", "DONE", "BRO"), now + ARRIVED_MS))
            speech += "It's done, bro!"
        }
    }

    /** Spoken by time, not distance: about 30 s out, then about 8 s out. */
    private fun speakTurns(v: NavView, speed: Double, seconds: Double?) {
        val m = v.next ?: return
        if (seconds == null || m.turn == Turn.ARRIVE && v.toNext < 60) return
        val near = (speed * 8).coerceIn(45.0, 220.0)
        val far = (speed * 30).coerceIn(150.0, 900.0)
        val then = v.afterNext?.takeIf { it.at - m.end < 90 && it.turn != Turn.ARRIVE && m.turn != Turn.STOP }?.let { ", then ${it.turn.spoken}" }.orEmpty()
        if (v.toNext <= near) {
            if (nearSaid !== m && v.along < m.at) {
                nearSaid = m
                farSaid = m
                speech += when (m.turn) {
                    Turn.ARRIVE -> "Your destination is just ahead."
                    Turn.STOP -> "${m.road} is just ahead."
                    else -> m.turn.spoken.replaceFirstChar { it.uppercase() } + then + "."
                }
            }
        } else if (v.toNext <= far && farSaid !== m && v.toNext > near + speed * 6) {
            farSaid = m
            val onto = if (m.road.isNotEmpty() && m.turn != Turn.ARRIVE && m.turn != Turn.STOP) " onto ${m.road}" else ""
            val lanes = m.lanes?.let { ". ${it.replaceFirstChar { c -> c.uppercase() }}" }.orEmpty()
            speech += "In ${spokenDistance(v.toNext)}, " + when (m.turn) {
                Turn.ARRIVE -> "you will arrive."
                Turn.STOP -> "stop at ${m.road}."
                else -> "${m.turn.spoken}$onto$then$lanes."
            }
        }
    }

    private fun roadName(v: NavView, now: Long, seconds: Double?) {
        val m = v.next ?: return
        if (!config.roadNames || seconds == null || nameShown === m || m.road.isEmpty()) return
        if (m.turn == Turn.ARRIVE || m.turn == Turn.STOP) return
        if (seconds in 12.0..45.0 && v.toNext > 180) {
            nameShown = m
            val pages = if (popup) roadPages(m.road, config.textChars) else listOf(shortRoad(m.road, config.textChars))
            if (pages.isNotEmpty()) post(Note(NoteKind.ROAD_NAME, pages, emptyList(), now + 6_000))
        }
    }

    private fun checkChill(f: Fix, v: NavView?, canShow: Boolean, now: Long) {
        if (!config.chill) return
        val street = if (tracker == null) streetNear(f) else if (v?.status == NavStatus.ON_ROUTE) plannedStreet(f, v.along) else null
        val why = chill.update(now, f.speed * 3.6 * Chill.DASH_OVER_GPS, street, canShow, config.mutedStreets) ?: return
        val sides = why == Chill.Reason.SIDE_ROADS
        val insist = chill.insist
        // One message only: a second would start the lamp again.
        val lines = if (insist && popup) listOf(if (sides) SIDE_LANES[1] else INSIST) else if (sides) SIDE_LANES else SLOW_DOWN
        post(Note(NoteKind.CHILL, lines, if (sides) listOf("SIDE", "LANES", "SLOW") else listOf("JUST", "SLOW", "DOWN"), now + 3_000, insist))
        speech += if (sides) SAY_SIDE_LANES else SAY_SLOW_DOWN
    }

    private fun checkFuel(v: NavView?, now: Long) {
        if (!config.fuel) return
        val range = fuel.rangeKm() ?: return
        val r = detailed
        if (v?.status == NavStatus.ON_ROUTE && r != null) {
            val pump = Fuel.suggest(range, v.along, r.length, r.extras?.pumps.orEmpty())
            if (pump != null && pump.pos != saidPump) {
                saidPump = pump.pos
                lowFuelSaidAt = now
                val away = pump.at - v.along
                post(Note(NoteKind.FUEL, listOf("FUEL IN " + compact(away)), listOf("FUEL"), now + 60_000))
                speech += "About ${range.toInt()} kilometres of fuel left. ${pump.name} is ${spokenDistance(away)} ahead."
                return
            }
        }
        if (range < 45 && lowFuelSaidAt?.let { now - it > 20 * 60_000 } != false) {
            lowFuelSaidAt = now
            post(Note(NoteKind.FUEL, listOf("LOW FUEL"), listOf("FUEL"), now + 60_000))
            speech += "Low fuel. About ${range.toInt()} kilometres left."
        }
    }

    /** Advances the text row and returns a frame when something new should appear. */
    private fun runNotes(now: Long, allowed: Boolean, chillAllowed: Boolean, roomy: Boolean): ByteArray? {
        queue.removeAll { it.expiresAt < now }
        // A reminder is only useful at once: it replaces anything less urgent and skips the gap.
        val urgent = queue.firstOrNull { it.kind == NoteKind.CHILL }
        if (urgent != null && chillAllowed && (showing?.kind ?: NoteKind.APP) > NoteKind.CHILL) return show(urgent, now, roomy)
        val current = showing
        if (current != null) {
            val hold = if (popup && current.kind != NoteKind.ARRIVED) (if (current.kind == NoteKind.CHILL) TAKEOVER_MS else PAGE_MS) else if (current.kind == NoteKind.ARRIVED) (if (config.textSlot == TextSlot.CALL_SCREEN) ARRIVED_CALL_MS else ARRIVED_MS) else if (fullScreen) TAKEOVER_MS else LINE_MS
            if (!(if (current.kind == NoteKind.CHILL) chillAllowed else allowed)) { showing = null; noteEndedAt = now; return null }
            if (now - lineSince < hold) {
                // Keep the arrival text up; other notes are sent once.
                val again = if (popup && (current.insist || current.kind == NoteKind.BUMP)) Long.MAX_VALUE // once, to keep the lamp short
                    else if (popup && current.kind != NoteKind.CALL && now - lineSince <= 500) 200 // three times, like Suzuki's app
                    else if (popup && current.kind == NoteKind.ARRIVED) POPUP_MS else if (callUp && fullScreen) 1_000 else if (current.kind == NoteKind.ARRIVED) 2 * TAKEOVER_MS else Long.MAX_VALUE
                return if (now - lastTextAt >= again) send(current, now) else null
            }
            if (showingLine < current.lines.lastIndex && !fullScreen) {
                showingLine++
                lineSince = now
                return send(current, now)
            }
            showing = null
            noteEndedAt = now
            return null
        }
        if (!allowed || now - noteEndedAt < GAP_MS) return null
        val next = queue.minByOrNull { it.kind.ordinal } ?: return null
        return show(next, now, roomy)
    }

    private fun show(next: Note, now: Long, roomy: Boolean): ByteArray? {
        // On the call display a close turn keeps its arrow beside the words.
        val big = next.kind == NoteKind.ARRIVED || next.kind == NoteKind.CHILL && (roomy || config.textSlot == TextSlot.CALL_SCREEN)
        arrowOff = roomy || next.kind == NoteKind.ARRIVED
        fullScreen = big && when (config.textSlot) {
            TextSlot.BOTH, TextSlot.MESSAGE -> config.takeover
            TextSlot.CALL_SCREEN -> true
            else -> false
        }
        queue.remove(next)
        showing = next
        showingLine = 0
        lineSince = now
        noteSince = now
        return send(next, now)
    }

    private fun send(n: Note, now: Long): ByteArray? {
        lastTextAt = now
        if (popup && (n.kind == NoteKind.CHILL || n.kind == NoteKind.BUMP)) alertUntil = now + if (quiet(n)) TAKEOVER_MS else POPUP_MS
        val line = n.lines[showingLine].take(config.textChars)
        if (n.kind == NoteKind.CALL) return if (config.calls) Frames.call(line, true) else null
        if (quiet(n)) return null
        return when (config.textSlot) {
            TextSlot.POPUP, TextSlot.MESSAGE, TextSlot.BOTH -> Frames.message(line)
            TextSlot.MISSED_CALL -> Frames.missedCall(line, 1)
            TextSlot.CALL_SCREEN -> if (fullScreen) { callUp = true; Frames.call(line, true, config.callLabel) } else Frames.message(line)
            else -> null
        }
    }

    companion object {
        const val ARRIVED_TEXT = "ITS DONE BRO"
        /** The rider's own words, split because a row has 12 letters. */
        val SIDE_LANES = listOf("SIDE LANES", "RIDE SLOW")
        val SLOW_DOWN = listOf("JUST SLOW", "DOWN A BIT")
        const val INSIST = "SLOW DOWN"
        const val SAY_SIDE_LANES = "Side lanes. Ride slow."
        const val SAY_SLOW_DOWN = "Just slow down a bit."
        const val ARRIVED_MS = 20_000L
        const val TAKEOVER_MS = 3_000L
        /** A turn this far away leaves time to miss the arrow for a moment. */
        const val ROOMY_M = 300.0
        /** The call display is short, so the arrow may go when the turn is this far, and is back by [ARROW_BACK_M]. */
        const val ARROW_OFF_M = 150.0
        private const val ARROW_BACK_M = 100.0
        /** The call lamp flashes with the words, so arrival doesn't keep it on for long. */
        private const val ARRIVED_CALL_MS = 8_000L
        private const val CLEAR_MS = 500L
        /** How long the cluster keeps a pop-up. Nothing sent closes it sooner. */
        const val POPUP_MS = 10_000L
        private const val POPUP_LEAD_MS = 750L
        /** Each part of a long street or song name. */
        private const val PAGE_MS = 4_000L
        private const val WORD_MS = 1_250L
        private const val LINE_MS = 2_500L
        private const val GAP_MS = 1_500L
        private const val END_FRAMES = 3

        fun spokenDistance(m: Double): String = when {
            m < 1_000 -> "${maxOf(10L, Math.round(m / if (m < 200) 10 else 50) * if (m < 200) 10 else 50)} metres"
            m < 9_950 -> "%.1f kilometres".format(java.util.Locale.ROOT, m / 1000).replace(".0 ", " ").let { if (it == "1 kilometres") "1 kilometre" else it }
            else -> "${Math.round(m / 1000)} kilometres"
        }

        /** Whole numbers only: the text row has no decimal point, so 4.2 would read as 42. */
        fun compact(m: Double) = if (m < 950) "${Math.round(m / 50) * 50}M" else "${Math.round(m / 1000)}KM"

        private val SHORT = listOf(
            "MAHATMA GANDHI" to "MG", "ROAD" to "RD", "STREET" to "ST", "AVENUE" to "AVE", "HIGHWAY" to "HWY", "NATIONAL" to "NTL",
            "CROSS" to "CRS", "MAIN" to "MN", "LAYOUT" to "LYT", "NAGAR" to "NGR", "CIRCLE" to "CIR",
        )

        /** Splits text between words into at most [most] rows. */
        fun pages(text: String, max: Int, most: Int = 2): List<String> {
            val rows = ArrayList<String>()
            for (w in Frames.ascii(text).replace(Regex("[^A-Z0-9 /&'-]"), " ").split(' ').filter { it.isNotEmpty() }) {
                val joined = rows.lastOrNull()?.let { "$it $w" }
                if (joined != null && joined.length <= max) rows[rows.lastIndex] = joined else rows += w.take(max)
            }
            return rows.take(most)
        }

        /** The whole street name: shortened to one row if that keeps every word, otherwise on two. */
        fun roadPages(name: String, max: Int): List<String> {
            var s = Frames.ascii(name).replace(Regex("[^A-Z0-9 /-]"), "").replace(Regex("\\s+"), " ").trim()
            for ((long, short) in SHORT) if (s.length > max) s = s.replace(Regex("\\b$long\\b"), short)
            return pages(s, max)
        }

        /** Null when nothing in it can be drawn, such as a title written only in Hindi or Kannada. */
        fun songNote(title: String, artist: String, max: Int, expiresAt: Long): Note? {
            fun clean(s: String) = s.replace(Regex("[(\\[].*?[)\\]]"), " ").substringBefore('|').replace(Regex("\\s+-\\s+.*(remaster|version|from|official|lyric|video|audio).*", RegexOption.IGNORE_CASE), "")
            if (title.trim().equals("advertisement", true)) return null
            val rows = pages(clean(title), max).ifEmpty { pages(clean(artist), max) }.takeIf { r -> r.any { it.any(Char::isLetterOrDigit) } } ?: return null
            return Note(NoteKind.SONG, rows, emptyList(), expiresAt)
        }

        /** Fits a road name into the row: abbreviate, then keep whole words, then cut. */
        fun shortRoad(name: String, max: Int): String {
            var s = Frames.ascii(name).replace(Regex("[^A-Z0-9 /-]"), "").replace(Regex("\\s+"), " ").trim()
            for ((long, short) in SHORT) {
                if (s.length <= max) return s
                s = s.replace(Regex("\\b$long\\b"), short)
            }
            if (s.length <= max) return s
            // Honorifics and initials come first in Indian road names; the distinctive part is later.
            val words = s.split(' ').filter { it.length > 1 && it != "DR" && it != "DOCTOR" && it != "SRI" }
            val kept = words.joinToString(" ")
            if (kept.length <= max) return kept
            var out = ""
            for (w in words) if ((out + " " + w).trim().length <= max) out = (out + " " + w).trim() else break
            return out.ifEmpty { kept.take(max) }
        }
    }
}
