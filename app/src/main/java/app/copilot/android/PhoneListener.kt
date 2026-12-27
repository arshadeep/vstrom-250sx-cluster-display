package app.copilot.android

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.copilot.core.Arrows
import app.copilot.core.MapsFields
import java.io.File

/** Reads Google Maps' directions, who is calling or messaging, and which song is playing. Message contents are never read. */
class PhoneListener : NotificationListenerService() {
    private var mapsKey: String? = null
    private var callKey: String? = null

    private val music by lazy { Music(this) { title, artist -> copilot.onSong(title, artist) } }

    override fun onListenerDisconnected() { music.stop() }
    override fun onDestroy() { music.stop(); super.onDestroy() }

    override fun onListenerConnected() {
        music.start()
        mapsKey = null
        val all = runCatching { activeNotifications }.getOrNull() ?: return
        all.filter { it.packageName == MAPS }.forEach(::maps)
        // Maps may have finished while this app wasn't running.
        if (mapsKey == null) copilot.onMapsEnded()
    }

    override fun onNotificationPosted(n: StatusBarNotification) {
        if (n.packageName == packageName) return
        if (n.packageName == MAPS) return maps(n)
        val who = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (who.isEmpty()) return
        when (n.notification.category) {
            Notification.CATEGORY_CALL -> if (n.key != callKey) { callKey = n.key; copilot.onCall(who) }
            Notification.CATEGORY_MESSAGE -> if (!n.isOngoing && n.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) copilot.onMessage(who)
        }
    }

    override fun onNotificationRemoved(n: StatusBarNotification) {
        if (n.key == mapsKey) { mapsKey = null; copilot.onMapsEnded() }
        if (n.key == callKey) { callKey = null; copilot.onCallEnded() }
    }

    private fun maps(n: StatusBarNotification) {
        if (n.notification.category != Notification.CATEGORY_NAVIGATION && !n.isOngoing) return
        val x = n.notification.extras
        fun text(key: String) = x.getCharSequence(key)?.toString()
        val fields = MapsFields(text(Notification.EXTRA_TITLE), text(Notification.EXTRA_TEXT), text(Notification.EXTRA_SUB_TEXT), text(Notification.EXTRA_BIG_TEXT), iconKey(n.notification), progressLeft(x))
        if (app.copilot.core.MapsParser.parse(fields, java.time.LocalTime.now(), copilot.store.settings.value.learned) == null) return
        keepRaw(x, fields, mapsKey == null)
        mapsKey = n.key
        copilot.onMaps(fields)
    }

    /** Maps 26.50 counts its progress bar in metres: total trip and distance done. */
    private fun progressLeft(x: android.os.Bundle): Double? {
        val total = x.getInt(Notification.EXTRA_PROGRESS_MAX)
        val done = x.getInt(Notification.EXTRA_PROGRESS)
        val metres = x.getString("android.template").orEmpty().endsWith("ProgressStyle") && !x.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        return if (metres && total > 0 && done in 0..total) (total - done).toDouble() else null
    }

    private var lastRaw = ""

    /** What Maps sent on the last two trips, without repeats, kept only on this phone, because its layout changes between versions. */
    private fun keepRaw(x: android.os.Bundle, m: MapsFields, newTrip: Boolean) {
        runCatching {
            val f = File(filesDir, "maps-raw.txt")
            if (newTrip) { f.renameTo(File(filesDir, "maps-raw-old.txt")); lastRaw = "" }
            if (f.length() > 1_000_000) return
            val line = listOf(m.title, m.text, m.subText, m.bigText, m.progressLeft, m.iconKey).joinToString(" | ")
            if (line == lastRaw) return
            val first = lastRaw.isEmpty()
            lastRaw = line
            f.appendText("${java.time.LocalTime.now()} $line\n")
            // The first message in full, because the layout is what changes.
            if (!first) return
            @Suppress("DEPRECATION")
            f.appendText("${java.time.LocalTime.now()} " + x.keySet().sorted().mapNotNull { k -> x.get(k)?.let { v -> if (v is android.os.Parcelable && v !is android.os.Bundle || "ppInfo" in k) null else "$k=${if (v is Array<*>) v.joinToString() else v}" } }.joinToString(" ; ") + "\n")
        }
    }

    /** A small fingerprint of the arrow picture. New ones are kept so the rider can name them later. */
    private fun iconKey(n: Notification): String? = runCatching {
        val d = n.getLargeIcon()?.loadDrawable(this) ?: return null
        val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 96, 96)
        d.draw(Canvas(b))
        val px = IntArray(96 * 96).also { b.getPixels(it, 0, 96, 0, 0, 96, 96) }
        val opaque = px.all { Color.alpha(it) > 200 }
        val low = if (opaque) px.minOf { Color.luminance(it) } else 0f
        val range = if (opaque) (px.maxOf { Color.luminance(it) } - low).coerceAtLeast(0.01f) else 1f
        val key = Arrows.key(IntArray(px.size) { if (opaque) ((Color.luminance(px[it]) - low) / range * 255).toInt() else Color.alpha(px[it]) }) ?: return null
        val file = File(copilot.store.icons, "$key.png")
        if (!file.exists() && (copilot.store.icons.list()?.size ?: 0) < 60) file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        key
    }.getOrNull()

    private companion object { const val MAPS = "com.google.android.apps.maps" }
}
