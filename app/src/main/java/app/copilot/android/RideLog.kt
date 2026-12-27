package app.copilot.android

import app.copilot.core.Fix
import app.copilot.core.LatLng
import app.copilot.core.Telemetry
import java.io.File
import java.time.Instant
import java.util.Locale

data class RidePoint(val time: Long, val pos: LatLng?, val kmh: Int, val odo: Int, val trip: Double, val bars: Int?, val temp: Int?)

data class Ride(val id: String, val points: List<RidePoint>) {
    val start get() = points.first().time
    val minutes get() = (points.last().time - points.first().time) / 60_000
    /** The trip meter has a decimal; fall back to the odometer if the rider reset it mid-ride. */
    val km: Double get() {
        val trip = points.last().trip - points.first().trip
        val odo = (points.last().odo - points.first().odo).toDouble()
        return if (trip >= 0 && kotlin.math.abs(trip - odo) < 2) trip else odo
    }
    val average get() = if (minutes > 0) km * 60 / minutes else 0.0
    val top get() = points.maxOf { it.kmh }
    val peakTemp get() = points.mapNotNull { it.temp }.maxOrNull()
    val bars get() = points.mapNotNull { it.bars }.let { it.firstOrNull() to it.lastOrNull() }

    fun gpx(): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"V-Strom Co-pilot\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><trkseg>\n")
        for (p in points) p.pos?.let { append("<trkpt lat=\"%.6f\" lon=\"%.6f\"><time>%s</time></trkpt>\n".format(Locale.ROOT, it.lat, it.lon, Instant.ofEpochMilli(p.time))) }
        append("</trkseg></trk></gpx>\n")
    }
}

/** One text line per bike reading, written straight away so a dead battery loses nothing. */
class RideLog(private val dir: File) {
    private var file: File? = null
    private var idle = 0

    fun add(t: Telemetry, f: Fix?) {
        val now = System.currentTimeMillis()
        if (file == null) {
            if (t.speedKmh < 5) return
            file = File(dir, "$now.csv")
            idle = 0
        }
        // Stop writing while parked with the ignition on.
        idle = if (t.speedKmh == 0) idle + 1 else 0
        if (idle > 3) return
        file?.appendText("$now,${f?.pos?.lat ?: ""},${f?.pos?.lon ?: ""},${t.speedKmh},${t.odometerKm},${t.tripA},${t.fuelBars ?: ""},${t.engineTempC ?: ""}\n")
    }

    fun end() { file = null }

    fun all(): List<Ride> = dir.listFiles { f -> f.extension == "csv" }.orEmpty().mapNotNull { f ->
        val points = f.readLines().mapNotNull { line ->
            // The last line may be cut short if the phone died.
            runCatching {
                val c = line.split(',')
                RidePoint(c[0].toLong(), c[1].toDoubleOrNull()?.let { LatLng(it, c[2].toDouble()) }, c[3].toInt(), c[4].toInt(), c[5].toDouble(), c[6].toIntOrNull(), c[7].toIntOrNull())
            }.getOrNull()
        }
        if (points.size < 5) null else Ride(f.nameWithoutExtension, points)
    }.sortedByDescending { it.start }

    fun delete(id: String) { File(dir, "$id.csv").delete() }
}
