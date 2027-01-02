package app.copilot.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.TelephonyManager
import app.copilot.core.*
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class Source { NONE, GOOGLE_MAPS, BUILT_IN, DEMO }

data class LiveState(
    val source: Source = Source.NONE,
    val view: NavView? = null,
    val note: String? = null,
    val rangeKm: Double? = null,
    val route: Route? = null,
    val pos: LatLng? = null,
    /** Set on arrival and cleared by the rider, so the phone still says it when taken out of the pocket. */
    val arrived: Boolean = false,
    val message: String? = null,
    val busy: Boolean = false,
    val lastMaps: String? = null,
)

class CopilotApp : Application() {
    val copilot by lazy { Copilot(this) }
}

val Context.copilot: Copilot get() = (applicationContext as CopilotApp).copilot

/**
 * Joins the engine to the bike, the phone's sensors and the screens. Engine access happens only on
 * [scope], which runs one thing at a time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Copilot(private val app: Context) {
    private val _live = MutableStateFlow(LiveState())
    val live: StateFlow<LiveState> = _live.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1) + CoroutineExceptionHandler { _, e ->
        _live.update { it.copy(message = "Something went wrong: ${e.message}", busy = false) }
        android.util.Log.e("Copilot", "failure", e)
    })
    val store = Store(app)
    val link = ClusterLink(app, scope)
    val rideLog = RideLog(store.rides)
    private val speaker = Speaker(app)
    private val watch = BikeWatch(app)
    private val engine = Engine(
        store.settings.value.engine,
        Fuel(store.read("fuel.json")?.let { runCatching { JSONObject(it) }.getOrNull() }),
        RoadMemory(store.read("bumps.json")?.let { runCatching { JSONArray(it) }.getOrNull() }),
        System.currentTimeMillis().toString(),
    )

    private var loop: Job? = null
    private var sender: Job? = null
    private var demo: Job? = null
    private var rerouting: Job? = null
    private var lastFix: Fix? = null
    private var busySince = 0L
    private var metBike = false
    /** Stops the bike from waking the app again until this trip ends or the rider opens the app. */
    private var paused = false
    private var gps: String? = null
    private var gpsAllowed = false
    /** When the bike last moved. Warnings need GPS on every ride, with or without directions, but not while parked. */
    private var movedAt = -RIDING_MS
    private fun riding() = link.state.value == LinkState.READY && now() - movedAt < RIDING_MS
    /** Times the bike was seen but could not be connected to, for example because Suzuki's app holds it. */
    private var missed = 0
    private var missedAt = 0L

    // Latest frames waiting to be sent. Only the newest navigation frame matters.
    @Volatile private var navOut: ByteArray? = null
    private val textOut = ArrayDeque<ByteArray>()
    @Volatile private var labFrame: ByteArray? = null
    @Volatile var visible = false

    private fun now() = SystemClock.elapsedRealtime()
    private fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    init {
        scope.launch { store.settings.collect { engine.config = it.engine } }
        // Switching Bluetooth off ends the watch without telling anyone.
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_ON) scope.launch { watch.stop(); if (loop?.isActive != true) watchForBike() }
            }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        scope.launch {
            link.telemetry.collect { t ->
                if (t == null) return@collect
                engine.onTelemetry(t)
                rideLog.add(t, lastFix?.takeIf { now() - it.timeMs < 10_000 })
                if (t.speedKmh > 0) {
                    movedAt = now()
                    labFrame = null
                    if (demo != null) endRide()
                }
                listenForJolts(t.speedKmh > 14 && gps != null && engine.config.bumps)
            }
        }
    }

    // ---- Running in the background ----

    /** Called by the service once Android has let it run. [location] says if GPS may be used. */
    fun onServiceStarted(location: Boolean) = scope.launch {
        watch.stop()
        gpsAllowed = gpsAllowed || location
        busySince = now()
        val s = store.settings.value
        if (link.state.value == LinkState.IDLE && s.bikeAddress != null && has(Manifest.permission.BLUETOOTH_CONNECT)) link.start(s.bikeAddress, s.name.ifEmpty { "RIDER" })
        if (loop?.isActive != true) loop = scope.launch { run() }
        if (sender?.isActive != true) sender = scope.launch { sendLoop() }
    }

    private suspend fun run() {
        // This starts when the bike shows up and ends minutes after it is switched off.
        engine.newRide(System.currentTimeMillis().toString())
        while (scope.isActive) {
            val t = now()
            val out = engine.tick(t, LocalTime.now())
            val guiding = engine.route != null || engine.followingMaps
            navOut = out.nav
            out.text?.let { textOut.addLast(it) }
            out.speech.forEach { speaker.say(it, store.settings.value.voice) }
            if (out.offRoute) replan()
            if (link.state.value == LinkState.READY) diary(out)
            _live.update {
                it.copy(
                    source = if (demo != null) Source.DEMO else if (engine.route != null) Source.BUILT_IN else if (engine.followingMaps) Source.GOOGLE_MAPS else Source.NONE,
                    view = out.view, note = out.noteLine, rangeKm = engine.fuel.rangeKm(), route = engine.route, pos = lastFix?.pos,
                    arrived = it.arrived || out.speech.any { s -> s == "It's done, bro!" },
                )
            }
            useGps(when {
                !gpsAllowed || demo != null -> null
                // Google Maps already runs the GPS, so asking for every reading costs next to nothing, and chill reminders need them.
                engine.route != null || engine.followingMaps && link.state.value == LinkState.READY || riding() -> LocationManager.GPS_PROVIDER
                engine.followingMaps || link.state.value == LinkState.READY -> LocationManager.PASSIVE_PROVIDER
                else -> null
            })
            val linked = link.state.value == LinkState.READY
            if (linked) { metBike = true; missed = 0 }
            val busy = guiding && (linked || engine.route != null) || riding()
            keepAwake(busy)
            if (engine.route != null || visible || linked) busySince = t
            // No bike, no service: after this, BikeWatch starts it again if the bike shows up.
            if (t - busySince > if (metBike) IDLE_STOP_MS else NO_BIKE_STOP_MS) { shutDown(); return }
            // Once the arrival message has been shown, the built-in ride is over.
            if (engine.route != null && out.view?.status == NavStatus.ARRIVED && out.nav == null && out.noteLine == null) endRide()
            delay(if (busy) 250 else 1_000)
        }
    }

    private var diaryLast = ""

    /** What the cluster was told and why, kept only on this phone, so a ride can be looked into afterwards. */
    private fun diary(o: Output) {
        val street = engine.currentStreet()
        val key = "${o.view?.status} ${o.view?.next?.turn} street=${street?.kind}/${street?.limitKmh} note=${o.noteLine}${if (o.lamp) " lamp" else ""}"
        if (key == diaryLast) return
        diaryLast = key
        store.diary("${LocalTime.now().toString().take(12)} $key kmh=${lastFix?.let { (it.speed * 3.6).toInt() }} to=${o.view?.toNext?.takeIf { it.isFinite() }?.toInt()}")
    }

    private suspend fun sendLoop() {
        var lastNav: ByteArray? = null
        var navAt = 0L
        var beatAt = 0L
        var popupAt = -60_000L
        while (scope.isActive) {
            if (link.state.value != LinkState.READY) { lastNav = null; textOut.clear(); delay(250); continue }
            val t = now()
            val nav = labFrame ?: navOut
            when {
                nav != null && (!nav.contentEquals(lastNav) || t - navAt >= 900) -> { if (link.send(nav)) { lastNav = nav; navAt = t } }
                textOut.isNotEmpty() -> textOut.removeFirst().let { f -> if (link.send(f) && f[1] == '5'.code.toByte()) popupAt = now() }
                t - beatAt >= 1_000 -> { beatAt = t; link.send(heartbeat(t - popupAt in LAMP_MS..15_000)) }
                else -> delay(60)
            }
        }
    }

    /** [clear] tells the cluster the message was read, which puts out the envelope and should stop the lamp. */
    private fun heartbeat(clear: Boolean): ByteArray {
        val b = app.getSystemService(BatteryManager::class.java)
        val bars = runCatching { app.getSystemService(TelephonyManager::class.java).signalStrength?.level }.getOrNull() ?: 0
        return Frames.heartbeat(b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), b.isCharging, bars, LocalTime.now(), clear)
    }

    fun disconnect() = scope.launch { paused = true; shutDown() }

    private suspend fun shutDown() {
        demo?.cancel(); demo = null
        engine.stop()
        engine.tick(now(), LocalTime.now()).let { o -> o.text?.let { link.send(it) }; o.nav?.let { link.send(it) } }
        useGps(null); keepAwake(false); listenForJolts(false)
        sender?.cancel()
        link.stop()
        rideLog.end()
        save()
        speaker.release()
        gpsAllowed = false
        navOut = null
        if (!metBike) { missed++; missedAt = now() }
        metBike = false
        _live.update { it.copy(source = Source.NONE, view = null, note = null, route = null) }
        RideService.stop(app)
        watchForBike()
        loop?.cancel()
    }

    private fun save() {
        runCatching {
            store.write("fuel.json", engine.fuel.toJson().toString())
            store.write("bumps.json", engine.memory.toJson().toString())
        }
    }

    private val wake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "copilot:guiding").apply { setReferenceCounted(false) }

    @SuppressLint("WakelockTimeout") // Renewed while guiding; the timeout frees it if the app hangs.
    private fun keepAwake(on: Boolean) { if (on) wake.acquire(60_000) else if (wake.isHeld) wake.release() }

    // ---- Location and jolts ----

    private val locations = LocationListener { l: Location ->
        scope.launch {
            if (demo != null) return@launch
            val at = l.elapsedRealtimeNanos / 1_000_000
            val old = lastFix?.takeIf { at - it.timeMs < 5_000 }
            // Rough positions from mobile masts and Wi-Fi have no speed. They must not look like standing still.
            if (old != null && (at <= old.timeMs || !l.hasSpeed())) return@launch
            val f = Fix(LatLng(l.latitude, l.longitude), if (l.hasSpeed()) l.speed.toDouble() else (link.telemetry.value?.speedKmh ?: 0) / 3.6,
                if (l.hasBearing()) l.bearing.toDouble() else old?.bearing, if (l.hasAccuracy()) l.accuracy.toDouble() else 99.0, at)
            lastFix = f
            engine.onFix(f)
            loadStreets(f)
        }
    }

    private var streetJob: Job? = null
    private var streetsAskedAt = -60_000L

    /** Fetches the next patch of streets before the rider leaves the current one, about once a kilometre. */
    private fun loadStreets(f: Fix) {
        if (!engine.config.chill || link.state.value != LinkState.READY) return
        if (engine.streets?.let { distM(it.centre, f.pos) < 800 } == true || streetJob?.isActive == true || now() - streetsAskedAt < 10_000) return
        streetsAskedAt = now()
        // Look ahead, so the patch is mostly road still to come.
        val at = f.bearing?.let { offset(f.pos, it, 500.0) } ?: f.pos
        streetJob = scope.launch {
            // Streets rarely change, so known ones work at once and without signal.
            val saved = withContext(Dispatchers.IO) { store.streets.near(f.pos, 700.0) }
            val (centre, ways) = saved ?: (at to (MapServices.streetsNear(at) ?: return@launch).also { a -> withContext(Dispatchers.IO) { store.streets.save(at, a) } })
            engine.streets = withContext(Dispatchers.Default) { StreetMap(centre, MapServices.PATCH_M.toDouble(), ways.objects()) }
        }
    }

    private fun useGps(provider: String?) {
        if (provider == gps) return
        val m = app.getSystemService(LocationManager::class.java)
        m.removeUpdates(locations)
        gps = null
        if (provider == null || !has(Manifest.permission.ACCESS_FINE_LOCATION)) return
        try {
            m.requestLocationUpdates(provider, 1_000L, 0f, locations, Looper.getMainLooper())
            gps = provider
        } catch (e: SecurityException) { gpsAllowed = false } catch (e: IllegalArgumentException) { gpsAllowed = false }
    }

    private val jolts = object : SensorEventListener {
        private val detector = JoltDetector()
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            val f = lastFix ?: return
            if (now() - f.timeMs > 3_000 || f.bearing == null) return
            if (detector.onSample(e.values[0], e.values[1], e.values[2], e.timestamp / 1_000_000, f.speed)) scope.launch { markBump(false) }
        }
    }
    private var listening = false

    private fun listenForJolts(on: Boolean) {
        if (on == listening) return
        val m = app.getSystemService(SensorManager::class.java)
        if (on) m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { m.registerListener(jolts, it, 20_000) } else m.unregisterListener(jolts)
        listening = on
    }

    private fun markBump(manual: Boolean): Boolean {
        val f = lastFix?.takeIf { now() - it.timeMs < 5_000 } ?: return false
        val dir = f.bearing ?: return false
        // The last GPS reading can be a second old, which is 15 m at 55 km/h.
        engine.recordBump(offset(f.pos, dir, f.speed * (now() - f.timeMs).coerceIn(0, 1_500) / 1000.0), dir, manual)
        return true
    }

    // ---- Google Maps ----

    fun onMaps(fields: MapsFields) = scope.launch {
        val s = MapsParser.parse(fields, LocalTime.now(), store.settings.value.learned) ?: return@launch
        val first = !engine.followingMaps
        // English text names the turn, so its picture can be recognised later without text.
        val key = fields.iconKey
        val sure = MapsParser.parse(fields.copy(iconKey = null), LocalTime.now())?.turn
        if (key != null && sure != null && sure !in setOf(Turn.STRAIGHT, Turn.ARRIVE) && Arrows.match(key, store.settings.value.learned) == null) store.edit { it.copy(learned = it.learned + (key to sure)) }
        engine.onMapsStep(s, now())
        _live.update { it.copy(lastMaps = listOfNotNull(fields.title, fields.text, fields.subText).joinToString(" | "), arrived = if (first && !s.arrived) false else it.arrived) }
        if (loop?.isActive != true) watchForBike()
    }

    /** Waits for the bike without running anything, with or without directions. */
    private fun watchForBike() {
        val bike = store.settings.value.bikeAddress
        if (bike != null && !paused) watch.start(bike) else watch.stop()
    }

    /** Android has just seen the bike. Called from a broadcast, so the service must be started straight away. */
    fun onBikeNear() {
        // The bike is there but busy: trying again every minute would only drain the battery.
        if (missed >= 3 && now() - missedAt < BUSY_BIKE_MS) return
        RideService.start(app)
        scope.launch { watch.stop() }
    }

    fun onMapsEnded() = scope.launch { paused = false; engine.onMapsEnded(now()); if (loop?.isActive != true) watchForBike() }

    /** Connects now, because the rider opened the app or chose a bike. */
    fun wakeUp() = scope.launch {
        paused = false
        missed = 0
        // Even if already running: started from a visible app, the service may also use location.
        if (store.settings.value.bikeAddress != null) RideService.start(app)
    }

    fun chooseBike(b: FoundCluster) = scope.launch {
        link.stop()
        store.edit { it.copy(bikeAddress = b.address, bikeName = b.name) }
        paused = false
        RideService.start(app)
    }

    fun forgetBike() = scope.launch { store.edit { it.copy(bikeAddress = null, bikeName = null) }; shutDown() }

    // ---- Calls, messages and other apps ----

    fun onCall(name: String) = scope.launch { engine.post(Note(NoteKind.CALL, listOf(name), emptyList(), now() + 15_000)) }
    fun onCallEnded() = scope.launch { if (engine.config.calls) textOut.addLast(Frames.call("", false)) }
    fun onMessage(from: String) = scope.launch { engine.post(Note(NoteKind.MESSAGE, listOf("MSG $from"), emptyList(), now() + 60_000)) }
    fun onSong(title: String, artist: String) = scope.launch {
        if (engine.config.songs && link.state.value == LinkState.READY) Engine.songNote(title, artist, engine.config.textChars, now() + 30_000)?.let(engine::post)
    }
    fun onAppText(text: String) = scope.launch { engine.post(Note(NoteKind.APP, listOf(text), emptyList(), now() + 60_000)) }

    // ---- Built-in routes ----

    fun plan(name: String, to: LatLng) = scope.launch {
        _live.update { it.copy(busy = true, message = null) }
        try {
            val from = here()
            if (from == null) { note("Waiting for GPS. Step outside and try again."); return@launch }
            begin(MapServices.route(from, listOf(name to to)).renamed(java.util.UUID.randomUUID().toString(), name))
        } catch (e: CancellationException) { throw e } catch (e: Exception) { note("Couldn't plan that route: ${e.message}") }
        finally { _live.update { it.copy(busy = false) } }
    }

    fun startSaved(r: Route) = scope.launch { begin(r) }

    private fun begin(r: Route) {
        demo?.cancel(); demo = null
        engine.start(r)
        _live.update { it.copy(arrived = false, message = null, route = r) }
        store.saveRoute(r)
        RideService.start(app)
        if (r.extras?.complete != true) scope.launch {
            val x = MapServices.extras(r)
            engine.addExtras(x, r.id)
            store.saveRoute(r.with(x))
        }
    }

    private fun replan() {
        if (rerouting?.isActive == true || demo != null) return
        val f = lastFix ?: return
        val stops = engine.stopsLeft.map { it.name to it.pos }.ifEmpty { return }
        val old = engine.route ?: return
        rerouting = scope.launch {
            try {
                val r = MapServices.route(f.pos, stops, f.bearing?.takeIf { f.speed > 2.5 })
                if (engine.route === old) engine.reroute(r)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // No signal: the arrow stays cleared and rejoining the old route still works.
                delay(5_000)
            }
        }
    }

    fun endRide() {
        scope.launch {
            demo?.cancel(); demo = null
            engine.stop()
            save()
        }
    }

    /** Plays [r] on the real cluster while parked. */
    fun startDemo(r: Route) = scope.launch {
        if ((link.telemetry.value?.speedKmh ?: 0) > 0) { note("Park the bike first."); return@launch }
        begin(r)
        demo = scope.launch {
            var s = 0.0
            while (s < r.length + 40) {
                val here = s.coerceAtMost(r.length)
                val f = Fix(r.line.pointAt(here), if (s < r.length) DEMO_MS else 0.0, r.line.bearingAt(here), 5.0, now())
                lastFix = f
                engine.onFix(f)
                delay(1_000)
                s += DEMO_MS
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun here(): LatLng? {
        lastFix?.takeIf { now() - it.timeMs < 30_000 }?.let { return it.pos }
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) { note("Allow location to plan a route."); return null }
        val m = app.getSystemService(LocationManager::class.java)
        val got = kotlinx.coroutines.CompletableDeferred<Location?>()
        val cancel = android.os.CancellationSignal()
        val provider = if (m.isProviderEnabled(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
        m.getCurrentLocation(provider, cancel, app.mainExecutor) { got.complete(it) }
        val l = kotlinx.coroutines.withTimeoutOrNull(20_000) { got.await() }
        cancel.cancel()
        return l?.let { LatLng(it.latitude, it.longitude) }
    }

    suspend fun search(text: String): List<Place> = MapServices.search(text, lastFix?.pos)

    // ---- Voice requests ----

    fun ask(said: String) = scope.launch {
        when (val r = Request.parse(said)) {
            null -> reply("Sorry, I didn't get that.")
            Request.MarkBump -> { val ok = markBump(true); if (ok) save(); reply(if (ok) "Marked." else "I need GPS to mark that.") }
            Request.MuteStreet -> {
                val key = engine.currentStreet()?.key
                if (key == null) reply("I don't know this street.") else {
                    store.edit { it.copy(engine = it.engine.copy(mutedStreets = it.engine.mutedStreets + key)) }
                    reply("Okay, no reminders on this street.")
                }
            }
            Request.FuelLeft -> reply(engine.fuel.rangeKm()?.let { "About ${it.toInt()} kilometres of fuel left." } ?: "I haven't read the fuel gauge yet.")
            Request.NextTurn -> {
                val v = _live.value.view
                val m = v?.next
                reply(if (m == null || !v.toNext.isFinite() || m.turn == Turn.UNKNOWN) "I don't have a next turn." else "In ${Engine.spokenDistance(v.toNext)}, ${m.turn.spoken}.")
            }
            Request.HowFar -> {
                val v = _live.value.view
                reply(if (v == null || !v.remaining.isFinite()) "No route is running." else "${Engine.spokenDistance(v.remaining)} to go, about ${(v.secondsLeft / 60).toInt().coerceAtLeast(1)} minutes.")
            }
            Request.EndRide -> { reply(if (engine.route != null) "Ride ended." else "Stop the navigation in Google Maps."); if (engine.route != null) endRide() }
            is Request.FindFuel -> findFuel(r)
        }
    }

    private suspend fun findFuel(r: Request.FindFuel) {
        val v = _live.value.view
        val planned = engine.details()?.extras?.pumps
        val ahead = if (engine.route != null && v != null && planned != null) planned.filter { it.at > v.along + 300 && it.at < v.along + r.withinKm * 1000 }.map { it to it.at - v.along }
        else {
            val at = here() ?: return reply("I need GPS to look for fuel.")
            (MapServices.fuelNear(at, r.withinKm) ?: return reply("I couldn't reach the map service.")).map { it to it.at }
        }
        val (pump, away) = ahead.firstOrNull { !r.food || it.first.food != null } ?: return reply("I found nothing${if (r.food) " with food" else ""} in range.")
        val what = "${pump.name}${pump.food?.let { " with $it" }.orEmpty()}, ${Engine.spokenDistance(away)} away"
        val old = engine.route
        if (old == null) return reply("$what. Add it as a stop in Google Maps.")
        val f = lastFix ?: return reply(what)
        try {
            val new = MapServices.route(f.pos, listOf(pump.name to pump.pos) + engine.stopsLeft.map { it.name to it.pos }, f.bearing)
            if (engine.route === old) { engine.reroute(new); engine.post(Note(NoteKind.APP, listOf("STOP ADDED"), emptyList(), now() + 20_000)); reply("Added $what.") }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { reply("$what. I couldn't add it without signal.") }
    }

    private fun reply(text: String) { speaker.say(text, if (store.settings.value.voice == VoiceMode.OFF) VoiceMode.OFF else VoiceMode.ALWAYS); note(text) }
    /** Lets the rider hear the voice without riding. */
    fun hearVoice() = speaker.say(Engine.SAY_SIDE_LANES, VoiceMode.ALWAYS)
    private fun note(text: String) = _live.update { it.copy(message = text) }
    fun clearMessage() = _live.update { it.copy(message = null) }
    fun clearArrived() = _live.update { it.copy(arrived = false) }

    // ---- Parked test ----

    /** Null when testing is allowed, otherwise why it isn't. */
    fun labBlocked(): String? = when {
        link.state.value != LinkState.READY -> "Connect to the bike first."
        (link.telemetry.value?.speedKmh ?: 1) > 0 -> "The bike must be standing still."
        _live.value.source != Source.NONE -> "End the ride first."
        else -> null
    }

    fun labShow(frame: ByteArray?) { labFrame = if (frame != null && labBlocked() == null) frame else null; if (frame == null) scope.launch { textOut.addLast(Frames.navEnd()) } }
    /** Stops sending the arrow without clearing the screen, as a full-screen message does. */
    fun labHold() { labFrame = null }
    /** Allowed even once the bike moves, so a test call can't stay up. */
    fun labEndCall() = scope.launch { textOut.addLast(Frames.call("", false)) }
    fun labSend(frame: ByteArray) = scope.launch { if (labBlocked() == null) textOut.addLast(frame) }

    private companion object {
        /** About three blinks. Not yet seen on the bike: the cluster may keep blinking until the words go. */
        const val LAMP_MS = 3_000L
        const val RIDING_MS = 2 * 60_000L
        const val BUSY_BIKE_MS = 10 * 60_000L
        const val IDLE_STOP_MS = 3 * 60_000L
        const val NO_BIKE_STOP_MS = 60_000L
        const val DEMO_MS = 13.0
    }
}
