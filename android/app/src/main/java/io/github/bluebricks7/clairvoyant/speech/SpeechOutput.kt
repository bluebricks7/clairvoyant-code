package io.github.bluebricks7.clairvoyant.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Speaks replies: either the ElevenLabs MP3 made on your computer, or the phone's own
 * text-to-speech. Callbacks run on the main thread.
 */
class SpeechOutput(private val context: Context) {
  private val main = Handler(Looper.getMainLooper())
  private val audioManager = context.getSystemService(AudioManager::class.java)
  private val attributes =
      AudioAttributes.Builder()
          // Media, not Assistant: some phones give Assistant sound its own (often silent) volume.
          .setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
  private val focusRequest =
      AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
          .setAudioAttributes(attributes)
          .setOnAudioFocusChangeListener { }
          .build()

  private val _speaking = MutableStateFlow(false)
  val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

  /** Called on the main thread when a reply could not be heard, with the reason. */
  var onProblem: ((String) -> Unit)? = null

  private var tts: TextToSpeech? = null
  private var ttsReady = false
  private var ttsInitDone = false
  private val pending = ArrayDeque<() -> Unit>()
  private var player: MediaPlayer? = null
  private var onDone: (() -> Unit)? = null
  private var utteranceSeq = 0
  private var rate = 1.0f
  private var languageTag = ""
  private var voiceName = ""
  private var speakingText = ""
  private var retriedOffline = false

  /** What the settings screen shows, such as "Voice 1 of 8 · natural, online". */
  private val _voiceLabel = MutableStateFlow("")
  val voiceLabel: StateFlow<String> = _voiceLabel.asStateFlow()

