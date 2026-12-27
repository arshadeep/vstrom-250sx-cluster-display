package app.copilot.core

import java.text.Normalizer
import java.time.LocalTime
import java.util.Locale

/**
 * The 30-byte Suzuki cluster protocol: A5, type, payload, checksum, 7F.
 *
 * Frame layouts come from StromX (MIT, see licenses/) and the byte tables published in REDLINE's
 * NOTES.md. Only documented frame types are built here; there is no way to send arbitrary bytes.
 */
object Frames {
    const val SIZE = 30
    const val NO_ICON = 0x2E
    const val NAME_CHARS = 20

    /** Sum of bytes 1..27. The V-Strom SX uses the plain sum, not the scooters' complement. */
    fun checksum(f: ByteArray): Byte {
        var sum = 0
        for (i in 1..27) sum += f[i].toInt() and 0xFF
        return sum.toByte()
    }

    fun isValid(f: ByteArray) =
        f.size == SIZE && f[0] == 0xA5.toByte() && f[29] == 0x7F.toByte() && f[28] == checksum(f)

    private inline fun frame(type: Char, fill: ByteArray.() -> Unit): ByteArray {
        val f = ByteArray(SIZE)
        f[0] = 0xA5.toByte()
        f[1] = type.code.toByte()
        f.fill()
        f[28] = checksum(f)
        f[29] = 0x7F
        return f
    }

    private fun ByteArray.text(at: Int, width: Int, value: String, pad: Char) {
        val clean = ascii(value).take(width).padEnd(width, pad)
        for (i in 0 until width) this[at + i] = clean[i].code.toByte()
    }

    private fun ByteArray.ff(range: IntRange) { for (i in range) this[i] = 0xFF.toByte() }

    /** Status byte of a navigation frame. The cluster ignores the icon for 0, 2, 4 and 6. */
    enum class Status(val code: Char) { EXIT('0'), NORMAL('1'), REROUTING('2'), GPS_LOST('4') }

    fun nav(
        icon: Int,
        toTurnM: Double?,
        eta: String,
        remainingM: Double?,
        status: Status = Status.NORMAL,
        keepGoing: Boolean = true,
        stepM: Int = 10,
    ): ByteArray = frame('1') {
        val shown = if (status == Status.NORMAL) icon else NO_ICON
        val (d, du) = distance(toTurnM, stepM)
        val (r, ru) = distance(remainingM, 10)
        this[2] = shown.toByte()
        ff(3..3)
        text(4, 4, d, ' ')
        this[8] = du.code.toByte()
        text(9, 6, eta, ' ')
        ff(15..17)
        text(18, 4, r, ' ')
        this[22] = ru.code.toByte()
        this[23] = status.code.code.toByte()
        this[24] = (if (keepGoing) '1' else '0').code.toByte()
        ff(25..27)
    }

    /** Words in place of both distances and the arrival time, so they fill the navigation screen: 4, 6 and 4 letters. */
    fun words(icon: Int, top: String, middle: String, bottom: String): ByteArray = frame('1') {
        this[2] = icon.toByte()
        ff(3..3)
        text(4, 5, top, ' ')
        text(9, 6, middle, ' ')
        ff(15..17)
        text(18, 5, bottom, ' ')
        this[23] = Status.NORMAL.code.code.toByte()
        this[24] = '1'.code.toByte()
        ff(25..27)
    }

    fun navEnd() = nav(NO_ICON, 0.0, "", 0.0, Status.EXIT, keepGoing = false)

    /** Picks the word the cluster writes above the name. Only the first two are documented; the rest are for the parked test. */
    enum class CallLabel(val code: Char, val label: String) {
        CALLER('N', "CALLER"), W_CALL('W', "W-CALL"), OTHER('X', "Option 3"), BLANK(' ', "Option 4"), DASH('-', "Option 5")
    }

    /** Incoming call. Lights the call LED. [active] false ends the call display. */
    fun call(name: String, active: Boolean, label: CallLabel = CallLabel.CALLER): ByteArray = frame('2') {
        text(2, NAME_CHARS, name, '\u0000')
        this[22] = label.code.code.toByte()
        this[23] = (if (active) '1' else '2').code.toByte()
        ff(24..27)
    }

    fun missedCall(name: String, count: Int): ByteArray = frame('4') {
        ff(2..2)
        this[3] = count.coerceIn(0, 99).toByte()
        text(4, NAME_CHARS, name, '\u0000')
        this[24] = 'N'.code.toByte()
        ff(25..27)
    }

