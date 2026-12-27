package dev.plumb.app.platform.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** What the microphone side can do right now. */
enum class VoiceStatus(val label: String) {
    CHECKING("Checking voice…"),
    READY("Talk"),
    LISTENING("Listening…"),
    /** The OS has no speech recognition service (the PICO emulator has none). */
    UNAVAILABLE("Voice not available on this device"),
}

/**
 * Thin wrapper over the platform speech services: recognition in, text-to-speech out. Everything
 * the assistant understands arrives as plain text, so the app works the same with buttons when
 * neither service exists. Not verified on a headset: the emulator offers no recognition service
 * and no TTS engine. Audio is handled by whichever service the OS provides; Plumb itself sends
 * nothing over the network.
 *
 * Create and use on the main thread.
 */
class AndroidVoice(private val context: Context) : AutoCloseable {
    private val _status = MutableStateFlow(VoiceStatus.CHECKING)
    val status: StateFlow<VoiceStatus> = _status.asStateFlow()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val _notice = MutableStateFlow<String?>(null)
    /** Why the last attempt to talk didn't work, for the card; null when fine. */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    init {
        val canListen = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
        _status.value = if (canListen) VoiceStatus.READY else VoiceStatus.UNAVAILABLE
        tts = runCatching {
            TextToSpeech(context) { code ->
                ttsReady = code == TextToSpeech.SUCCESS
                // The commands are English only, so recognise and speak English whatever the system language.
                if (ttsReady) tts?.language = Locale.US
                Log.i(TAG, "voice: recognition=$canListen tts=$ttsReady")
            }
        }.getOrNull()
    }

    /** Starts one utterance; [onText] gets the best transcript. Needs RECORD_AUDIO granted. */
    fun listen(onText: (String) -> Unit) {
        if (_status.value != VoiceStatus.READY) return
        tts?.stop()
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                _status.value = VoiceStatus.READY
                _notice.value = null
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onText)
            }
            override fun onError(error: Int) {
                Log.w(TAG, "voice: recognition error $error")
                _status.value = VoiceStatus.READY
                _notice.value = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't hear anything I know. Try again, or type."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> MIC_OFF
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "The speech service needs a network connection. Type or tap instead."
                    else -> "Speech recognition failed (error $error). Type or tap instead."
                }
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        _status.value = VoiceStatus.LISTENING
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1),
        )
    }

    fun stopListening() {
        recognizer?.stopListening()
        if (_status.value == VoiceStatus.LISTENING) _status.value = VoiceStatus.READY
    }

    /**
     * Reads [text] aloud when a TTS engine exists; silently does nothing otherwise. Skipped while
     * listening, so the microphone never hears the app's own replies (which contain commands).
     */
    fun speak(text: String) {
        if (ttsReady && _status.value != VoiceStatus.LISTENING) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "plumb-assistant")
    }

    /** The user refused the microphone. */
    fun micDenied() { _notice.value = MIC_OFF }

    /** App going to the background: stop listening and talking. */
    fun pause() {
        stopListening()
        tts?.stop()
    }

    override fun close() {
        recognizer?.destroy(); recognizer = null
        tts?.shutdown(); tts = null
    }

    private companion object {
        const val TAG = "Plumb"
        const val MIC_OFF = "The microphone permission is off. Type or tap instead, or allow it in Settings."
    }
}
