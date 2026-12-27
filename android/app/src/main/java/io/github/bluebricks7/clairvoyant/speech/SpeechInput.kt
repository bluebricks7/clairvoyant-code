package io.github.bluebricks7.clairvoyant.speech

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

    /** The recognizer heard the start of speech (before any words are recognized). */
    data object Started : Event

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

  private val audio = context.getSystemService(AudioManager::class.java)
  private val main = Handler(Looper.getMainLooper())
  /** Streams this class muted to hide the start beep; only these get unmuted. */
  private val mutedByUs = mutableSetOf<Int>()
  private val unmuteRunnable = Runnable { unmuteStartSound() }

  val isAvailable: Boolean
    get() = SpeechRecognizer.isRecognitionAvailable(context)

  /**
   * [muteStartSound] hides the recognizer's start beep. Android has no switch for it, so the
   * streams the beep may play on are muted briefly and restored once the mic is ready.
   */
  fun start(languageTag: String, preferOffline: Boolean = false, muteStartSound: Boolean = false) {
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
          // Many recognizers ignore these; SessionController also joins pieces split on a pause.
          putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
          putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
          if (languageTag.isNotBlank()) putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
          if (preferOffline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
    lastPartial = ""
    if (muteStartSound) muteStartSound()
    try {
      r.startListening(intent)
      _listening.value = true
    } catch (e: Exception) {
      Log.w(TAG, "startListening failed", e)
      unmuteStartSound()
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
    unmuteStartSound()
    if (_listening.value) {
      recognizer?.cancel()
      _listening.value = false
      _level.value = 0f
    }
  }

  fun destroy() {
    unmuteStartSound()
    runCatching { recognizer?.destroy() }
    recognizer = null
    _listening.value = false
    _level.value = 0f
  }

  private val listener =
      object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
          // The beep plays around now; give it a moment to finish before restoring sound.
          if (mutedByUs.isNotEmpty()) {
            main.removeCallbacks(unmuteRunnable)
            main.postDelayed(unmuteRunnable, UNMUTE_AFTER_READY_MS)
          }
          onSpeech?.invoke(Event.Ready)
        }

        override fun onBeginningOfSpeech() {
          onSpeech?.invoke(Event.Started)
        }

        override fun onRmsChanged(rmsdB: Float) {
          // Roughly -2..10 dB in practice.
          _level.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
          _level.value = 0f
        }

        override fun onError(error: Int) {
          unmuteStartSound()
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
          unmuteStartSound()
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

  private fun muteStartSound() {
    val am = audio ?: return
    for (stream in BEEP_STREAMS) {
      if (stream in mutedByUs) continue
      // Leave streams the user muted alone; Do Not Disturb can refuse some streams.
      if (am.isStreamMute(stream)) continue
      runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0) }
          .onSuccess { mutedByUs += stream }
          .onFailure { Log.w(TAG, "could not mute stream $stream", it) }
    }
    // Never leave sound off, even if the recognizer never reports back.
    main.removeCallbacks(unmuteRunnable)
    main.postDelayed(unmuteRunnable, UNMUTE_FAILSAFE_MS)
  }

  private fun unmuteStartSound() {
    main.removeCallbacks(unmuteRunnable)
    val am = audio ?: run { mutedByUs.clear(); return }
    for (stream in mutedByUs) {
      runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
    }
    mutedByUs.clear()
  }

  companion object {
    private const val TAG = "SpeechInput"
    /**
     * Recognizers play their start sound on one of these, depending on phone and app version.
     * With a Bluetooth mic (glasses) the phone is in call mode, so the beep goes out on the call
     * stream; phones that refuse to mute it are skipped (see muteStartSound).
     * The notification and system streams are left alone on purpose: on phones they follow the
     * ringer, so muting them can switch the phone to vibrate and make it miss a ring.
     */
    private val BEEP_STREAMS = listOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_VOICE_CALL)
    private const val UNMUTE_AFTER_READY_MS = 400L
    private const val UNMUTE_FAILSAFE_MS = 2_500L
  }
}