    /**
     * Pops [text] up for about 10 seconds. On a sister cluster it takes the bottom row while navigating, with nothing
     * written above it; without navigation it shows an envelope and the word SMS. Byte 3 must be Y: N only
     * updates the unread count, which is why nothing appeared on the first rides.
     */
    fun message(text: String, count: Int = 1): ByteArray = frame('5') {
        ff(2..2)
        this[3] = 'Y'.code.toByte()
        this[4] = count.coerceIn(0, 99).toByte()
        text(5, NAME_CHARS, text, '\u0000')
        this[25] = 'N'.code.toByte()
        ff(26..27)
    }

    /** Sent on connect; the cluster stays silent until it arrives. */
    fun identity(name: String, firstTime: Boolean): ByteArray = frame('6') {
        text(2, NAME_CHARS, name, '\u0000')
        ff(22..26)
        this[27] = (if (firstTime) 'F' else 'R').code.toByte()
    }

    /** Phone status, sent every second by the official app. Weather is left at "unknown". */
    fun heartbeat(batteryPercent: Int, charging: Boolean, signalBars: Int, time: LocalTime, clearMessages: Boolean = false): ByteArray = frame('3') {
        this[2] = ('0' + (batteryPercent.coerceIn(0, 100) / 25).coerceAtMost(3)).code.toByte()
        this[3] = (if (charging) 'Y' else 'N').code.toByte()
        ff(4..6)
        this[7] = if (signalBars <= 0) 0 else ('0' + signalBars.coerceAtMost(3)).code.toByte()
        text(8, 6, "%02d%02d%02d".format(Locale.ROOT, (time.hour + 11) % 12 + 1, time.minute, time.second), '0')
        // Y puts out the unread-message lamp.
        this[14] = (if (clearMessages) 'Y' else 'N').code.toByte()
        this[15] = 'N'.code.toByte()
        ff(16..20)
        this[21] = 0
        this[22] = 0
        this[23] = 1
        ff(24..27)
    }

    /** Unknown is sent as zeros, like the official app does: the cluster draws blanks as "*".
     * Four characters plus unit: whole metres below 1 km, one decimal below 100 km. */
    fun distance(meters: Double?, stepM: Int = 10): Pair<String, Char> {
        if (meters == null || !meters.isFinite() || meters < 0) return "0000" to 'M'
        val m = Math.round(meters / stepM) * stepM
        return when {
            m < 1_000 -> "%04d".format(Locale.ROOT, m) to 'M'
            meters < 99_950 -> "%04.1f".format(Locale.ROOT, maxOf(meters, 1_000.0) / 1000) to 'K'
            else -> "%04d".format(Locale.ROOT, Math.round(meters / 1000).coerceAtMost(9_999)) to 'K'
        }
    }

    /** 12-hour form, the one seen working on a cluster: 0642PM. */
    fun eta(t: LocalTime): String =
        "%02d%02d%s".format(Locale.ROOT, (t.hour + 11) % 12 + 1, t.minute, if (t.hour < 12) "AM" else "PM")

