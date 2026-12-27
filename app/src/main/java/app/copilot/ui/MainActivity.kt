package app.copilot.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as Sys
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.saveable.rememberSaveable
import app.copilot.R
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.copilot.android.*
import app.copilot.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CopilotTheme { Root() } }
    }

    override fun onStart() { super.onStart(); copilot.visible = true; copilot.wakeUp() }
    override fun onStop() { copilot.visible = false; super.onStop() }
}

private enum class Tab(val label: String, val icon: Int) {
    RIDE("Ride", R.drawable.tab_ride), TRIPS("Trips", R.drawable.tab_trips), BIKE("Bike", R.drawable.tab_bike), SETTINGS("Settings", R.drawable.tab_settings)
}

enum class Sub { LAB, ROAD, ARROWS, ROUTES }

@Composable private fun Root() {
    val c = LocalContext.current.copilot
    val settings by c.store.settings.collectAsStateWithLifecycle()
    val live by c.live.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.RIDE) }
    var sub by rememberSaveable { mutableStateOf<Sub?>(null) }
    val close = { sub = null }
    when {
        settings.name.isBlank() -> NameScreen(c)
        live.arrived -> ArrivedScreen(c, live)
        sub == Sub.LAB -> LabScreen(c, settings, close)
        sub == Sub.ROAD -> RoadScreen(c, close)
        sub == Sub.ARROWS -> ArrowsScreen(c, settings, close)
        sub == Sub.ROUTES -> RoutesScreen(c, live, close)
        else -> Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (tab != Tab.RIDE) androidx.activity.compose.BackHandler { tab = Tab.RIDE }
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.RIDE -> RideTab(c, settings, live) { sub = it }
                    Tab.TRIPS -> TripsTab(c)
                    Tab.BIKE -> BikeTab(c, settings) { sub = it }
                    Tab.SETTINGS -> SettingsTab(c, settings) { sub = it }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding().height(60.dp)) {
                Tab.entries.forEach { t ->
                    val color = if (t == tab) MaterialTheme.colorScheme.onSurface else muted
                    Column(Modifier.weight(1f).fillMaxHeight().selectable(t == tab, role = Role.Tab) { tab = t }, Arrangement.Center, Alignment.CenterHorizontally) {
                        Icon(painterResource(t.icon), null, Modifier.size(24.dp), color)
                        Text(t.label, Modifier.padding(top = 3.dp), color, style = T.tab)
                    }
                }
            }
        }
    }
}

@Composable private fun NameScreen(c: Copilot) {
    var name by rememberSaveable { mutableStateOf("") }
    val ok = Frames.ascii(name).isNotBlank()
    val save = { if (ok) c.store.edit { it.copy(name = name.trim()) } }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(horizontal = 24.dp)) {
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(20.dp)).background(Night), Alignment.Center) { PixelArrow(Turn.RIGHT, 40.dp) }
        Text("What should your\nbike call you?", Modifier.padding(top = 28.dp), style = T.title)
        Text("Your V-Strom greets you by name when it connects.", Modifier.padding(top = 10.dp, bottom = 28.dp), style = T.body, color = muted)
        Field(name, "Your name", onGo = save) { name = it.take(Frames.NAME_CHARS) }
        Spacer(Modifier.weight(1.4f))
        Primary("Continue", enabled = ok, onClick = save)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable private fun ArrivedScreen(c: Copilot, live: LiveState) {
    androidx.activity.compose.BackHandler { c.clearArrived() }
    Column(Modifier.fillMaxSize().background(Night).safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Text("🤙", style = T.hero.copy(fontSize = 96.sp, lineHeight = 112.sp))
        Text("It’s done, bro!", Modifier.padding(top = 20.dp), Color.White, style = T.title)
        Text(live.route?.destination?.name ?: "You’ve arrived.", Modifier.padding(top = 8.dp), Color.White.copy(alpha = .65f), style = T.body)
        Spacer(Modifier.weight(1.4f))
        Button(c::clearArrived, Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(Color.White, Night)) { Text("Done", style = T.strong) }
    }
}

private fun Context.granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

private val needed = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)

