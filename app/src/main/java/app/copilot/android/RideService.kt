package app.copilot.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import app.copilot.R
import app.copilot.ui.AskActivity
import app.copilot.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps the app running with the screen off. All the work is in [Copilot]. */
class RideService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Riding", NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            combine(copilot.link.state, copilot.live) { l, s ->
                l.label to when (s.source) { Source.GOOGLE_MAPS -> "Following Google Maps"; Source.BUILT_IN -> "Following your route"; Source.DEMO -> "Demo ride"; Source.NONE -> "Warnings are on. Start Google Maps for directions" }
            }.distinctUntilChanged().collect { (a, b) -> getSystemService(NotificationManager::class.java).notify(ID, build(a, b)) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { copilot.disconnect(); return START_NOT_STICKY }
        val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val n = build(copilot.link.state.value.label, "Starting")
        // Android refuses location when the bike, not the rider, woke the app. Arrows still work without it.
        val location = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            runCatching { startForeground(ID, n, device or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) }.isSuccess
        if (!location && runCatching { startForeground(ID, n, device) }.isFailure) { stopSelf(); return START_NOT_STICKY }
        copilot.onServiceStarted(location)
        return START_STICKY
    }

    private fun build(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RideService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val ask = PendingIntent.getActivity(this, 2, Intent(this, AskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_bike).setContentTitle(title).setContentText(text).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Ask", ask).build()).addAction(Notification.Action.Builder(null, "Disconnect", stop).build()).build()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "ride"
        private const val ID = 1
        private const val STOP = "stop"

        fun start(c: Context) {
            // Refused from the background unless battery use is set to unrestricted; opening the app also works.
            runCatching { c.startForegroundService(Intent(c, RideService::class.java)) }.onFailure { c.copilot.link.log("Android blocked a background start: ${it.javaClass.simpleName}") }
        }

        fun stop(c: Context) { c.stopService(Intent(c, RideService::class.java)) }
    }
}
