package io.github.bluebricks7.clairvoyant.session

/** When hands-free keeps listening through silence. Pure, so it is unit-tested. */
object HandsFreePolicy {
  /** Choices offered in Settings, in minutes; 0 means "until I say stop listening". */
  val IDLE_CHOICES = listOf(1, 5, 15, 0)

  /**
   * True while hands-free should start listening again after a silent attempt.
   * [quietSinceMs] is when the silence began, [nowMs] the current time (same clock).
   */
  fun keepListening(quietSinceMs: Long, nowMs: Long, idleMinutes: Int): Boolean {
    if (idleMinutes <= 0) return true
    return nowMs - quietSinceMs < idleMinutes * 60_000L
  }

  fun describe(idleMinutes: Int): String =
      when {
        idleMinutes <= 0 -> "Until I say stop"
        idleMinutes == 1 -> "1 minute"
        else -> "$idleMinutes minutes"
      }
}
