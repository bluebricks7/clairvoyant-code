package io.github.bluebricks7.clairvoyant.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wraps Android's SpeechRecognizer (the same on-device/Google engine the keyboard uses).
 * Must be used from the main thread.
 */
class SpeechInput(private val context: Context) {
  sealed interface Event {
    data object Ready : Event

    data class Partial(val text: String) : Event

    data class Final(val text: String) : Event

    /** Nothing was said (timeout or no match). */
    data object Silence : Event

    data class Failed(val code: Int, val message: String) : Event
  }

  var onSpeech: ((Event) -> Unit)? = null

  private val _listening = MutableStateFlow(false)
  val listening: StateFlow<Boolean> = _listening.asStateFlow()

  private val _level = MutableStateFlow(0f)
  /** Microphone level 0..1 for the UI. */
  val level: StateFlow<Float> = _level.asStateFlow()

  private var recognizer: SpeechRecognizer? = null
  private var lastPartial = ""

  val isAvailable: Boolean
    get() = SpeechRecognizer.isRecognitionAvailable(context)

  fun start(languageTag: String, preferOffline: Boolean = false) {
    if (!isAvailable) {
      onSpeech?.invoke(Event.Failed(-1, "No speech recognizer on this phone. Install or enable the Google app."))
      return
    }
    cancel()
    val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
    r.setRecognitionListener(listener)
    val intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
          putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
          putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
          putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
          putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
          putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
          if (languageTag.isNotBlank()) putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
          if (preferOffline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
    lastPartial = ""
    try {
      r.startListening(intent)
      _listening.value = true
    } catch (e: Exception) {
      Log.w(TAG, "startListening failed", e)
      destroy()
      onSpeech?.invoke(Event.Failed(-2, e.message ?: "Could not start listening"))
    }
  }

  /** Stops recording; the final result still arrives. */
  fun stop() {
    if (_listening.value) recognizer?.stopListening()
  }

  /** Stops without a result. */
  fun cancel() {
    if (_listening.value) {
      recognizer?.cancel()
      _listening.value = false
      _level.value = 0f
    }
  }

  fun destroy() {
    runCatching { recognizer?.destroy() }
    recognizer = null
    _listening.value = false
    _level.value = 0f
  }

  private val listener =
      object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
          onSpeech?.invoke(Event.Ready)
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
          // Roughly -2..10 dB in practice.
          _level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
          _level.value = 0f
        }

        override fun onError(error: Int) {
          _listening.value = false
          _level.value = 0f
          when (error) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
              if (lastPartial.isNotBlank()) onSpeech?.invoke(Event.Final(lastPartial)) else onSpeech?.invoke(Event.Silence)
            }
            else -> {
              // A busy or broken recognizer is safest to rebuild.
              destroy()
              onSpeech?.invoke(Event.Failed(error, describe(error)))
            }
          }
        }

        override fun onResults(results: Bundle?) {
          _listening.value = false
          _level.value = 0f
          val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
          val finalText = text.ifEmpty { lastPartial }
          if (finalText.isBlank()) onSpeech?.invoke(Event.Silence) else onSpeech?.invoke(Event.Final(finalText))
        }

        override fun onPartialResults(partialResults: Bundle?) {
          val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
          if (text.isNotEmpty()) {
            lastPartial = text
            onSpeech?.invoke(Event.Partial(text))
          }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
      }

  private fun describe(error: Int): String =
      when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Microphone problem"
        SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer was interrupted"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is missing"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs the internet (or download offline speech in Google settings)"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy"
        SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error"
        else -> "Speech recognition error $error"
      }

  companion object {
    private const val TAG = "SpeechInput"
  }
}
