package io.github.bluebricks7.clairvoyant.session

/** When hands-free keeps listening through silence and errors. Pure, so it is unit-tested. */
object HandsFreePolicy {
  /** Choices offered in Settings, in minutes; 0 means "until I say stop listening". */
  val IDLE_CHOICES = listOf(1, 5, 15, 0)

  /** Consecutive recognizer errors hands-free retries before it gives up and says so. */
  const val MAX_ERROR_RETRIES = 6

  /**
   * After you stop talking, how long hands-free keeps the mic open for you to carry on before it
   * sends what you said. Speech recognizers end a turn on short pauses, so without this a breath
   * in the middle of a sentence sends half of it.
   */
  const val CONTINUE_WINDOW_MS = 1_200L

  /**
   * True while hands-free should start listening again after a silent attempt.
   * [quietSinceMs] is when the silence began, [nowMs] the current time (same clock).
   */
  fun keepListening(quietSinceMs: Long, nowMs: Long, idleMinutes: Int): Boolean {
    if (idleMinutes <= 0) return true
    return nowMs - quietSinceMs < idleMinutes * 60_000L
  }

  /**
   * True for SpeechRecognizer errors that usually clear up on their own, so hands-free should
   * try again instead of stopping. Samsung phones in particular report "busy" or "client" errors
   * when the recognizer is restarted quickly or the Bluetooth mic is switching.
   * Values are android.speech.SpeechRecognizer.ERROR_* (literal so this stays JVM-testable).
   */
  fun isRetryableError(code: Int): Boolean =
      when (code) {
        1, // ERROR_NETWORK_TIMEOUT
        2, // ERROR_NETWORK
        3, // ERROR_AUDIO
        4, // ERROR_SERVER
        5, // ERROR_CLIENT
        8, // ERROR_RECOGNIZER_BUSY
        10, // ERROR_TOO_MANY_REQUESTS
        11, // ERROR_SERVER_DISCONNECTED
        -2, // our own "could not start listening"
        -> true
        else -> false // permissions, language unavailable, no recognizer…
      }

  /** Back-off before retry number [attempt] (0-based): 0.5 s, 1 s, 2 s, 4 s, then 8 s. */
  fun retryDelayMs(attempt: Int): Long = 500L shl attempt.coerceIn(0, 4)

  /** Joins pieces of one utterance that the recognizer split on a pause. */
  fun join(pending: String, next: String): String =
      when {
        pending.isBlank() -> next.trim()
        next.isBlank() -> pending.trim()
        else -> pending.trim() + " " + next.trim()
      }

  fun describe(idleMinutes: Int): String =
      when {
        idleMinutes <= 0 -> "Until I say stop"
        idleMinutes == 1 -> "1 minute"
        else -> "$idleMinutes minutes"
      }
}
