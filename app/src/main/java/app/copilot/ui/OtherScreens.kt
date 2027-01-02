package app.copilot.ui

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.copilot.android.*
import app.copilot.core.*
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun TripsTab(c: Copilot) = Page("Trips") {
    val ctx = LocalContext.current
    var rides by remember { mutableStateOf<List<Ride>?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { rides = withContext(Dispatchers.IO) { c.rideLog.all() } }
    val list = rides ?: return@Page
    if (list.isEmpty()) {
        Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No trips yet", style = T.head)
            Text("Trips are recorded when your bike is connected and moving. They stay on this phone.", Modifier.padding(top = 8.dp).widthIn(max = 280.dp), muted, style = T.body, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        return@Page
    }
    Group(footer = "Saved only on this phone.") {
        list.forEachIndexed { i, r ->
            if (i > 0) Line()
            val at = Instant.ofEpochMilli(r.start).atZone(ZoneId.systemDefault())
            Cell(DateTimeFormatter.ofPattern("EEE d MMM").format(at), DateTimeFormatter.ofPattern("h:mm a").format(at) + ", ${r.minutes} min", "%.1f km".format(r.km), onClick = { open = if (open == r.id) null else r.id })
            if (open == r.id) Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp), Arrangement.spacedBy(10.dp)) {
                @Composable fun pair(k: String, v: String) = Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(k, style = T.body, color = muted); Text(v, style = T.strong) }
                pair("Average speed", "%.0f km/h".format(r.average)); pair("Top speed", "${r.top} km/h")
                r.peakTemp?.let { pair("Engine peak", "$it °C") }
                r.bars.let { (x, y) -> if (x != null && y != null) pair("Fuel bars", "$x to $y") }
                Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp)) {
                    Secondary("Export GPX", Modifier.weight(1f), r.points.any { it.pos != null }) {
                        val f = File(ctx.cacheDir, "shared").apply { mkdirs() }.resolve("ride-${r.id}.gpx").apply { writeText(r.gpx()) }
                        val uri = FileProvider.getUriForFile(ctx, "app.copilot.vstrom.files", f)
                        ctx.open(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export trip"))
                    }
                    Secondary("Delete", Modifier.weight(1f)) { c.rideLog.delete(r.id); rides = list - r }
                }
            }
        }
    }
}

@Composable fun SettingsTab(c: Copilot, s: Settings, go: (Sub) -> Unit) = Page("Settings") {
    val live by c.live.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(s.name) }
    fun edit(f: (EngineConfig) -> EngineConfig) = c.store.edit { it.copy(engine = f(it.engine)) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Your name", Modifier.padding(start = 4.dp), muted, style = T.label)
        Field(name, "Your name") { name = it.take(Frames.NAME_CHARS) }
        if (Frames.ascii(name).isNotBlank() && name.trim() != s.name) Primary("Save") { c.store.edit { it.copy(name = name.trim()) } }
    }
    Group("While riding", "To know which street you’re on, slow-down reminders send your rough position to OpenStreetMap servers.") {
        Toggle("Slow-down reminders", s.engine.chill, "When you’re too fast for the road, or for one with many side roads") { v -> edit { it.copy(chill = v) } }; Line()
        Toggle("Road names", s.engine.roadNames, "Once, well before each turn. The bike writes SMS and blinks its lamp each time") { v -> edit { it.copy(roadNames = v) } }; Line()
        Toggle("Bump warnings", s.engine.bumps, "Potholes and speed breakers you’ve hit before") { v -> edit { it.copy(bumps = v) } }; Line()
        Toggle("Fuel warnings", s.engine.fuel) { v -> edit { it.copy(fuel = v) } }; Line()
        Toggle("Song names", s.engine.songs, "Once, when a new song starts. The bike writes SMS and blinks its lamp each time") { v -> edit { it.copy(songs = v) } }
    }
    Group("Spoken alerts", "Google Maps speaks its own turns.") { VoiceMode.entries.forEachIndexed { i, m -> if (i > 0) Line(); Choice(m.label, s.voice == m) { c.store.edit { it.copy(voice = m) } } }; Line(); Cell("Hear the voice", onClick = { c.hearVoice() }) }
    Group("Google Maps", live.lastMaps?.let { "Last read: $it" }) { Cell("Unknown arrows", "Name any the app didn’t recognise", chevron = true, onClick = { go(Sub.ARROWS) }) }
    if (s.slotApps.isNotEmpty()) Group("Apps that want to show text") { s.slotApps.entries.forEachIndexed { i, (app, on) -> if (i > 0) Line(); Toggle(app, on) { v -> c.store.edit { it.copy(slotApps = it.slotApps + (app to v)) } } } }
    if (s.engine.mutedStreets.isNotEmpty()) Group("Muted streets") { s.engine.mutedStreets.forEachIndexed { i, m -> if (i > 0) Line(); Cell(m, onClick = { edit { it.copy(mutedStreets = it.mutedStreets - m) } }) { Text("Unmute", style = T.strong) } } }
    Text("Map data © OpenStreetMap contributors. Includes work from StromX by Adithya Pai B (MIT) and the Inter typeface (OFL).", Modifier.padding(horizontal = 4.dp), muted, style = T.small)
}

