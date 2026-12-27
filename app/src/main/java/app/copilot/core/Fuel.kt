package app.copilot.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns the cluster's six fuel bars into kilometres. Each bar starts from the owner's manual
 * (12 L tank, last bar about 2.8 L) and is replaced by what this bike actually does.
 */
class Fuel(state: JSONObject? = null) {
    private val learned = arrayOfNulls<Double>(7)
    private var bars: Int? = null
    private var barStartOdo: Int? = null
    /** True when we saw the gauge step into this bar, so its full length can be measured. */
    private var sawStart = false
    private var odo = 0
    private var candidate = 0
    private var candidateFrames = 0

    init {
        state?.let { s ->
            s.optJSONArray("learned")?.let { a -> for (i in 1..6) a.optDouble(i).takeIf { it.isFinite() && it > 0 }?.let { learned[i] = it } }
            bars = s.optInt("bars", 0).takeIf { it in 1..6 }
            barStartOdo = s.optInt("start", -1).takeIf { it >= 0 }
            sawStart = s.optBoolean("saw")
            odo = s.optInt("odo", 0)
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("learned", JSONArray((0..6).map { learned[it] ?: -1.0 }))
        .put("bars", bars ?: 0).put("start", barStartOdo ?: -1).put("saw", sawStart).put("odo", odo)

    fun onTelemetry(t: Telemetry) {
        odo = t.odometerKm
        val now = t.fuelBars ?: return
        val current = bars
        if (current == null) { set(now, sawIt = false); return }
        if (now == current) { candidateFrames = 0; return }
        if (now == candidate) candidateFrames++ else { candidate = now; candidateFrames = 1 }
        // Fuel sloshes on slopes, so a change must hold: 30 s, or 2 min for a rise of a single bar.
        val need = if (now == current + 1) 24 else 6
        if (candidateFrames < need) return
        if (now == current - 1) {
            val km = odo - (barStartOdo ?: odo)
            if (sawStart && km in 10..200) learned[current] = learned[current]?.let { it * 0.6 + km * 0.4 } ?: km.toDouble()
            set(now, sawIt = true)
        } else {
            set(now, sawIt = now == 6)
        }
    }

    private fun set(n: Int, sawIt: Boolean) {
        bars = n
        barStartOdo = odo
        sawStart = sawIt
        candidateFrames = 0
    }

    /** Learned bars correct the ones not measured yet, by the same ratio. */
    private fun kmIn(bar: Int): Double {
        learned[bar]?.let { return it }
        val known = (1..6).filter { learned[it] != null }
        val ratio = if (known.isEmpty()) 1.0 else known.sumOf { learned[it]!! } / known.sumOf { DEFAULT_KM[it] }
        return DEFAULT_KM[bar] * ratio.coerceIn(0.4, 1.8)
    }

    val barsShown get() = bars
    val learnedBars get() = learned.count { it != null }

    /** Kilometres left, or null before the first reading. */
    fun rangeKm(): Double? {
        val n = bars ?: return null
        val used = (odo - (barStartOdo ?: odo)).coerceAtLeast(0).toDouble()
        // Without having seen the bar start, assume it is half gone.
        val full = kmIn(n)
        val left = (if (sawStart) full - used else full / 2 - used).coerceAtLeast(0.0)
        return left + (1 until n).sumOf { kmIn(it) }
    }

    companion object {
        const val RESERVE_KM = 25.0
        private const val KM_PER_L = 35.0
        private val DEFAULT_KM = DoubleArray(7) { if (it == 0) 0.0 else if (it == 1) 2.8 * KM_PER_L else 1.84 * KM_PER_L }

        /** The pump to stop at, or null while there is no need to decide yet. */
        fun suggest(rangeKm: Double, along: Double, routeEnd: Double, pumps: List<Pump>): Pump? {
            val usable = (rangeKm - RESERVE_KM) * 1000
            if (routeEnd - along <= usable) return null
            val ahead = pumps.filter { it.at > along + 300 }
            val next = ahead.firstOrNull() ?: return null
            val toNext = next.at - along
            // Skipping this pump is fine while the one after it is still comfortably in range.
            val canSkip = ahead.any { it.at > next.at + 500 && it.at - along <= usable }
            if (rangeKm >= 60 && canSkip) return null
            // Mention it when it is near, or straight away if it is already a stretch.
            return next.takeIf { toNext < 15_000 || toNext > usable }
        }
    }
}
