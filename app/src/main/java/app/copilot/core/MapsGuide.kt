package app.copilot.core

import java.time.Duration
import java.time.LocalTime
import java.util.Locale

/** Text from one Google Maps navigation notification. [iconKey] identifies its arrow picture. */
data class MapsFields(val title: String?, val text: String?, val subText: String?, val bigText: String? = null, val iconKey: String? = null,
    /** Metres still to ride, from the progress bar newer versions show instead of writing the distance. */
    val progressLeft: Double? = null)

data class MapsStep(
    /** Null when the direction couldn't be read. The cluster then shows no arrow, never a guess. */
    val turn: Turn?,
    val road: String,
    val toTurn: Double?,
    val remaining: Double?,
    val eta: LocalTime?,
    val rerouting: Boolean = false,
    val arrived: Boolean = false,
    val iconKey: String? = null,
)

/** Reads English Google Maps instructions. The field layout and patterns are adapted from StromX (MIT). */
object MapsParser {
    private const val UNIT = "(km|m|mi|ft|yd)"
    private val leading = Regex("^(?:in\\s+)?(\\d+(?:[.,]\\d+)?)\\s*$UNIT\\b", RegexOption.IGNORE_CASE)
    private val any = Regex("(\\d+(?:[.,]\\d+)?)\\s*$UNIT\\b", RegexOption.IGNORE_CASE)
    private val clock = Regex("(?<![\\d.,])(\\d{1,2})[:.](\\d{2})(?!\\d)(?!\\s*(?:km|m|mi|ft|yd)\\b)(?:\\s*([ap])\\.?\\s*m\\b\\.?)?", RegexOption.IGNORE_CASE)
    private val hours = Regex("(\\d+)\\s*(?:h|hr|hrs|hour|hours)\\b", RegexOption.IGNORE_CASE)
    private val minutes = Regex("(\\d+)\\s*(?:min|mins|minute|minutes)\\b", RegexOption.IGNORE_CASE)
    private val ontoPart = Regex("\\b(?:onto|on to)\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val roadPart = Regex("\\b(?:onto|on to|towards?|on)\\s+(.+)$", RegexOption.IGNORE_CASE)

    /** [learned] holds arrow pictures already matched to a turn. */
    fun parse(f: MapsFields, now: LocalTime, learned: Map<String, Turn> = emptyMap()): MapsStep? {
        val lines = listOf(f.title, f.text, f.bigText).mapNotNull { it?.replace('\u00a0', ' ')?.replace('\u202f', ' ')?.trim()?.ifEmpty { null } }
        val trip = listOfNotNull(f.subText).joinToString(" ").replace('\u00a0', ' ').replace('\u202f', ' ')
        if (lines.isEmpty()) return null
        if (lines.any { it.contains("rerouting", true) || it.contains("recalculating", true) })
            return MapsStep(null, "", null, null, null, rerouting = true, iconKey = f.iconKey)

        val distance = lines.firstNotNullOfOrNull { leading.find(it)?.metres() }
        val words = lines.map { it.replaceFirst(leading, "").trimStart(' ', ',', '·', ':', '-', '–', '—').trim() }.filter { it.isNotEmpty() }
        val saysArrived = distance == null && words.any { val s = it.lowercase(Locale.ROOT); s.startsWith("arrived") || "you have arrived" in s || "you've arrived" in s }
        val read = words.firstNotNullOfOrNull { w -> turnOf(w)?.let { w to it } }
        val seen = f.iconKey?.let { Arrows.match(it, learned) }
        // The picture is what Maps means; words can be a road that happens to be called "Left Lane".
        val left = any.find(trip)?.metres() ?: f.progressLeft
        val turn = when {
            saysArrived -> Turn.ARRIVE
            seen?.name?.startsWith("ROUND") == true && read?.second?.name?.startsWith("ROUNDABOUT") == true -> read.second
            // Words and picture pointing opposite ways means something was misread: show nothing.
            opposite(seen, read?.second) -> null
            else -> seen ?: read?.second
                // Maps redraws its pin now and then. If the next thing is as far as the end of the trip, it is the end.
                ?: Turn.ARRIVE.takeIf { distance != null && left != null && Math.abs(distance - left) <= if (distance < 300) 15 else if (distance < 1_000) 50 else 100 }
        }
        // Other ongoing Maps notifications, such as location sharing, have neither a turn nor a distance.
        if (turn == null && distance == null) return null
        // On arrival Maps keeps the pin but drops the distance to it.
        val arrived = saysArrived || seen == Turn.ARRIVE && distance == null && (left == null || left <= 150)
        // "after Some Shop (on the right)" says where the shop is, not which street.
        val sentence = (read?.first ?: words.firstOrNull().orEmpty()).replace(Regex("\\s*\\([^)]*\\)?"), "")
        val road = if (arrived || turn == Turn.ARRIVE) "" else (ontoPart.find(sentence) ?: roadPart.find(sentence))?.groupValues?.get(1)?.substringBefore('/')?.trim()?.takeIf { it.lowercase(Locale.ROOT) !in setOf("the left", "the right") }
            ?: if (read == null) sentence else ""
        return MapsStep(turn, road, distance, left, clockTime(trip, now) ?: duration(trip)?.let { now.plus(it) }, arrived = arrived, iconKey = f.iconKey)
    }

    private fun opposite(a: Turn?, b: Turn?) = a != null && b != null &&
        ("LEFT" in a.name && "RIGHT" in b.name || "RIGHT" in a.name && "LEFT" in b.name)

    fun turnOf(instruction: String): Turn? {
        // Only the part before the road name, so "Continue onto Sharp Left Road" stays straight.
        val s = instruction.lowercase(Locale.ROOT).replace(Regex("[‐-—]"), "-").split(Regex("\\b(?:onto|on to|towards?)\\b"))[0].replace(Regex("\\s+"), " ").trim()
        fun has(vararg w: String) = w.any { Regex("\\b$it\\b").containsMatchIn(s) }
        val left = has("left")
        val right = has("right")
        val exit = Regex("\\b(\\d)(?:st|nd|rd|th) exit").find(s)?.groupValues?.get(1)?.toInt()
            ?: listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh").indexOfFirst { has("$it exit") }.takeIf { it >= 0 }?.plus(1)
        return when {
            has("roundabout", "traffic circle", "rotary") && has("at", "exit", "enter", "take") -> Turn.roundabout(exit)
            has("u-turn", "u turn", "uturn") -> Turn.U_TURN
            has("destination", "arrive") -> Turn.ARRIVE
            has("sharp left") -> Turn.SHARP_LEFT
            has("sharp right") -> Turn.SHARP_RIGHT
            has("slight left", "slightly left", "bear left", "veer left") -> Turn.SLIGHT_LEFT
            has("slight right", "slightly right", "bear right", "veer right") -> Turn.SLIGHT_RIGHT
            has("keep left", "stay left") -> Turn.KEEP_LEFT
            has("keep right", "stay right") -> Turn.KEEP_RIGHT
            has("turn left") -> Turn.LEFT
            has("turn right") -> Turn.RIGHT
            has("merge") -> if (left && !right) Turn.MERGE_LEFT else if (right && !left) Turn.MERGE_RIGHT else null
            has("exit", "ramp") -> if (left && !right) Turn.EXIT_LEFT else if (right && !left) Turn.EXIT_RIGHT else null
            has("left at", "left on") && !right -> Turn.LEFT
            has("right at", "right on") && !left -> Turn.RIGHT
            left || right -> null
            Regex("^(continue( straight)?( on\\b.*| for\\b.*)?|go straight\\b.*|stay on\\b.*|head( (north|south|east|west)\\S*)?( on\\b.*)?)$").matches(s) -> Turn.STRAIGHT
            else -> null
        }
    }

    private fun MatchResult.metres(): Double? {
        val v = groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return v * when (groupValues[2].lowercase(Locale.ROOT)) { "km" -> 1000.0; "mi" -> 1609.344; "ft" -> 0.3048; "yd" -> 0.9144; else -> 1.0 }
    }

    private fun clockTime(t: String, now: LocalTime): LocalTime? = clock.findAll(t).firstNotNullOfOrNull { m ->
        val h = m.groupValues[1].toInt()
        val hour = when (m.groupValues[3].lowercase(Locale.ROOT)) { "a" -> if (h == 12) 0 else h; "p" -> if (h < 12) h + 12 else h; else -> h }
        val minute = m.groupValues[2].toInt()
        if (hour !in 0..23 || minute !in 0..59) return@firstNotNullOfOrNull null
        val time = LocalTime.of(hour, minute)
        // "Arrive 1:05" without am or pm is whichever comes next. A few minutes late still counts as now.
        if (m.groupValues[3].isEmpty() && h in 1..12) listOf(time, time.plusHours(12)).minBy { Math.floorMod(it.toSecondOfDay() - now.toSecondOfDay() + 1_800, 86_400) } else time
    }

    private fun duration(t: String): Duration? {
        val h = hours.find(t)?.groupValues?.get(1)?.toLongOrNull() ?: 0
        val m = minutes.find(t)?.groupValues?.get(1)?.toLongOrNull() ?: 0
        return if (h == 0L && m == 0L) null else Duration.ofHours(h).plusMinutes(m)
    }
}

/** Turns Google Maps' occasional updates into the same view the app's own routes produce. */
class MapsGuide {
    private var step: MapsStep? = null
    private var at = 0L
    private var maneuver: Maneuver? = null
    private var arrivedAt: Long? = null
    private var clock: LocalTime? = null

