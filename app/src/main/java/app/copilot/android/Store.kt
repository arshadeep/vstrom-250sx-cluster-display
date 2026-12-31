package app.copilot.android

import android.content.Context
import android.util.AtomicFile
import app.copilot.core.EngineConfig
import app.copilot.core.Frames
import app.copilot.core.LatLng
import app.copilot.core.Route
import app.copilot.core.TextSlot
import app.copilot.core.Turn
import app.copilot.core.distM
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

enum class VoiceMode(val label: String) { HEADSET("In my headset only"), ALWAYS("Always"), OFF("Off") }

data class Settings(
    val name: String = "",
    val bikeAddress: String? = null,
    val bikeName: String? = null,
    val engine: EngineConfig = EngineConfig(),
    val voice: VoiceMode = VoiceMode.HEADSET,
    /** Icon numbers checked in the parked test: true looked right, false looked wrong. */
    val icons: Map<Int, Boolean> = emptyMap(),
    /** Google Maps arrow pictures matched to a turn. */
    val learned: Map<String, Turn> = emptyMap(),
    /** Apps that asked for a cluster message. Only true ones may show anything. */
    val slotApps: Map<String, Boolean> = emptyMap(),
)

/** Everything the app remembers. It stays in the app's private folder on this phone. */
class Store(context: Context) {
    private val dir = context.filesDir
    private val file = AtomicFile(File(dir, "settings.json"))
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    @Synchronized fun edit(change: (Settings) -> Settings) {
        _settings.update(change)
        write(file, toJson(_settings.value).toString())
    }

    private fun write(f: AtomicFile, text: String) {
        val out = f.startWrite()
        try { out.write(text.toByteArray()); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
    }

    fun read(name: String): String? = runCatching { String(AtomicFile(File(dir, name)).readFully()) }.getOrNull()
    fun write(name: String, text: String) = write(AtomicFile(File(dir, name)), text)

    private val routes = File(dir, "routes").apply { mkdirs() }
    val rides = File(dir, "rides").apply { mkdirs() }
    val icons = File(dir, "icons").apply { mkdirs() }

    private val streets = File(dir, "streets").apply { mkdirs() }

    /** Patches of streets already fetched, named by their centre. */
    fun savedStreets(p: LatLng, withinM: Double): Pair<LatLng, JSONArray>? {
        val (f, c) = streets.listFiles().orEmpty().filter { System.currentTimeMillis() - it.lastModified() < 60L * 86_400_000 }
            .mapNotNull { f -> f.name.removeSuffix(".json").split('_').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 2 }?.let { f to LatLng(it[0], it[1]) } }
            .minByOrNull { distM(it.second, p) } ?: return null
        if (distM(c, p) > withinM) return null
        return runCatching { c to JSONArray(f.readText()) }.getOrElse { f.delete(); null }
    }

    fun saveStreets(centre: LatLng, ways: JSONArray) {
        // A failed write only means fetching again next time.
        runCatching {
            write(AtomicFile(File(streets, "%.5f_%.5f.json".format(java.util.Locale.ROOT, centre.lat, centre.lon))), ways.toString())
            streets.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(40).forEach { it.delete() }
        }
    }

    fun diary(line: String) {
        runCatching {
            val f = File(dir, "diary.txt")
            if (f.length() > 300_000) f.renameTo(File(dir, "diary-old.txt"))
            f.appendText(line + "\n")
        }
    }

    fun saveRoute(r: Route) = write(AtomicFile(File(routes, "${r.id}.json")), r.toJson().toString())
    fun deleteRoute(id: String) { File(routes, "$id.json").delete() }
    fun savedRoutes(): List<Route> = routes.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedByDescending { it.lastModified() }
        .mapNotNull { f -> runCatching { Route.fromJson(JSONObject(f.readText())) }.getOrNull() }

    private fun load(): Settings {
        val o = runCatching { JSONObject(String(file.readFully())) }.getOrNull() ?: return Settings()
        // A damaged file must not stop the app from opening.
        return runCatching {
            val d = EngineConfig()
            fun map(key: String) = o.optJSONObject(key)?.let { m -> m.keys().asSequence().associateWith { m.get(it) } }.orEmpty()
            val icons = map("icons").map { it.key.toInt() to (it.value == true) }.toMap()
            Settings(
                name = o.optString("name"),
                bikeAddress = o.optString("bike").ifEmpty { null },
                bikeName = o.optString("bikeName").ifEmpty { null },
                engine = d.copy(
                    // "text" and "slot" are old keys, where "off" could be set by answering No in the parked test. Only "words" can mean off.
                    textSlot = TextSlot.entries.firstOrNull { it.name == o.optString("words").ifEmpty { listOf("text", "slot").map(o::optString).firstOrNull { v -> v.isNotEmpty() && v != "NONE" } } } ?: d.textSlot,
                    pauseArrowForText = o.optBoolean("pause"), takeover = o.optBoolean("takeover", true),
                    callLabel = Frames.CallLabel.entries.firstOrNull { it.name == o.optString("callLabel") } ?: d.callLabel, badIcons = icons.filterValues { !it }.keys,
                    chill = o.optBoolean("chill", true), roadNames = o.optBoolean("names", true), bumps = o.optBoolean("bumps", true),
                    fuel = o.optBoolean("fuel", true), songs = o.optBoolean("songs", true), calls = o.optBoolean("calls"),
                    mutedStreets = o.optJSONArray("muted")?.let { a -> List(a.length()) { a.getString(it) }.toSet() }.orEmpty(),
                ),
                voice = VoiceMode.entries.firstOrNull { it.name == o.optString("voice") } ?: VoiceMode.HEADSET,
                icons = icons,
                learned = map("learned").mapNotNull { (k, v) -> Turn.entries.firstOrNull { it.name == v }?.let { k to it } }.toMap(),
                slotApps = map("slots").mapValues { it.value == true },
            )
        }.getOrDefault(Settings())
    }

    private fun toJson(s: Settings) = JSONObject()
        .put("name", s.name).put("bike", s.bikeAddress ?: "").put("bikeName", s.bikeName ?: "")
        .put("words", s.engine.textSlot.name).put("pause", s.engine.pauseArrowForText).put("takeover", s.engine.takeover).put("callLabel", s.engine.callLabel.name).put("chill", s.engine.chill).put("names", s.engine.roadNames)
        .put("bumps", s.engine.bumps).put("fuel", s.engine.fuel).put("songs", s.engine.songs).put("calls", s.engine.calls).put("muted", JSONArray(s.engine.mutedStreets.toList()))
        .put("voice", s.voice.name).put("icons", JSONObject(s.icons.mapKeys { it.key.toString() }))
        .put("learned", JSONObject(s.learned.mapValues { it.value.name })).put("slots", JSONObject(s.slotApps))
}
