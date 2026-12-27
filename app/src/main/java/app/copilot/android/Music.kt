package app.copilot.android

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper

/** Notices which song is playing in any music app. Android allows this to apps that may read notifications. */
class Music(private val context: Context, private val onSong: (title: String, artist: String) -> Unit) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var players = emptyList<MediaController>()
    private var last = ""

    private val changed = object : MediaController.Callback() {
        override fun onMetadataChanged(m: MediaMetadata?) = soon()
        override fun onPlaybackStateChanged(s: PlaybackState?) = soon()
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { follow(it.orEmpty()) }
    private val check = Runnable { check() }

    fun start() = runCatching {
        stop()
        val me = ComponentName(context, PhoneListener::class.java)
        manager.addOnActiveSessionsChangedListener(sessions, me, main)
        follow(manager.getActiveSessions(me))
    }

    fun stop() {
        manager.removeOnActiveSessionsChangedListener(sessions)
        main.removeCallbacks(check)
        follow(emptyList())
    }

    private fun follow(now: List<MediaController>) {
        players.forEach { it.unregisterCallback(changed) }
        players = now
        players.forEach { it.registerCallback(changed, main) }
        if (now.isNotEmpty()) soon()
    }

    /** Players send a new song in pieces, so wait until they are done. */
    private fun soon() { main.removeCallbacks(check); main.postDelayed(check, 1_000) }

    private fun check() {
        val m = players.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }?.metadata ?: return
        val title = (m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)).orEmpty()
        val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        // Pausing and carrying on is not a new song.
        if (title.isBlank() || "$title|$artist" == last) return
        last = "$title|$artist"
        onSong(title, artist)
    }
}
