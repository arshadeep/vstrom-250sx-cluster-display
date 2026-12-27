package app.copilot.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.copilot.android.copilot

/** Listens for one request, passes it on, then closes. */
class AskActivity : ComponentActivity() {
    private var status by mutableStateOf("Listening…")
    private var recognizer: SpeechRecognizer? = null
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) listen() else status = "Allow the microphone to use this." }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CopilotTheme {
                Page("Ask", ::finish) {
                    Text(status, style = T.head)
                    Group("Try saying") {
                        listOf("Find a fuel stop with food in the next 30 km", "How much fuel is left?", "Mark a pothole", "Next turn", "How far?").forEachIndexed { i, t -> if (i > 0) Line(); Cell(t) }
                    }
                    Primary("Listen again") { listen() }
                }
            }
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { status = "This phone has no speech recognition."; return }
        recognizer?.destroy()
        // Use the helmet's microphone if there is one.
        audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }?.let { audio.setCommunicationDevice(it) }
        status = "Listening…"
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(b: Bundle?) {
                    val said = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    audio.clearCommunicationDevice()
                    if (said.isEmpty()) { status = "I didn’t hear anything."; return }
                    status = "“$said”"
                    copilot.ask(said)
                    window.decorView.postDelayed({ if (!isFinishing) finish() }, 2_500)
                }
                override fun onError(code: Int) { audio.clearCommunicationDevice(); status = "I didn’t catch that." }
                override fun onReadyForSpeech(b: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN"))
        }
    }

    override fun onDestroy() { audio.clearCommunicationDevice(); recognizer?.destroy(); super.onDestroy() }
}