  init {
    tts =
        // Google's voices sound the most natural. Android uses the phone's own engine if it is missing.
        TextToSpeech(context.applicationContext, { status ->
          main.post {
            ttsInitDone = true
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
              tts?.setAudioAttributes(attributes)
              applyVoiceSettings()
            } else {
              Log.w(TAG, "Text-to-speech failed to initialise ($status)")
            }
            while (pending.isNotEmpty()) pending.removeFirst().invoke()
          }
        }, GOOGLE_ENGINE)
    tts?.setOnUtteranceProgressListener(
        object : UtteranceProgressListener() {
          override fun onStart(utteranceId: String?) {}

          override fun onDone(utteranceId: String?) {
            if (utteranceId?.endsWith(":last") == true) main.post { finish() }
          }

          @Deprecated("Deprecated in Java")
          override fun onError(utteranceId: String?) {
            onError(utteranceId, -1)
          }

          override fun onError(utteranceId: String?, errorCode: Int) {
            main.post {
              if (_speaking.value && !retriedOffline && tts?.voice?.isNetworkConnectionRequired == true) {
                // Online voices need signal. Say it again with the best voice stored on the phone.
                retriedOffline = true
                voices().firstOrNull { !it.isNetworkConnectionRequired }?.let {
                  tts?.voice = it
                  utter(speakingText)
                  return@post
                }
              }
              onProblem?.invoke("The phone's voice failed (error $errorCode). Check Text-to-speech in your phone's settings.")
              finish()
            }
          }
        },
    )
  }

  fun configure(speechRate: Float, language: String, voice: String) {
    val newRate = speechRate.coerceIn(0.5f, 2.0f)
    if (newRate == rate && language == languageTag && voice == voiceName) return
    rate = newRate
    languageTag = language
    voiceName = voice
    if (ttsReady) applyVoiceSettings()
  }

  private fun locale(): Locale = if (languageTag.isBlank()) Locale.getDefault() else Locale.forLanguageTag(languageTag)

  /**
   * Voices for the language. Ones that work on the phone come first, so replies are not sent to an
   * online speech service unless the user picks such a voice; then the most natural.
   */
  private fun voices(): List<Voice> {
    val want = locale()
    val all =
        runCatching { tts?.voices?.toList() }.getOrNull().orEmpty().filter {
          it.locale.language == want.language && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }
    val sameCountry = all.filter { want.country.isBlank() || it.locale.country == want.country }
    return sameCountry.ifEmpty { all }.sortedWith(compareBy<Voice> { it.isNetworkConnectionRequired }.thenByDescending { it.quality }.thenBy { it.name })
  }

  /** The voice after the current one, to try them in turn. Null when there is no choice. */
  fun nextVoice(): String? {
    val list = voices()
    if (list.size < 2) return null
    return list[(list.indexOfFirst { it.name == tts?.voice?.name } + 1) % list.size].name
  }

  private fun applyVoiceSettings() {
    val engine = tts ?: return
    engine.setSpeechRate(rate)
    val result = engine.setLanguage(locale())
    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
      engine.setLanguage(Locale.US)
    }
    val list = voices()
    (list.firstOrNull { it.name == voiceName } ?: list.firstOrNull())?.let { engine.voice = it }
    val index = list.indexOfFirst { it.name == engine.voice?.name }
    _voiceLabel.value =
        if (index < 0) "Phone's default voice"
        else "Voice ${index + 1} of ${list.size} · ${if (list[index].isNetworkConnectionRequired) "online" else "works offline"}"
  }

  /** Speaks text with the phone's voice. [done] is called once when finished or stopped. */
  fun speak(text: String, done: () -> Unit) {
    stop(notify = false)
    val clean = TextCleaner.forSpeech(text)
    if (clean.isBlank()) return done()
    onDone = done
    _speaking.value = true
    requestFocus()
    if (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
      onProblem?.invoke("Media volume is at zero. Turn it up to hear Claude.")
    }
    val run = {
      val engine = tts
      if (!ttsReady || engine == null) {
        onProblem?.invoke("The phone has no working voice. Check Text-to-speech in your phone's settings.")
        finish()
      } else {
        if (retriedOffline) applyVoiceSettings() // back to the chosen voice after an offline reply
        retriedOffline = false
        speakingText = clean
        utter(clean)
      }
    }
    if (!ttsInitDone && pending.size < 5) pending.addLast(run) else run()
  }

  private fun utter(clean: String) {
    val engine = tts ?: return finish()
    val chunks = TextCleaner.chunks(clean, TextToSpeech.getMaxSpeechInputLength() - 50)
    val batch = ++utteranceSeq
    chunks.forEachIndexed { i, chunk ->
      val id = if (i == chunks.lastIndex) "u$batch:last" else "u$batch:$i"
      val result = engine.speak(chunk, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
      if (result != TextToSpeech.SUCCESS && i == chunks.lastIndex) {
        onProblem?.invoke("The phone's voice did not start. Check Text-to-speech in your phone's settings.")
        finish()
      }
    }
  }

  /** Plays an MP3 from the computer (ElevenLabs). [done] gets false if playback failed. */
  fun playUrl(url: String, done: (Boolean) -> Unit) {
    stop(notify = false)
    var finished = false
    val complete = { ok: Boolean ->
      if (!finished) {
        finished = true
        releasePlayer()
        abandonFocus()
        _speaking.value = false
        onDone = null
        done(ok)
      }
    }
    onDone = { complete(true) }
    _speaking.value = true
    requestFocus()
    try {
      player =
          MediaPlayer().apply {
            setAudioAttributes(attributes)
            setDataSource(url)
            setOnPreparedListener { it.start() }
            setOnCompletionListener { main.post { complete(true) } }
            setOnErrorListener { _, what, extra ->
              Log.w(TAG, "MediaPlayer error $what/$extra for $url")
              main.post { complete(false) }
              true
            }
            prepareAsync()
          }
    } catch (e: Exception) {
      Log.w(TAG, "Could not play $url", e)
      complete(false)
    }
  }

  /** Stops whatever is playing. With [notify] the pending [speak]/[playUrl] callback still fires. */
  fun stop(notify: Boolean = true) {
    val wasSpeaking = _speaking.value
    if (!notify) onDone = null
    tts?.stop()
    releasePlayer()
    if (wasSpeaking) finish()
  }

  fun shutdown() {
    stop()
    tts?.shutdown()
    tts = null
  }

  private fun finish() {
    _speaking.value = false
    abandonFocus()
    val callback = onDone
    onDone = null
    callback?.invoke()
  }

  private fun releasePlayer() {
    player?.let {
      runCatching { it.stop() }
      it.release()
    }
    player = null
  }

  private fun requestFocus() {
    runCatching { audioManager?.requestAudioFocus(focusRequest) }
  }

  private fun abandonFocus() {
    runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
  }

  companion object {
    private const val TAG = "SpeechOutput"
    private const val GOOGLE_ENGINE = "com.google.android.tts"
  }
}

/** Turns chat-style text into something that sounds right when read aloud. */
object TextCleaner {
  fun forSpeech(text: String): String =
      text
          .replace(Regex("```[\\s\\S]*?```"), " (code omitted) ")
          .replace(Regex("`([^`]+)`"), "$1")
          .replace(Regex("!\\[([^\\]]*)]\\([^)]*\\)"), "$1")
          .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
          .replace(Regex("https?://\\S+"), "a link")
          .replace(Regex("(?m)^#{1,6}\\s+"), "")
          .replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
          .replace(Regex("(\\*\\*|__)(.*?)\\1"), "$2")
          .replace(Regex("[*_|>]"), " ")
          .replace(Regex("\\s+"), " ")
          .trim()

  /** Splits long text at sentence ends so each piece fits the TTS engine limit. */
  fun chunks(text: String, max: Int): List<String> {
    if (text.length <= max) return listOf(text)
    val out = mutableListOf<String>()
    var current = StringBuilder()
    for (sentence in text.split(Regex("(?<=[.!?])\\s+"))) {
      if (current.length + sentence.length + 1 > max && current.isNotEmpty()) {
        out += current.toString()
        current = StringBuilder()
      }
      if (sentence.length > max) {
        sentence.chunked(max).forEach { out += it }
      } else {
        if (current.isNotEmpty()) current.append(' ')
        current.append(sentence)
      }
    }
    if (current.isNotEmpty()) out += current.toString()
    return out
  }
}
