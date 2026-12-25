package io.github.bluebricks7.clairvoyant.session

/** Small, dependency-free text helpers for the voice loop. */
object VoiceCommands {
  enum class Verdict { ALLOW, DENY, UNKNOWN }

  private val YES =
      setOf(
          "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "approve", "approved", "allow", "allowed",
          "go", "do it", "go ahead", "proceed", "confirm", "confirmed", "affirmative", "please do", "fine",
      )
  private val NO =
      setOf(
          "no", "nope", "nah", "deny", "denied", "don't", "do not", "dont", "stop", "cancel", "reject",
          "negative", "never", "hold on", "wait", "abort",
      )

  /** Interprets a spoken answer to "Claude wants to run X — approve?". */
  fun parseVerdict(spoken: String): Verdict {
    val text = normalize(spoken)
    if (text.isEmpty()) return Verdict.UNKNOWN
    val words = text.split(' ')
    // Negations win: "no, don't do it" must not count as yes because it contains "do it".
    if (NO.any { phrase -> containsPhrase(words, phrase) }) return Verdict.DENY
    if (YES.any { phrase -> containsPhrase(words, phrase) }) return Verdict.ALLOW
    return Verdict.UNKNOWN
  }

  private val VISUAL_HINTS =
      listOf(
          "see", "look", "this", "that", "these", "those", "here", "what is", "what's", "whats", "read",
          "identify", "describe", "show", "picture", "photo", "image", "camera", "color", "colour",
          "sign", "label", "screen", "say", "written", "front of", "holding", "wearing", "where", "which",
          "how many", "count", "scan", "check", "inspect", "fix", "broken", "part", "model",
          "remember", "save", "spot", "mistake", "match", "stitch", "pattern", "menu",
      )

  /** For the "Auto" photo setting: does this request probably need the camera? */
  fun probablyVisual(spoken: String): Boolean {
    val text = normalize(spoken)
    val words = text.split(' ')
    return VISUAL_HINTS.any { hint ->
      if (hint.contains(' ')) " $text ".contains(" $hint ")
      else words.any { w -> w == hint || (hint.length >= 4 && w.startsWith(hint)) }
    }
  }

  /** Words that stop hands-free listening, like "stop listening" or "goodbye". */
  fun isStopListening(spoken: String): Boolean {
    val text = normalize(spoken)
    return text in setOf("stop listening", "stop", "goodbye", "good bye", "bye", "that's all", "thats all", "pause listening")
  }

  /** Ends a conversation during a follow-up: "thanks", "no that's it", "I'm done". */
  fun isDone(spoken: String): Boolean {
    val text = normalize(spoken).removeSuffix(" claude").removePrefix("no ").trim()
    return isStopListening(text) ||
        text in setOf("no", "nope", "thanks", "thank you", "ok thanks", "okay thanks", "ok thank you", "okay thank you", "great thanks", "that's it", "thats it", "i'm done", "im done", "never mind", "nevermind")
  }

  /** "mcp__claude_ai_Google_Calendar__list_events" becomes "Google Calendar (list events)". */
  fun toolLabel(name: String): String {
    if (!name.startsWith("mcp__")) return name
    val rest = name.removePrefix("mcp__")
    val app = rest.substringBefore("__").removePrefix("claude_ai_").replace('_', ' ').trim()
    val action = rest.substringAfter("__", "").replace('_', ' ').trim()
    return if (action.isEmpty()) app else "$app ($action)"
  }

  fun normalize(spoken: String): String =
      spoken
          .lowercase()
          .replace('’', '\'')
          .replace(Regex("[^a-z0-9' ]"), " ")
          .replace(Regex("\\s+"), " ")
          .trim()

  private fun containsPhrase(words: List<String>, phrase: String): Boolean {
    val parts = phrase.split(' ')
    if (parts.size == 1) return words.contains(parts[0])
    for (i in 0..words.size - parts.size) {
      if (words.subList(i, i + parts.size) == parts) return true
    }
    return false
  }
}
