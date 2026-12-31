package app.copilot.core

import java.io.File
import java.util.Locale
import org.json.JSONArray

/**
 * Patches of streets already fetched. A file is named by its centre and when it was fetched, and its modified date is when it was last ridden through.
 * Files from older versions have no fetch time in the name. For those the modified date is still the fetch time, until their first use here.
 */
class StreetFiles(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    private class Patch(val file: File, val centre: LatLng, val fetched: Long)

    private fun patches() = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        val n = f.name.removeSuffix(".json").split('_')
        val lat = n[0].toDoubleOrNull() ?: return@mapNotNull null
        val lon = n.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
        Patch(f, LatLng(lat, lon), if (n.size > 2) n[2].toLongOrNull() ?: return@mapNotNull null else f.lastModified())
    }

    private fun name(c: LatLng, fetched: Long) = "%.5f_%.5f_%d.json".format(Locale.ROOT, c.lat, c.lon, fetched)

    fun near(p: LatLng, withinM: Double): Pair<LatLng, JSONArray>? {
        val best = patches().filter { now() - it.fetched < FRESH_MS }.minByOrNull { distM(it.centre, p) } ?: return null
        if (distM(best.centre, p) > withinM) return null
        val ways = runCatching { JSONArray(best.file.readText()) }.getOrElse { best.file.delete(); return null }
        // Keep the fetch time in the name before the modified date starts to mean "last used".
        val named = File(dir, name(best.centre, best.fetched))
        if (best.file == named || best.file.renameTo(named)) named.setLastModified(now())
        return best.centre to ways
    }

    fun save(centre: LatLng, ways: JSONArray) {
        val f = File(dir, name(centre, now()))
        val half = File(dir, f.name + ".tmp")
        // A failed write only means fetching again next time.
        try {
            half.writeText(ways.toString())
            if (half.renameTo(f)) f.setLastModified(now())
        } catch (_: Exception) {
        } finally { half.delete() }
        // The patches not ridden through for longest go first, so the daily roads stay.
        patches().sortedByDescending { it.file.lastModified() }.drop(KEEP).forEach { it.file.delete() }
    }

    companion object {
        const val KEEP = 100
        /** Streets are fetched again after this long, however often they are used, so new lanes show up. */
        const val FRESH_MS = 60L * 86_400_000
    }
}
