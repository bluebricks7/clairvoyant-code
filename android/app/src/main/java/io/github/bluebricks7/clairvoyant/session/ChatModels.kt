package io.github.bluebricks7.clairvoyant.session

import android.graphics.Bitmap
import io.github.bluebricks7.clairvoyant.net.FileAttachment

enum class Phase { IDLE, LISTENING, SENDING, THINKING, SPEAKING }

sealed interface ChatItem {
  val key: String

  data class User(
      override val key: String,
      val text: String,
      val thumbnail: Bitmap?,
      val source: String,
      val delivered: Boolean? = null,
      val error: String? = null,
  ) : ChatItem

  data class Assistant(
      override val key: String,
      val text: String,
      val files: List<FileAttachment> = emptyList(),
  ) : ChatItem

  data class Notice(override val key: String, val text: String) : ChatItem

  data class System(override val key: String, val text: String, val isError: Boolean = false) : ChatItem
}

data class PermissionPrompt(
    val requestId: String,
    val toolName: String,
    val description: String,
    val inputPreview: String,
)

data class UiState(
    val phase: Phase = Phase.IDLE,
    val partialSpeech: String = "",
    val thinkingText: String? = null,
    val transcript: List<ChatItem> = emptyList(),
    val permission: PermissionPrompt? = null,
    val claudeConnected: Boolean = false,
    val serverMode: String? = null,
    val serverVoice: Boolean = false,
    val banner: String? = null,
    val codeToast: io.github.bluebricks7.clairvoyant.camera.DetectedCode? = null,
    val flash: Long = 0,
    val bluetoothMic: String? = null,
    /** Waiting for "Hey Claude" on the phone; nothing is sent to Claude. */
    val waitingForWake: Boolean = false,
    /** The headset or glasses heard while waiting, or null for the phone's own microphone. */
    val wakeMic: String? = null,
)