@Composable private fun RideTab(c: Copilot, settings: Settings, live: LiveState, go: (Sub) -> Unit) {
    val ctx = LocalContext.current
    val link by c.link.state.collectAsStateWithLifecycle()
    val tel by c.link.telemetry.collectAsStateWithLifecycle()
    var to by rememberSaveable { mutableStateOf("") }
    Page("Hey, ${settings.name}", trailing = {
        IconButton({ ctx.open(Intent(ctx, AskActivity::class.java)) }, Modifier.clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.surface)) { Icon(painterResource(R.drawable.ic_mic), "Ask by voice", Modifier.size(22.dp)) }
    }) {
        live.message?.let { Notice(it) { c.clearMessage() } }
        ClusterCard(c, settings, live, link, tel)
        if (live.source == Source.NONE) {
            Setup()
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val start = {
                    if (to.isNotBlank()) {
                        c.wakeUp()
                        val i = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(to.trim())}&mode=l")).setPackage("com.google.android.apps.maps")
                        if (!ctx.open(i)) ctx.open(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.maps")))
                    }
                }
                Field(to, "Where to?", onGo = start) { to = it }
                Primary("Navigate with Google Maps", enabled = to.isNotBlank(), onClick = start)
            }
            Group { Cell("Offline routes", "Save a route for places without signal", chevron = true, onClick = { go(Sub.ROUTES) }) }
        } else {
            if (live.route != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Secondary("Road view", Modifier.weight(1f)) { go(Sub.ROAD) }
                Secondary("End ride", Modifier.weight(1f)) { c.endRide() }
            } else Text("Directions from Google Maps. End the trip there.", style = T.small, color = muted)
        }
    }
}

/** A black card that mirrors the bike: range and fuel when idle, the next turn while riding. */
@Composable private fun ClusterCard(c: Copilot, s: Settings, live: LiveState, link: LinkState, tel: Telemetry?) {
    val soft = Color.White.copy(alpha = .62f)
    val card = if (androidx.compose.foundation.isSystemInDarkTheme()) Color(0xFF1A1B1E) else Night
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(card).padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (link == LinkState.READY) Green else if (s.bikeAddress == null) soft else Amber)
            Text(if (s.bikeAddress == null) "No bike yet" else if (link == LinkState.READY) "V-Strom connected" else link.label, color = soft, style = T.label)
        }
        Spacer(Modifier.height(24.dp))
        val v = live.view
        if (live.source != Source.NONE && v != null) {
            val on = v.status == NavStatus.ON_ROUTE
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                PixelArrow(if (on) v.next?.turn else if (v.status == NavStatus.ARRIVED) Turn.ARRIVE else null, 84.dp)
                Column(Modifier.weight(1f)) {
                    Text(if (on) shownDistance(v.toNext).ifEmpty { "–" } else when (v.status) { NavStatus.OFF_ROUTE -> "Rerouting"; NavStatus.GPS_LOST -> "No signal"; NavStatus.ARRIVED -> "Arrived"; else -> "Ready" },
                        color = Color.White, style = if (on) T.hero.copy(fontSize = 46.sp, lineHeight = 50.sp) else T.title, maxLines = 1)
                    Text(if (on) (if (v.next?.turn == Turn.UNKNOWN) "Follow the road" else v.next?.turn?.label.orEmpty()) else if (v.status == NavStatus.JOINING) "Ride to the start of the route" else "", color = Color.White, style = T.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // Fixed heights, so nothing jumps when a name or message comes and goes.
            Text(v.next?.road.orEmpty(), Modifier.padding(top = 16.dp).height(22.dp), soft, style = T.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            HorizontalDivider(Modifier.padding(vertical = 18.dp), 1.dp, Color.White.copy(alpha = .12f))
            Row { Figure("To go", if (v.remaining.isFinite()) shownDistance(v.remaining) else "–", Modifier.weight(1f)); Figure("Cluster text", live.note ?: "–", Modifier.weight(1.3f)) }
        } else if (tel != null) {
            val range = live.rangeKm
            Text(if (range != null) "${range.toInt()} km" else "${tel.fuelBars ?: "–"} of 6 bars", color = Color.White, style = T.hero)
            Text(if (range != null) "Estimated range" else "Fuel", color = soft, style = T.body)
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(5.dp)) {
                for (i in 1..6) Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(3.dp)).background(if (i <= (tel.fuelBars ?: 0)) (if ((tel.fuelBars ?: 0) == 1) Amber else Color.White) else Color.White.copy(alpha = .14f)))
            }
            HorizontalDivider(Modifier.padding(vertical = 20.dp), 1.dp, Color.White.copy(alpha = .12f))
            Row { Figure("Odometer", "%,d km".format(tel.odometerKm), Modifier.weight(1f)); Figure("Engine", tel.engineTempC?.let { "$it °C" } ?: "–", Modifier.weight(1f)) }
        } else {
            Text(if (s.bikeAddress == null) "Connect your V-Strom" else if (link == LinkState.IDLE) "Not connected" else if (link == LinkState.BLUETOOTH_OFF) "Turn Bluetooth on" else "Turn the ignition on", color = Color.White, style = T.title.copy(fontSize = 28.sp, lineHeight = 34.sp))
            Text(if (s.bikeAddress == null) "Park beside it, switch the ignition on, and force stop Suzuki Ride Connect." else "It connects by itself when the bike is near.", Modifier.padding(top = 8.dp, bottom = 22.dp), soft, style = T.body)
            FindBike(c, s, link)
        }
    }
}