    /** Best guess of the distance to the turn now. Maps writes rounded distances, and none at all below 50 m. */
    private var toTurn: Double? = null
    /** Never shown below this until Maps says so, or the countdown would run ahead of it. */
    private var floor = 0.0
    /** The last distance worked out from an update, and the trip's length left at that moment. */
    private var base: Double? = null
    private var baseLeft: Double? = null
    private var movedAt = 0L
    /** Maps repeats its arrival notification; once announced, later copies are ignored. */
    private var finished = false

    val active get() = step != null

    fun onStep(update: MapsStep, now: Long) {
        // While rerouting Maps leaves these out for a moment; the last ones are better than none.
        val s = update.copy(eta = update.eta ?: step?.eta, remaining = update.remaining ?: step?.remaining)
        val here = s.arrived || s.turn == Turn.ARRIVE && s.toTurn != null && s.toTurn <= HERE_M
        if (!here) finished = false else if (finished) return
        val old = step
        val shown = old?.toTurn ?: toTurn
        val fresh = old == null || old.turn != s.turn || old.road != s.road || shown != null && s.toTurn != null && s.toTurn > shown + 60
        if (fresh || maneuver == null) maneuver = Maneuver(s.turn ?: Turn.UNKNOWN, AT, AT, s.road)
        measure(s, fresh)
        movedAt = now
        arrivedAt = if (here) arrivedAt ?: now else null
        step = s
        at = now
    }

