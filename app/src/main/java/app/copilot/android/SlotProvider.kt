package app.copilot.android

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock

/**
 * Lets another app ask for a short cluster message:
 * `contentResolver.call(Uri.parse("content://app.copilot.vstrom.slots"), "show", "RAIN BY 7PM", null)`.
 * Nothing appears until the rider allows that app in Settings.
 */
class SlotProvider : ContentProvider() {
    private val last = HashMap<String, Long>()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val from = callingPackage ?: return answer("unknown caller")
        val c = context?.copilot ?: return answer("not ready")
        if (method != "show" || arg.isNullOrBlank()) return answer("use show with some text")
        val known = c.store.settings.value.slotApps
        if (from !in known) {
            if (known.size < 30) c.store.edit { it.copy(slotApps = it.slotApps + (from to false)) }
            return answer("waiting for the rider to allow this app")
        }
        if (known[from] != true) return answer("not allowed")
        val now = SystemClock.elapsedRealtime()
        synchronized(last) {
            if (last[from]?.let { now - it < 30_000 } == true) return answer("too soon")
            last[from] = now
        }
        c.onAppText(arg.take(20))
        return answer("queued")
    }

    private fun answer(s: String) = Bundle().apply { putString("result", s) }
    override fun onCreate() = true
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
