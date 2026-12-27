package app.copilot

import app.copilot.core.*
import java.time.LocalTime
import java.util.Random
import kotlin.math.max
import kotlin.math.min

object Sim {
    const val TICK = 250L

    fun route(): Route {
        val json = Sim::class.java.getResource("/blr.json")!!.readText()
        return Osrm.parse(json, "r1", "Loop", listOf("Lalbagh" to LatLng(12.9507, 77.5848), "Cubbon Park" to LatLng(12.9763, 77.5929)))
    }

    class Sample(val now: Long, val trueS: Double, val speed: Double, val out: Output)

    /** Rides [line] with braking for corners, noisy delayed 1 Hz GPS, and a 4 Hz engine tick. */
    fun ride(
        engine: Engine, line: Line, seed: Long = 1, noise: Double = 4.0, topKmh: Double = 50.0, lagMs: Long = 300,
        startMs: Long = 0, gpsOk: (s: Double) -> Boolean = { true }, untilS: Double = line.length, onTick: (Sample) -> Unit,
    ): Long {
        val rnd = Random(seed)
        var s = 0.0
        var v = 0.0
        var now = startMs
        var nx = 0.0
        var ny = 0.0
        var after = 0L
        var pending: Fix? = null
        while (after < 30_000) {
            var target = topKmh / 3.6
            var d = 0.0
            while (d < 60) {
                val bend = angleDiff(line.bearingAt(min(s + d, line.length)), line.bearingAt(min(s + d + 12, line.length)))
                if (bend > 35) target = min(target, 4.5 + d * 0.15)
                d += 6
            }
            v = max(0.0, v + (target - v).coerceIn(-4.0 * TICK / 1000, 2.5 * TICK / 1000))
            if (s >= untilS) { v = 0.0; after += TICK }
            s = min(s + v * TICK / 1000, untilS)
            if (now % 1000 == 0L && gpsOk(s)) {
                // GPS error drifts rather than jumping independently each second.
                nx = nx * 0.85 + rnd.nextGaussian() * noise * 0.5
                ny = ny * 0.85 + rnd.nextGaussian() * noise * 0.5
                val p = offset(offset(line.pointAt(s), 90.0, nx), 0.0, ny)
                val b = if (v > 1) (line.bearingAt(s) + rnd.nextGaussian() * 6 + 360) % 360 else null
                pending = Fix(p, v, b, 5.0 + noise, now)
            }
            pending?.let { if (now >= it.timeMs + lagMs) { engine.onFix(it); pending = null } }
            onTick(Sample(now, s, v, engine.tick(now, LocalTime.NOON)))
            now += TICK
        }
        return now
    }
}
