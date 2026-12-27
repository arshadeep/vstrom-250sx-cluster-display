package app.copilot.android

import app.copilot.core.Extras
import app.copilot.core.LatLng
import app.copilot.core.Osrm
import app.copilot.core.Pump
import app.copilot.core.Route
import app.copilot.core.RouteExtras
import app.copilot.core.StreetMap
import app.copilot.core.objects
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Place(val name: String, val detail: String, val pos: LatLng)

/** Public OpenStreetMap services. They receive the places being routed between, and nothing about the rider. */
object MapServices {
    private const val AGENT = "VStromClusterCopilot/0.1"
    private const val ROUTER = "https://router.project-osrm.org/route/v1/driving/"
    private const val PLACES = "https://photon.komoot.io/api/?limit=8&lang=en&q="
    private val OVERPASS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )
    private const val MAX_BYTES = 24 * 1024 * 1024

    private suspend fun http(url: String, form: String? = null, timeoutMs: Int = 12_000): String = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", AGENT)
            if (form != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(("data=" + URLEncoder.encode(form, "UTF-8")).toByteArray()) }
            }
            val code = c.responseCode
            // The route server explains "no route" in the body of a 400.
            val stream = if (code in 200..299) c.inputStream else if (code == 400) c.errorStream else null
            stream?.use { input ->
                val bytes = input.readNBytes(MAX_BYTES + 1)
                if (bytes.size > MAX_BYTES) throw IOException("Answer too large")
                String(bytes, Charsets.UTF_8)
            } ?: throw IOException("Server answered $code")
        } finally {
            c.disconnect()
        }
    }

    private fun at(p: LatLng) = "%.6f,%.6f".format(Locale.ROOT, p.lon, p.lat)

    /** [heading] stops a new route from starting with a U-turn the rider has already ridden past. */
    suspend fun route(from: LatLng, stops: List<Pair<String, LatLng>>, heading: Double? = null): Route {
        require(stops.isNotEmpty())
        val url = ROUTER + (listOf(from) + stops.map { it.second }).joinToString(";", transform = ::at) +
            "?steps=true&geometries=polyline6&overview=false"
        val answer = if (heading == null) http(url) else {
            val withHeading = http("$url&bearings=${heading.toInt().mod(360)},60" + ";".repeat(stops.size))
            if (JSONObject(withHeading).optString("code") == "Ok") withHeading else http(url)
        }
        return withContext(Dispatchers.Default) { Osrm.parse(answer, UUID.randomUUID().toString(), stops.last().first, stops) }
    }

    suspend fun search(text: String, near: LatLng?): List<Place> {
        // Only a rough position is sent, enough to rank nearby places first.
        val bias = near?.let { "&lat=%.1f&lon=%.1f".format(Locale.ROOT, it.lat, it.lon) }.orEmpty()
        return JSONObject(http(PLACES + URLEncoder.encode(text, "UTF-8") + bias)).getJSONArray("features").objects().mapNotNull { f ->
            val p = f.getJSONObject("properties")
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val name = p.optString("name").ifEmpty { p.optString("street") }.ifEmpty { return@mapNotNull null }
            val detail = listOf("street", "district", "city", "state").map { p.optString(it) }.filter { it.isNotEmpty() && it != name }.distinct().joinToString(", ")
            Place(name, detail, LatLng(c.getDouble(1), c.getDouble(0)))
        }
    }

    /** Street types and pumps along the route. Parts that can't be fetched are left out, and marked incomplete. */
    suspend fun extras(route: Route, onProgress: (Float) -> Unit = {}): RouteExtras {
        val streetChunks = Extras.chunks(route.line, 5.0)
        val pumpChunks = Extras.chunks(route.line, 60.0)
        val total = streetChunks.size + pumpChunks.size
        val ways = ArrayList<JSONObject>()
        val places = ArrayList<JSONObject>()
        var complete = true
        var done = 0
        for ((queries, into) in listOf(pumpChunks.map(Extras::pumpQuery) to places, streetChunks.map(Extras::streetQuery) to ways)) {
            for (q in queries) {
                val got = overpass(q)
                if (got == null) complete = false else into += got.objects()
                onProgress(++done / total.toFloat())
                delay(700) // These are free shared servers.
            }
        }
        return withContext(Dispatchers.Default) {
            val (streets, of) = Extras.matchStreets(route.line, ways)
            RouteExtras(streets, of, Extras.matchPumps(route.line, places), complete, Extras.sideRoads(ways))
        }
    }

    const val PATCH_M = 1_200
    /** The answer as it came, so it can be kept for the next ride. Short waits: the rider is already on the street. */
    suspend fun streetsNear(p: LatLng): JSONArray? = overpass(StreetMap.query(p, PATCH_M), 10_000)

    /** Pumps around a point, nearest first, for when no planned route is running. */
    suspend fun fuelNear(p: LatLng, km: Double): List<Pump>? {
        val r = (km * 1000).coerceIn(1_000.0, 15_000.0).toInt()
        val q = "[out:json][timeout:25];nwr[amenity=fuel](around:$r,${"%.4f,%.4f".format(Locale.ROOT, p.lat, p.lon)})->.f;" +
            "nwr[amenity~\"^(restaurant|cafe|fast_food|food_court)$\"](around.f:200)->.e;(.f;.e;);out center tags;"
        val found = overpass(q) ?: return null
        return Extras.pumpsNear(p, found.objects())
    }

    private var preferred = 0

    private suspend fun overpass(query: String, timeoutMs: Int = 30_000): JSONArray? {
        repeat(OVERPASS.size * 2) { attempt ->
            val i = (preferred + attempt) % OVERPASS.size
            try {
                val o = JSONObject(http(OVERPASS[i], query, timeoutMs))
                // A query that ran out of time still answers 200, with a remark and partial data.
                if (!o.has("remark")) { preferred = i; return o.getJSONArray("elements") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Busy or unreachable: try the next server.
            }
            delay(1_000L * (attempt + 1))
        }
        return null
    }
}
