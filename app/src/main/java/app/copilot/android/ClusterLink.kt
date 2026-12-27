package app.copilot.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.SystemClock
import app.copilot.core.Frames
import app.copilot.core.Telemetry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

enum class LinkState(val label: String) {
    IDLE("Not connected"), BLUETOOTH_OFF("Bluetooth is off"), SEARCHING("Looking for the bike"),
    CONNECTING("Connecting"), READY("Connected"),
}

data class FoundCluster(val address: String, val name: String, val rssi: Int) {
    /** ?BM01 is the V-Strom SX in the official app's model table. */
    val isVStrom get() = name.substring(1, 5) == "BM01"
}

/**
 * Keeps one connection to the cluster alive until told to stop, reconnecting by itself.
 *
 * The order of the handshake matters: discover, MTU, a pause, notifications, then identity. Android
 * allows one Bluetooth operation at a time, so each step waits for the previous one's answer.
 */
@SuppressLint("MissingPermission") // Callers check BLUETOOTH_CONNECT/SCAN; a revoked one is caught as SecurityException.
class ClusterLink(private val context: Context, private val scope: CoroutineScope) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _state = MutableStateFlow(LinkState.IDLE)
    val state: StateFlow<LinkState> = _state.asStateFlow()
    private val _telemetry = MutableStateFlow<Telemetry?>(null)
    /** Latest reading, or null while disconnected so stale values are never shown as current. */
    val telemetry: StateFlow<Telemetry?> = _telemetry.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private var job: Job? = null
    @Volatile private var session: Session? = null

    fun log(line: String) {
        val stamp = java.time.LocalTime.now().toString().take(12)
        _log.update { (it + "$stamp $line").takeLast(500) }
    }

    fun start(address: String, riderName: String) {
        stop()
        job = scope.launch {
            var failures = 0
            var firstTime = true
            while (true) {
                if (adapter?.isEnabled != true) {
                    _state.value = LinkState.BLUETOOTH_OFF
                    delay(1_000)
                    continue
                }
                val streamed = try {
                    connectOnce(address, riderName, firstTime, fast = failures < 4)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    log("Bluetooth permission missing: ${e.message}")
                    false
                } catch (e: Exception) {
                    log("Link failed: ${e.message}")
                    false
                }
                if (streamed) { failures = 0; firstTime = false } else failures++
                // Android blocks apps that start more than five scans in 30 s, so back off quickly.
                delay(if (streamed) 500L else (1_000L shl failures.coerceAtMost(3)))
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        session?.close()
        session = null
        _telemetry.value = null
        _state.value = LinkState.IDLE
    }

    /** Sends one frame and waits for the cluster to accept it. */
    suspend fun send(frame: ByteArray): Boolean {
        require(Frames.isValid(frame)) { "Refusing to send a malformed frame" }
        if (_state.value != LinkState.READY) return false
        return session?.write(frame) ?: false
    }

    private suspend fun connectOnce(address: String, riderName: String, firstTime: Boolean, fast: Boolean): Boolean {
        _state.value = LinkState.SEARCHING
        val device = find(address, fast) ?: return false
        _state.value = LinkState.CONNECTING
        val s = Session()
        session = s
        var streamed = false
        try {
            s.open(device)
            s.await<Event.Connected>(12_000)
            check(s.gatt!!.discoverServices()) { "discovery refused" }
            check(s.await<Event.Services>(10_000).ok) { "discovery failed" }
            val service = s.gatt!!.getService(SERVICE) ?: error("this device is not a supported cluster")
            s.writer = service.getCharacteristic(WRITE) ?: error("no write channel")
            val notify = service.getCharacteristic(NOTIFY) ?: error("no notify channel")
            // Without a larger MTU the 30-byte frames would be cut to 20.
            if (s.gatt!!.requestMtu(247)) {
                val mtu = s.await<Event.Mtu>(5_000).mtu
                check(mtu >= 33) { "MTU $mtu is too small" }
            } else error("MTU refused")
            delay(500)
            s.enableNotifications(notify)
            log("Handshake done, greeting the cluster")

            var tries = 0
            while (s.firstFrame.isActive && tries < 3) {
                tries++
                check(s.write(Frames.identity(riderName, firstTime && tries == 1))) { "greeting not accepted" }
                withTimeoutOrNull(8_000) { s.firstFrame.await() }
            }
            check(s.firstFrame.isCompleted) { "the cluster stayed silent" }
            streamed = true
            _state.value = LinkState.READY
            log("Connected")
            // Readings arrive every 5 s; three missed ones mean a dead link Android hasn't noticed.
            while (SystemClock.elapsedRealtime() - s.lastFrameAt < 16_000) {
                if (withTimeoutOrNull(1_000) { s.closed.await() } != null) break
            }
            log("Link lost${s.closed.takeIf { it.isCompleted }?.let { ": ${it.await()}" } ?: ": no data"}")
            return true
        } finally {
            _telemetry.value = null
            // Not after stop(): that has already set the final state.
            if (streamed && currentCoroutineContext().isActive) _state.value = LinkState.SEARCHING
            s.close()
            if (session === s) session = null
        }
    }

    /** Waits for the bike to appear. Connecting straight after seeing it is much faster than autoConnect. */
    private suspend fun find(address: String, fast: Boolean): BluetoothDevice? = scan(
        listOf(ScanFilter.Builder().setDeviceAddress(address).build()), 25_000,
        // After a couple of minutes without the bike, search gently to spare the battery.
        if (fast) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER,
    ) { it.device }

    private suspend fun <T : Any> scan(filters: List<ScanFilter>, ms: Long, mode: Int = ScanSettings.SCAN_MODE_LOW_LATENCY, pick: (ScanResult) -> T?): T? {
        val scanner = adapter?.bluetoothLeScanner ?: return null
        val hit = CompletableDeferred<T>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) { pick(r)?.let { hit.complete(it) } }
            override fun onScanFailed(code: Int) { hit.completeExceptionally(IllegalStateException("scan error $code")) }
        }
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(mode).build(), cb)
        try {
            return withTimeoutOrNull(ms) { hit.await() }
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }

    /** Lists nearby clusters for first-time pairing; the rider picks, so a friend's bike isn't taken by mistake. */
    suspend fun discover(ms: Long = 8_000, onFound: (List<FoundCluster>) -> Unit) {
        val found = LinkedHashMap<String, FoundCluster>()
        scan(emptyList(), ms) { r ->
            val name = r.scanRecord?.deviceName ?: r.device.name.orEmpty()
            // Twelve characters, second one B: the models that share this bike's checksum.
            if (name.length == 12 && name[0] == 'S' && name[1] == 'B') {
                found[r.device.address] = FoundCluster(r.device.address, name, r.rssi)
                onFound(found.values.sortedByDescending { it.rssi })
            }
            null as Unit?
        }
    }

    private sealed interface Event {
        data object Connected : Event
        data class Services(val ok: Boolean) : Event
        data class Mtu(val mtu: Int) : Event
        data class Descriptor(val ok: Boolean) : Event
        data class Written(val ok: Boolean) : Event
    }

    private inner class Session : BluetoothGattCallback() {
        @Volatile var gatt: BluetoothGatt? = null
        var writer: BluetoothGattCharacteristic? = null
        val events = Channel<Event>(Channel.UNLIMITED)
        val closed = CompletableDeferred<String>()
        val firstFrame = CompletableDeferred<Unit>()
        @Volatile var lastFrameAt = 0L
        private val lock = Mutex()

        fun open(d: BluetoothDevice) {
            gatt = d.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE) ?: error("connectGatt returned nothing")
        }

        suspend inline fun <reified T : Event> await(ms: Long): T = withTimeoutOrNull(ms) {
            var e = events.receive()
            while (e !is T) e = events.receive()
            e
        } ?: error("no answer to ${T::class.java.simpleName}")

        suspend fun enableNotifications(c: BluetoothGattCharacteristic) = lock.withLock {
            val g = gatt ?: error("closed")
            check(g.setCharacteristicNotification(c, true)) { "notifications refused" }
            val d = c.getDescriptor(CCCD) ?: error("no notification switch")
            start { g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
            check(await<Event.Descriptor>(5_000).ok) { "notifications not enabled" }
        }

        suspend fun write(frame: ByteArray): Boolean = lock.withLock {
            val g = gatt ?: return false
            val c = writer ?: return false
            try {
                start { g.writeCharacteristic(c, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) }
                await<Event.Written>(3_000).ok
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A lost answer would be mistaken for the next write's, so start over on a new link.
                closed.complete("write failed: ${e.message}")
                false
            }
        }

        /** Android reports "busy" for a moment after the previous operation; that isn't a failure. */
        private suspend fun start(op: () -> Int) = withTimeout(2_500) {
            while (true) {
                val code = op()
                if (code == BluetoothStatusCodes.SUCCESS) break
                check(code == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY) { "operation refused ($code)" }
                delay(40)
            }
        }

        fun close() {
            val g = gatt ?: return
            gatt = null
            closed.complete("closed")
            events.close()
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                events.trySend(Event.Connected)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                closed.complete("status $status")
                events.close(IllegalStateException("disconnected (status $status)"))
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.trySend(Event.Services(status == BluetoothGatt.GATT_SUCCESS)) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { events.trySend(Event.Mtu(mtu)) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { events.trySend(Event.Descriptor(status == BluetoothGatt.GATT_SUCCESS)) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { events.trySend(Event.Written(status == BluetoothGatt.GATT_SUCCESS)) }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val t = Telemetry.parse(value) ?: return
            lastFrameAt = SystemClock.elapsedRealtime()
            // A late callback from an old link must not overwrite the current one.
            if (session === this) _telemetry.value = t
            firstFrame.complete(Unit)
        }
    }

    private companion object {
        val SERVICE: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val WRITE: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val NOTIFY: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