    /** Upper-case ASCII only, since the cluster's text row can't draw anything else. */
    fun ascii(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .uppercase(Locale.ROOT)
        .map { if (it.code in 32..126) it else ' ' }.joinToString("")

    fun hex(f: ByteArray) = f.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}

data class Telemetry(
    val speedKmh: Int,
    val odometerKm: Int,
    val tripA: Double,
    val tripB: Double,
    /** 1..6, or null when the byte isn't a bar count. */
    val fuelBars: Int?,
    val engineTempC: Int?,
) {
    companion object {
        fun parse(f: ByteArray): Telemetry? {
            if (!Frames.isValid(f) || f[1] != '7'.code.toByte()) return null
            fun digits(from: Int, to: Int): Int? {
                var n = 0
                for (i in from..to) {
                    val d = f[i] - '0'.code
                    if (d !in 0..9) return null
                    n = n * 10 + d
                }
                return n
            }
            return Telemetry(
                speedKmh = digits(2, 4) ?: return null,
                odometerKm = digits(5, 10) ?: return null,
                tripA = (digits(11, 16) ?: return null) / 10.0,
                tripB = (digits(17, 22) ?: return null) / 10.0,
                fuelBars = (f[24] - '0'.code).takeIf { it in 1..6 },
                engineTempC = (f[25].toInt() and 0xFF).takeIf { it <= 150 },
            )
        }
    }
}

/** A turn, the icon byte the cluster draws for it, and what to use if that icon proves wrong. */
enum class Turn(val icon: Int, val label: String, val spoken: String, private val fallbackName: String? = null) {
    STRAIGHT(8, "Straight", "continue straight"),
    LEFT(1, "Left", "turn left"),
    RIGHT(4, "Right", "turn right"),
    SHARP_LEFT(2, "Sharp left", "turn sharp left", "LEFT"),
    SLIGHT_LEFT(3, "Slight left", "bear left", "LEFT"),
    SHARP_RIGHT(5, "Sharp right", "turn sharp right", "RIGHT"),
    SLIGHT_RIGHT(6, "Slight right", "bear right", "RIGHT"),
    KEEP_LEFT(27, "Keep left", "keep left", "SLIGHT_LEFT"),
    KEEP_RIGHT(28, "Keep right", "keep right", "SLIGHT_RIGHT"),
    U_TURN(39, "U-turn right", "make a U-turn", "SHARP_RIGHT"),
    MERGE_LEFT(31, "Merge left", "merge left", "SLIGHT_LEFT"),
    MERGE_RIGHT(32, "Merge right", "merge right", "SLIGHT_RIGHT"),
    EXIT_LEFT(44, "Exit left", "take the exit on the left", "SLIGHT_LEFT"),
    EXIT_RIGHT(10, "Exit right", "take the exit on the right", "SLIGHT_RIGHT"),
    ROUNDABOUT(45, "Roundabout", "enter the roundabout", "STRAIGHT"),
    ROUNDABOUT_1(20, "Roundabout, exit 1", "at the roundabout, take the first exit", "ROUNDABOUT"),
    ROUNDABOUT_2(21, "Roundabout, exit 2", "at the roundabout, take the second exit", "ROUNDABOUT"),
    ROUNDABOUT_3(22, "Roundabout, exit 3", "at the roundabout, take the third exit", "ROUNDABOUT"),
    ROUNDABOUT_4(23, "Roundabout, exit 4", "at the roundabout, take the fourth exit", "ROUNDABOUT"),
    ROUNDABOUT_5(24, "Roundabout, exit 5", "at the roundabout, take the fifth exit", "ROUNDABOUT"),
    ROUNDABOUT_6(25, "Roundabout, exit 6", "at the roundabout, take the sixth exit", "ROUNDABOUT"),
    ROUNDABOUT_7(26, "Roundabout, exit 7", "at the roundabout, take the seventh exit", "ROUNDABOUT"),
    // Google Maps draws which way to leave a roundabout but not the exit's number, so these use plain arrows.
    ROUND_LEFT(1, "Roundabout, go left", "at the roundabout, go left"),
    ROUND_RIGHT(4, "Roundabout, go right", "at the roundabout, go right"),
    ROUND_AHEAD(8, "Roundabout, go ahead", "at the roundabout, go straight ahead"),
    ROUND_BACK(39, "Roundabout, go back", "at the roundabout, go all the way round", "SHARP_RIGHT"),
    /** A turn whose direction could not be read: 46 is the cluster's blank icon. */
    UNKNOWN(46, "No arrow", "follow the road"),
    STOP(9, "Stop reached", "you have reached your stop"),
    ARRIVE(9, "Arrive", "you will arrive");

    val fallback: Turn? get() = fallbackName?.let(::valueOf)

    /** The icon to send, skipping any that a parked test showed to be blank or wrong. */
    fun iconAvoiding(bad: Set<Int>): Int {
        var t: Turn? = this
        while (t != null) {
            if (t.icon !in bad) return t.icon
            t = t.fallback
        }
        return Frames.NO_ICON
    }

    companion object {
        fun roundabout(exit: Int?): Turn = if (exit != null && exit in 1..7) valueOf("ROUNDABOUT_$exit") else ROUNDABOUT
    }
}

/** Every documented icon byte, 1..52, with the meaning the official app gives it where known. */
object Icons {
    val meanings: Map<Int, String> = buildMap {
        for (i in 1..52) put(i, "Unlabelled in the notes")
        Turn.entries.reversed().forEach { put(it.icon, it.label) }
        put(7, "U-turn left"); put(9, "Destination")
        put(40, "Head north"); put(41, "Head north-east"); put(42, "Head east"); put(15, "Head south-east")
        put(16, "Head south"); put(17, "Head south-west"); put(18, "Head west"); put(19, "Head north-west")
        put(46, "Blank (no icon)")
    }
}
