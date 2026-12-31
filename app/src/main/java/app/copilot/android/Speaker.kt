package app.copilot.android

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.copilot.R
import app.copilot.core.Engine
import java.util.Locale

/** Lines recorded with a natural voice and kept in the app. Anything with a name or number in it uses the phone's own voice. */
val CLIPS = mapOf(
    Engine.SAY_SIDE_LANES to R.raw.side_lanes,
    Engine.SAY_SLOW_DOWN to R.raw.slow_down,
    "Bump ahead." to R.raw.bump,
    "It's done, bro!" to R.raw.done,
    "Rerouting." to R.raw.rerouting,
    "New route." to R.raw.new_route,
    "GPS signal lost." to R.raw.gps_lost,
)

/** Speaks short lines, lowering music for a moment. The speech engine is only loaded when needed. */
class Speaker(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
    private var tts: TextToSpeech? = null
    private var ready = false
    private val waiting = ArrayList<String>()
    private var count = 0

    private fun headset() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
    }

    @Synchronized fun say(text: String, mode: VoiceMode) {
        if (mode == VoiceMode.OFF || mode == VoiceMode.HEADSET && !headset()) return
        if (tts == null) {
            tts = TextToSpeech(context) { status -> onReady(status) }
        }
        if (ready) speak(text) else { waiting += text; while (waiting.size > 3) waiting.removeAt(0) }
    }

    @Synchronized private fun onReady(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) { tts = null; waiting.clear(); return }
        if (t.setLanguage(Locale.forLanguageTag("en-IN")) < 0) t.setLanguage(Locale.ENGLISH)
        t.setAudioAttributes(attributes)
        CLIPS.forEach { (line, clip) -> t.addSpeech(line, context.packageName, clip) }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = finished(id)
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = finished(id)
            override fun onError(id: String?, code: Int) = finished(id)
        })
        ready = true
        waiting.forEach(::speak)
        waiting.clear()
    }

    private fun speak(text: String) {
        audio.requestAudioFocus(focus)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, Bundle.EMPTY, "${++count}")
    }

    @Synchronized private fun finished(id: String?) { if (id == "$count") audio.abandonAudioFocusRequest(focus) }

    @Synchronized fun release() {
        tts?.shutdown()
        tts = null
        ready = false
        waiting.clear()
        audio.abandonAudioFocusRequest(focus)
    }
}