@Composable private fun Figure(label: String, value: String, modifier: Modifier) = Column(modifier) {
    Text(label, color = Color.White.copy(alpha = .62f), style = T.small)
    Text(value, Modifier.padding(top = 2.dp), Color.White, style = T.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable private fun FindBike(c: Copilot, s: Settings, link: LinkState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<List<FoundCluster>?>(null) }
    var looking by remember { mutableStateOf(false) }
    @Composable fun White(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(onClick, Modifier.fillMaxWidth().height(52.dp), enabled, RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(Color.White, Night, Color.White.copy(alpha = .16f), Color.White.copy(alpha = .7f))) { Text(text, style = T.strong) }
    if (s.bikeAddress != null) { if (link == LinkState.IDLE) White("Connect") { c.wakeUp() }; return }
    val search = {
        looking = true
        scope.launch {
            found = emptyList()
            try { c.link.discover { found = it } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { found = emptyList() }
            looking = false
        }
        Unit
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (ctx.granted(Manifest.permission.BLUETOOTH_SCAN)) search() }
    found?.forEach { b -> Row(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .1f)).clickable(b.isVStrom) { c.chooseBike(b) }.padding(16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column { Text(if (b.isVStrom) "V-Strom SX" else "Another Suzuki", color = Color.White, style = T.strong); Text(b.name, color = Color.White.copy(alpha = .62f), style = T.small) }
        if (b.isVStrom) Text("Connect", color = Color.White, style = T.strong)
    } }
    if (found?.isEmpty() == true && !looking) Text("No bike found. Check Bluetooth and the ignition, stand closer, and try again.", Modifier.padding(bottom = 14.dp), Color.White, style = T.small)
    White(if (looking) "Searching…" else "Find my bike", !looking) { if (ctx.granted(Manifest.permission.BLUETOOTH_SCAN)) search() else ask.launch(needed) }
}

/** Only the steps still missing. It disappears once everything is allowed. */
@SuppressLint("BatteryLife") // Sideloaded for one rider; needed so Google Maps can wake the app.
@Composable private fun Setup() {
    val ctx = LocalContext.current
    var check by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { check++; onPauseOrDispose { } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { check++; ctx.copilot.wakeUp() }
    val app = Uri.parse("package:${ctx.packageName}")
    val info = { ctx.open(Intent(Sys.ACTION_APPLICATION_DETAILS_SETTINGS, app)); Unit }
    val basics = remember(check) { needed.all { ctx.granted(it) } }
    val always = remember(check) { ctx.granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
    val listener = remember(check) { Sys.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty().contains(ComponentName(ctx, PhoneListener::class.java).flattenToString()) }
    val battery = remember(check) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    val steps = buildList<Triple<String, String, () -> Unit>> {
        if (!basics) add(Triple("Bluetooth and location", "To reach the bike and warn about lanes and bumps", { ask.launch(needed) }))
        if (basics && !always) add(Triple("Location in your pocket", "Choose “Allow all the time”", { ask.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) }))
        if (!listener) add(Triple("Read Google Maps", "Notification access, for turns and caller names", { ctx.open(Intent(Sys.ACTION_NOTIFICATION_LISTENER_SETTINGS)); Unit }))
        if (!battery) add(Triple("Run in the background", "So Google Maps can wake the app", { ctx.open(Intent(Sys.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app)); Unit }))
    }
    if (steps.isEmpty()) return
    Group("Finish setting up", if (!listener) "If Android says “restricted setting”, open App info, tap ⋮, then “Allow restricted settings”." else null) {
        steps.forEachIndexed { i, (title, why, act) -> if (i > 0) Line(); Cell(title, why, chevron = true, onClick = act) }
        Line(); Cell("App info", chevron = true, onClick = info)
    }
}

fun Context.open(i: Intent): Boolean = runCatching { startActivity(i) }.isSuccess

fun shownDistance(m: Double) = if (!m.isFinite()) "" else Frames.distance(m).let { (d, u) -> if (d.isBlank()) "" else if (u == 'M') "${d.trimStart('0').ifEmpty { "0" }} m" else "${d.trimStart('0').let { if (it.startsWith('.')) "0$it" else it }} km" }

@Composable private fun BikeTab(c: Copilot, s: Settings, go: (Sub) -> Unit) {
    val link by c.link.state.collectAsStateWithLifecycle()
    val tel by c.link.telemetry.collectAsStateWithLifecycle()
    val live by c.live.collectAsStateWithLifecycle()
    Page("Bike") {
        Group("Connection") {
            Cell("V-Strom SX", s.bikeName ?: "Not set up", if (s.bikeAddress == null) null else if (link == LinkState.READY) "Connected" else link.label)
            if (s.bikeAddress != null) {
                Line()
                if (link == LinkState.IDLE) Cell("Connect", onClick = { c.wakeUp() }) else Cell("Disconnect", onClick = { c.disconnect() })
            }
        }
        Group("Now", if (tel == null) "Readings appear when the bike is connected." else null) {
            Cell("Speed", value = tel?.let { "${it.speedKmh} km/h" } ?: "–"); Line()
            Cell("Fuel", value = tel?.fuelBars?.let { "$it of 6" } ?: "–"); Line()
            Cell("Estimated range", value = live.rangeKm?.let { "${it.toInt()} km" } ?: "–"); Line()
            Cell("Engine", value = tel?.engineTempC?.let { "$it °C" } ?: "–"); Line()
            Cell("Odometer", value = tel?.let { "%,d km".format(it.odometerKm) } ?: "–")
        }
        Group("Before your first ride", "See what your cluster can draw. Do this standing still.") {
            Cell("Parked test", "${s.icons.size} of 52 arrows checked, text ${if (s.engine.textSlot == TextSlot.NONE) "off" else "on"}", chevron = true, onClick = { go(Sub.LAB) })
        }
        if (s.bikeAddress != null) Group { Cell("Forget this bike", danger = true, onClick = { c.forgetBike() }) }
    }
}

@Composable private fun RoutesScreen(c: Copilot, live: LiveState, back: () -> Unit) = Page("Offline routes", back) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var places by remember { mutableStateOf<List<Place>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<List<Route>>(emptyList()) }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(live.route, live.busy) { saved = withContext(Dispatchers.IO) { c.store.savedRoutes() } }
    if (live.route != null) LaunchedEffect(live.route.id) { back() }
    live.message?.let { Notice(it) { c.clearMessage() } }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val search = {
        focus.clearFocus()
        if (text.isNotBlank() && !searching) {
            searching = true; error = null
            scope.launch {
                try { places = c.search(text.trim()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = "Couldn’t search. Check your internet connection." }
                searching = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Field(text, "Search for a place", onGo = search) { text = it }
        Primary(if (searching) "Searching…" else if (live.busy) "Planning…" else "Search", enabled = text.isNotBlank() && !searching && !live.busy, onClick = search)
        Text(error ?: "Uses OpenStreetMap. Works without signal and warns about pumps ahead, but doesn’t know about traffic.", style = T.small, color = if (error != null) MaterialTheme.colorScheme.error else muted)
    }
    places?.let { l -> Group("Results") { if (l.isEmpty()) Cell("Nothing found"); l.forEachIndexed { i, p -> if (i > 0) Line(); Cell(p.name, p.detail.ifEmpty { null }, enabled = !live.busy, chevron = true, onClick = { c.plan(p.name, p.pos) }) } } }
    if (saved.isNotEmpty()) Group("Saved", "Preview plays the route on your cluster while the bike is parked.") {
        saved.forEachIndexed { i, r ->
            if (i > 0) Line()
            Cell(r.name, value = shownDistance(r.length), onClick = { open = if (open == r.id) null else r.id })
            if (open == r.id) Row(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
                Secondary("Ride", Modifier.weight(1f)) { c.startSaved(r) }
                Secondary("Preview", Modifier.weight(1.2f)) { c.startDemo(r) }
                Secondary("Delete", Modifier.weight(1f)) { c.store.deleteRoute(r.id); saved = saved - r }
            }
        }
    }
}
