package app.copilot.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock

/**
 * Lets Android's Bluetooth watch for the bike while none of this app is running. Used while Google Maps
 * is navigating, so the ride service starts only when the bike is really there, not in a car or on foot.
 */
@SuppressLint("MissingPermission") // Checked in scanner().
class BikeWatch(private val app: Context) {
    private var since: Long? = null

    private fun scanner(): BluetoothLeScanner? =
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) null
        else app.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner

    // Mutable because Android adds the scan result to it.
    private fun intent() = PendingIntent.getBroadcast(app, 3, Intent(app, BikeNearReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    /** Safe to call often. Renewed now and then because switching Bluetooth off silently ends it. */
    fun start(address: String) {
        val now = SystemClock.elapsedRealtime()
        if (since?.let { now - it < RENEW_MS } == true) return
        val s = scanner() ?: return
        runCatching {
            s.stopScan(intent())
            val failed = s.startScan(listOf(ScanFilter.Builder().setDeviceAddress(address).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), intent())
            if (failed == 0) since = now
        }
    }

    fun stop() {
        since = null
        runCatching { scanner()?.stopScan(intent()) }
    }

    private companion object { const val RENEW_MS = 3 * 60_000L }
}

class BikeNearReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val found = i.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        if (!found.isNullOrEmpty()) c.copilot.onBikeNear()
    }
}