/** Lets the rider say which way an arrow picture points, when the app didn't recognise it. */
@Composable fun ArrowsScreen(c: Copilot, s: Settings, back: () -> Unit) = Page("Unknown arrows", back) {
    val all = remember { c.store.icons.listFiles { f -> f.extension == "png" }.orEmpty().toList() }
    val open = all.filter { Arrows.match(it.nameWithoutExtension, s.learned) == null }
    var picked by remember { mutableStateOf<File?>(null) }
    if (open.isEmpty()) Text("Nothing to name. Every arrow Google Maps has shown so far was recognised.", style = T.body, color = muted)
    open.forEach { f ->
        val bmp = remember(f) { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }
        Group {
            Row(Modifier.fillMaxWidth().padding(18.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Box(Modifier.background(Night, androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(10.dp)) { if (bmp != null) Image(bmp, "Arrow from Google Maps", Modifier.size(52.dp)) }
                Secondary(if (picked == f) "Cancel" else "Which way is this?") { picked = if (picked == f) null else f }
            }
            if (picked == f) listOf(Turn.LEFT, Turn.RIGHT, Turn.SLIGHT_LEFT, Turn.SLIGHT_RIGHT, Turn.SHARP_LEFT, Turn.SHARP_RIGHT, Turn.KEEP_LEFT, Turn.KEEP_RIGHT, Turn.U_TURN, Turn.ROUNDABOUT, Turn.STRAIGHT)
                .forEach { t -> Line(); Cell(t.label, onClick = { c.store.edit { it.copy(learned = it.learned + (f.nameWithoutExtension to t)) }; picked = null }) }
        }
    }
    if (s.learned.isNotEmpty()) Group { Cell("Forget ${s.learned.size} learned arrows", danger = true, onClick = { c.store.edit { it.copy(learned = emptyMap()) } }) }
}

/** The road ahead with the route in dark, for a second phone or a handlebar mount. */
@Composable fun RoadScreen(c: Copilot, back: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = back)
    val live by c.live.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val r = live.route
    val v = live.view
    if (r == null || v == null) { LaunchedEffect(Unit) { back() }; return }
    Box(Modifier.fillMaxSize().background(Color(0xFFE9ECE6))) {
        val here = r.line.pointAt(v.along)
        val head = r.line.bearingAt(v.along)
        // Rebuilding this list for every frame would be wasteful; 200 m steps are plenty.
        val side = remember(r, (v.along / 200).toInt()) { r.extras?.side.orEmpty().filter { w -> w.any { distM(it, here) < 1_200 } } }
        Canvas(Modifier.fillMaxSize()) {
            val scale = size.width / 420f
            val origin = Offset(size.width / 2, size.height * 0.75f)
            val a = Math.toRadians(head)
            val k = 111_195.0
            fun at(p: LatLng): Offset {
                val x = (p.lon - here.lon) * k * cos(Math.toRadians(here.lat))
                val y = (p.lat - here.lat) * k
                return Offset(origin.x + ((x * cos(a) - y * sin(a)) * scale).toFloat(), origin.y - ((x * sin(a) + y * cos(a)) * scale).toFloat())
            }
            fun path(points: List<LatLng>) = Path().apply { points.forEachIndexed { i, p -> at(p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
            val road = Stroke(14 * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
            side.forEach { drawPath(path(it), Color(0xFFC3C8C0), style = road) }
            val from = r.line.segmentAt(v.along)
            val to = r.line.segmentAt((v.along + 1_200).coerceAtMost(r.length)) + 1
            if (v.status != NavStatus.OFF_ROUTE) drawPath(path(listOf(here) + r.line.points.subList(from + 1, to + 1)), Night, style = Stroke(9 * scale, cap = StrokeCap.Round, join = StrokeJoin.Round))
            r.maneuvers.filter { it.at in v.along..v.along + 1_200 }.forEach { drawCircle(Color.White, 6 * scale, at(r.line.pointAt(it.at))); drawCircle(Night, 6 * scale, at(r.line.pointAt(it.at)), style = Stroke(2.5f * scale)) }
            drawPath(Path().apply { moveTo(origin.x, origin.y - 14 * scale); lineTo(origin.x + 10 * scale, origin.y + 12 * scale); lineTo(origin.x, origin.y + 6 * scale); lineTo(origin.x - 10 * scale, origin.y + 12 * scale); close() }, Color(0xFFD3261A))
        }
        Column(Modifier.safeDrawingPadding().padding(20.dp)) {
            Text(if (v.status == NavStatus.OFF_ROUTE) "Rerouting" else "${v.next?.turn?.label.orEmpty()} in ${shownDistance(v.toNext)}", color = Night, style = T.title)
            Text(v.next?.road.orEmpty(), color = Night, style = T.body)
        }
        Text("${shownDistance(v.remaining)} to go", Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(20.dp), color = Night, style = T.head)
    }
}