    /** Works out the distance to the turn from what Maps wrote and how much of the trip is left, which it gives to the metre. */
    private fun measure(s: MapsStep, fresh: Boolean) {
        val was = toTurn
        val ridden = baseLeft?.let { b -> s.remaining?.let { b - it } }
        val exact = if (fresh) null else base?.let { b -> if (ridden != null) b - ridden else toTurn }
        val said = s.toTurn
        if (said != null) {
            val step = if (said < 300) 10.0 else if (said < 1_000) 50.0 else 100.0
            toTurn = exact?.takeIf { it > said - step && it < said + step } ?: said
            floor = (said - step).coerceAtLeast(0.0)
        } else {
            // "Turn right" without a distance is a turn less than 50 m away. "Head towards" says nothing about distance.
            toTurn = if (s.rerouting || s.turn == null || s.turn == Turn.STRAIGHT && exact == null) null else (exact ?: NEAR_M).coerceIn(0.0, NEAR_M)
            floor = 0.0
        }
        if (said != null || fresh || base == null) { base = toTurn; baseLeft = s.remaining }
        // Maps repeats itself with positions a second old. A small step back is that, not a real change.
        toTurn = toTurn?.let { d -> if (!fresh && was != null && d > was && d - was <= maxOf(20.0, (said ?: 0.0) - floor)) was else d }
    }

    /**
     * Maps took its notification away. Newer versions do that at the destination without ever saying so, sometimes with
     * a last turn still written on it, so ending this close to it or at the promised time counts as arriving.
     */
    fun onEnded(now: Long) {
        val s = step
        if (arrivedAt == null && !finished && s != null) {
            val left = s.remaining
            val wait = s.eta?.let { e -> clock?.let { Math.floorMod(e.toSecondOfDay() - it.toSecondOfDay() + 1_800, 86_400) - 1_800 } }
            val there = s.turn == Turn.ARRIVE && (s.toTurn ?: 0.0) <= NEARLY_M || left != null && left <= NEARLY_M ||
                wait != null && wait <= 60 && (left == null || left <= 600)
            if (there) arrivedAt = now
        }
        if (arrivedAt == null) step = null
        finished = false
    }

    fun view(now: Long, clock: LocalTime, speed: Double): NavView? {
        this.clock = clock
        val s = step ?: return null
        // Counted from the distance really ridden, so slowing down never makes it grow again.
        toTurn = toTurn?.let { minOf(it, maxOf(floor, it - speed * (now - movedAt).coerceIn(0, 1_500) / 1_000)) }
        movedAt = now
        arrivedAt?.let { if (now - it > Engine.ARRIVED_MS + 2_000) { step = null; arrivedAt = null; finished = true; return null } }
        val status = when {
            arrivedAt != null -> NavStatus.ARRIVED
            s.rerouting -> NavStatus.OFF_ROUTE
            // Riding for this long without an update means Maps has stalled.
            now - at > STALE_MS && speed > 5 -> NavStatus.GPS_LOST
            else -> NavStatus.ON_ROUTE
        }
        val toNext = toTurn ?: Double.NaN
        val seconds = s.eta?.let { ((it.toSecondOfDay() - clock.toSecondOfDay()) + 86_400) % 86_400 } ?: 0
        return NavView(status, AT - toNext, maneuver, null, toNext, s.remaining ?: Double.NaN, seconds.toDouble())
    }

    private companion object {
        const val AT = 1e6
        const val HERE_M = 50.0
        const val NEAR_M = 45.0
        const val NEARLY_M = 200.0
        const val STALE_MS = 90_000L
    }
}
