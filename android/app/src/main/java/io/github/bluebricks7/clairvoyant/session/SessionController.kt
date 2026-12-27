package io.github.bluebricks7.clairvoyant.session

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.bluebricks7.clairvoyant.camera.DetectedCode
import io.github.bluebricks7.clairvoyant.camera.PhoneCamera
import io.github.bluebricks7.clairvoyant.data.AppSettings
import io.github.bluebricks7.clairvoyant.data.AttachPolicy
import io.github.bluebricks7.clairvoyant.data.FrameSourceKind
import io.github.bluebricks7.clairvoyant.data.ModeStore
import io.github.bluebricks7.clairvoyant.data.Pairing
import io.github.bluebricks7.clairvoyant.data.PairingParser
import io.github.bluebricks7.clairvoyant.data.SettingsStore
import io.github.bluebricks7.clairvoyant.glasses.GlassesFactory
import io.github.bluebricks7.clairvoyant.glasses.GlassesSource
import io.github.bluebricks7.clairvoyant.net.ChannelClient
import io.github.bluebricks7.clairvoyant.net.LinkState
import io.github.bluebricks7.clairvoyant.net.ServerEvent
import io.github.bluebricks7.clairvoyant.service.SessionService
import io.github.bluebricks7.clairvoyant.speech.AudioRouting
import io.github.bluebricks7.clairvoyant.speech.SpeechInput
import io.github.bluebricks7.clairvoyant.speech.SpeechOutput
import io.github.bluebricks7.clairvoyant.speech.WakeWordDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The voice loop and everything around it. Lives for the whole app process (not just the
 * screen), so a session keeps going with the phone in your pocket. Use from the main thread.
 *
 *   "Hey Claude" (heard on the phone) → listen → photo + text to computer → Claude → reply →
 *   speak → one follow-up → wait for "Hey Claude" again.
 *   With "Hey Claude" off, hands-free listens again after every reply instead.
 */
class SessionController(private val app: Application) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  val settings = SettingsStore(app)
  val modes = ModeStore(app)
  val channel = ChannelClient(scope)
  val speechIn = SpeechInput(app)
  val speechOut = SpeechOutput(app)
  private val routing = AudioRouting(app)
  private val wake = WakeWordDetector(app)
  private var wakeJob: Job? = null
  private var wakeProblemShown = false

  /** The answer being spoken may be followed by one more question without "Hey Claude". */
  private var followUpAfterSpeaking = false
  private var inFollowUp = false
  private var followUpsInARow = 0
  val phoneCamera = PhoneCamera(app)
  val glasses: GlassesSource = GlassesFactory.create(app)

  private val _ui = MutableStateFlow(UiState())
  val ui: StateFlow<UiState> = _ui.asStateFlow()
  val link: StateFlow<LinkState> = channel.state

  /** Bumped when Android permissions may have changed, so the UI re-checks them. */
  private val _permissionsVersion = MutableStateFlow(0)
  val permissionsVersion: StateFlow<Int> = _permissionsVersion.asStateFlow()

  private var awaitingApproval = false
  private var approvalRetries = 0
  /** When the current stretch of hands-free silence began (elapsedRealtime), or 0. */
  private var quietSince = 0L
  /** Recognizer errors in a row; hands-free retries transient ones with back-off. */
  private var errorRetries = 0
  private var retryJob: Job? = null
  /** What you said so far, held briefly in case you carry on after a pause. */
  private var pendingUtterance = ""
  /** True while the mic is open only to catch the rest of [pendingUtterance]. */
  private var continuing = false
  private var continueJob: Job? = null
  private var replyTimeout: Job? = null
  private var bannerJob: Job? = null
  private var toastJob: Job? = null
  private val audioWaits = mutableMapOf<String, Pair<Job, String>>()
  private var seq = 0
  private var lastPairingOffer: String? = null

  init {
    speechIn.onSpeech = ::onSpeech
    speechOut.onProblem = ::showBanner
    scope.launch { channel.events.collect { onServerEvent(it) } }
    scope.launch { channel.state.collect { onLinkState(it) } }
    scope.launch { phoneCamera.codes.collect { onCode(it) } }
    scope.launch {
      settings.state.collect { s ->
        speechOut.configure(s.speechRate, s.speechLanguage, s.voiceName)
        glasses.keepOn = s.glassesLive
        phoneCamera.scanCodes = s.frameSource == FrameSourceKind.PHONE
        if (s.handsFree && s.wakeWord) armWake() else disarmWake()
      }
    }
  }

  // ── connection ─────────────────────────────────────────────────────────

  fun pair(pairing: Pairing) {
    val s = settings.current
    val changed = s.host != pairing.host || s.port != pairing.port || s.token != pairing.token
    settings.applyPairing(pairing)
    if (changed || link.value == LinkState.DISCONNECTED) {
      addItem(ChatItem.System(key(), "Paired with ${pairing.name.ifBlank { pairing.host }} (${pairing.host}:${pairing.port})"))
      connect()
    }
  }

  fun connect() {
    val s = settings.current
    if (!s.isPaired) return
    channel.connect(s.hostForUrl, s.port, s.token)
    SessionService.start(app)
  }

  fun disconnect() {
    disarmWake()
    stopListening()
    speechOut.stop(notify = false)
    channel.disconnect()
    SessionService.stop(app)
    clearAudioWaits()
    setPhase(Phase.IDLE)
  }

  /** Called when the app comes to the foreground. */
  fun onAppForeground() {
    _permissionsVersion.update { it + 1 }
    if (settings.current.isPaired && link.value == LinkState.DISCONNECTED) connect()
    if (settings.current.frameSource == FrameSourceKind.GLASSES && glasses.isSupported) startGlasses()
    armWake()
  }

  fun onPermissionsChanged() {
    _permissionsVersion.update { it + 1 }
    armWake()
  }

  private fun onLinkState(state: LinkState) {
    when (state) {
      LinkState.CONNECTED -> {
        _ui.update { it.copy(banner = null) }
        if (wakeMode) armWake() else if (settings.current.handsFree && _ui.value.phase == Phase.IDLE) startListening(quiet = true)
      }
      LinkState.CONNECTING -> {
        // The server sends open requests again on connecting, so an old one must not stay stuck.
        _ui.update { it.copy(permission = null) }
        if (settings.current.isPaired) _ui.update { it.copy(banner = "Connecting to ${settings.current.host}…") }
      }
      LinkState.DISCONNECTED -> {
        disarmWake()
        _ui.update { it.copy(permission = null) }
        if (_ui.value.phase == Phase.LISTENING) stopListening()
        if (_ui.value.phase == Phase.THINKING || _ui.value.phase == Phase.SENDING) setPhase(Phase.IDLE)
      }
    }
  }

  // ── listening ──────────────────────────────────────────────────────────

  fun hasPermission(permission: String) = ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

  /** The big microphone button. */
  fun micPressed() {
    quietSince = 0L
    errorRetries = 0
    retryJob?.cancel()
    when (_ui.value.phase) {
      Phase.SPEAKING -> {
        speechOut.stop(notify = false)
        startListening()
      }
      // A tap while hands-free waits for the rest of a sentence sends it now.
      Phase.LISTENING -> if (continuing) flushPending() else speechIn.stop()
      else -> startListening()
    }
  }

  private val handsFreeActive: Boolean
    get() = settings.current.handsFree && link.value == LinkState.CONNECTED

  /** Hands-free starts with "Hey Claude" rather than listening all the time. */
  private val wakeMode: Boolean
    get() = settings.current.handsFree && settings.current.wakeWord

  /**
   * [quiet] starts without the recognizer's start beep (if enabled): hands-free listening on its own.
   * [followUp] is the short listen after an answer, which needs no "Hey Claude".
   */
  fun startListening(forApproval: Boolean = false, quiet: Boolean = false, followUp: Boolean = false) {
    if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
      showBanner("Allow microphone access to talk to Claude.")
      return
    }
    retryJob?.cancel()
    if (speechOut.speaking.value) speechOut.stop(notify = false)
    awaitingApproval = forApproval
    followUpAfterSpeaking = false
    // Catching the rest of a sentence belongs to the same turn, so it keeps the turn's kind.
    if (!continuing) {
      inFollowUp = followUp
      if (!followUp && !forApproval) followUpsInARow = 0
    }
    val s = settings.current
    val muteBeep = quiet && s.quietRelisten
    val wantsBluetooth = s.useBluetoothMic && (s.frameSource == FrameSourceKind.GLASSES || routing.bluetoothHeadsetConnected())
    _ui.update { it.copy(phase = Phase.LISTENING, partialSpeech = "") }
    val listener = wakeJob
    scope.launch {
      // The "Hey Claude" detector must let go of the microphone before speech recognition opens it.
      // With no detector running this runs straight through, before startListening returns.
      if (listener != null) listener.cancelAndJoin()
      if (_ui.value.phase != Phase.LISTENING) return@launch
      // Keep an existing Bluetooth route between back-to-back listens: switching it every few
      // seconds clicks in the headset, costs time and upsets some recognizers.
      val alreadyRouted = routing.isActive
      val btName =
          if (wantsBluetooth) {
            routing.useBluetoothMic()
          } else {
            routing.reset()
            null
          }
      _ui.update { it.copy(bluetoothMic = btName) }
      if (btName != null && !alreadyRouted) {
        routing.awaitBluetoothMic()
        if (_ui.value.phase != Phase.LISTENING) return@launch
      }
      if (followUp) {
        beep()
        if (_ui.value.phase != Phase.LISTENING) return@launch
      }
      speechIn.start(s.speechLanguage, muteStartSound = muteBeep)
    }
  }

  // ── "Hey Claude" ───────────────────────────────────────────────────────

  private fun canWaitForWake() =
      wakeMode &&
          link.value == LinkState.CONNECTED &&
          _ui.value.phase == Phase.IDLE &&
          hasPermission(Manifest.permission.RECORD_AUDIO)

  /** Starts waiting for "Hey Claude" when nothing else is going on. Safe to call at any time. */
  private fun armWake() {
    if (!canWaitForWake() || wakeJob?.isActive == true) return
    wakeJob =
        scope.launch {
          var heard = false
          try {
            delay(900) // let the end of a reply finish in full quality
            if (!wake.isModelReady) {
              // Retried every 15 s without internet, so say it only the first time.
              if (!wakeProblemShown) showBanner("Getting \"Hey Claude\" ready. This downloads about 40 MB, once.")
              wake.ensureModel()
              showBanner("Ready. Say \"Hey Claude\", wait for the beep, then ask.")
            }
            while (!heard) {
              // Checked again every minute, in case the glasses were connected or put away.
              val headset = if (settings.current.useBluetoothMic) routing.useBluetoothMic() else null
              val bluetooth = headset != null
              if (bluetooth) routing.awaitBluetoothMic() else routing.reset()
              _ui.update { it.copy(waitingForWake = true, wakeMic = headset) }
              if (routing.phoneCallActive()) throw PhoneCall()
              heard =
                  withTimeoutOrNull(60_000) {
                    coroutineScope {
                      // Let go of the microphone as soon as a phone call comes in.
                      val watch = launch {
                        while (!routing.phoneCallActive()) delay(1000)
                        throw PhoneCall()
                      }
                      wake.awaitWakeWord(bluetooth, settings.current.wakeSensitivity.minConfidence)
                      watch.cancel()
                      true
                    }
                  } ?: false
              wakeProblemShown = false
            }
            beep()
            delay(250)
          } catch (e: CancellationException) {
            heard = false
            throw e
          } catch (e: Throwable) {
            heard = false
            if (e !is PhoneCall) {
              Log.w(TAG, "wake word failed", e)
              if (!wakeProblemShown) showBanner("\"Hey Claude\" stopped: ${e.message}. Trying again. You can still tap the mic.")
              wakeProblemShown = true
            }
            // Keeps working all day: after a call, or if another app had the microphone, try again.
            scope.launch {
              delay(15_000)
              armWake()
            }
          } finally {
            _ui.update { it.copy(waitingForWake = false) }
            // After "Hey Claude", keep the glasses' microphone open for the question. Closing and
            // reopening it here made the phone's microphone take over.
            if (!heard) routing.reset()
          }
          if (heard) {
            val waiting = _ui.value.permission
            when {
              !canWaitForWake() -> routing.reset()
              waiting != null -> {
                // A request is still open, so "Hey Claude" brings it back instead of being ignored.
                routing.reset()
                approvalRetries = 0
                speakThen("Claude is still waiting to ${friendlyTool(waiting.toolName)}. Say yes or no.") { startListening(forApproval = true) }
              }
              // Our own beep already said "go ahead", so skip the recognizer's.
              else -> startListening(quiet = true)
            }
          }
        }
  }

  private class PhoneCall : Exception("a phone call is using the microphone")

  private fun disarmWake() {
    wakeJob?.cancel()
  }

  /**
   * Short beep: on the call channel while the glasses' mic is open, so it plays in the glasses,
   * otherwise on media (the call channel would play it faintly in the phone's earpiece).
   */
  private suspend fun beep() {
    val stream = if (routing.isActive) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
    val tone = runCatching { ToneGenerator(stream, 80) }.getOrNull() ?: return
    try {
      tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
      delay(200)
    } finally {
      tone.release()
    }
  }

  fun stopListening() {
    retryJob?.cancel()
    clearPending()
    speechIn.cancel()
    routing.reset()
    awaitingApproval = false
    if (_ui.value.phase == Phase.LISTENING) setPhase(Phase.IDLE)
    _ui.update { it.copy(partialSpeech = "") }
  }

  private fun onSpeech(event: SpeechInput.Event) {
    when (event) {
      is SpeechInput.Event.Ready -> if (continuing) startContinueTimer()
      // You carried on talking: keep listening until the recognizer ends this piece.
      is SpeechInput.Event.Started -> continueJob?.cancel()
      is SpeechInput.Event.Partial -> {
        continueJob?.cancel()
        _ui.update { it.copy(partialSpeech = HandsFreePolicy.join(pendingUtterance, event.text)) }
      }
      is SpeechInput.Event.Final -> onFinalSpeech(event.text)
      is SpeechInput.Event.Silence -> {
        if (continuing) {
          flushPending()
          return
        }
        _ui.update { it.copy(partialSpeech = "") }
        val s = settings.current
        val handsFree = handsFreeActive
        val now = SystemClock.elapsedRealtime()
        if (quietSince == 0L) quietSince = now
        errorRetries = 0
        val keepGoing = HandsFreePolicy.keepListening(quietSince, now, s.handsFreeIdleMinutes)
        if (awaitingApproval) {
          routing.reset()
          handleApprovalSpeech("")
        } else if (wakeMode) {
          // Nothing said after "Hey Claude" or an answer: wait for the phrase again.
          quietSince = 0L
          routing.reset()
          setPhase(Phase.IDLE)
        } else if (handsFree && _ui.value.phase == Phase.LISTENING && keepGoing) {
          // The Bluetooth route stays up for the next attempt.
          scope.launch {
            delay(250)
            if (_ui.value.phase == Phase.LISTENING) startListening(quiet = true)
          }
        } else {
          routing.reset()
          setPhase(Phase.IDLE)
          if (handsFree && !keepGoing) {
            announcePaused(
                "Hands-free paused after ${HandsFreePolicy.describe(s.handsFreeIdleMinutes)} of quiet. Tap the mic to talk.",
                spoken = "Hands-free paused.",
            )
          }
          quietSince = 0L
        }
      }
      is SpeechInput.Event.Failed -> onSpeechFailed(event)
    }
  }

  private fun onFinalSpeech(text: String) {
    continueJob?.cancel()
    quietSince = 0L
    errorRetries = 0
    if (awaitingApproval) {
      routing.reset()
      _ui.update { it.copy(partialSpeech = "") }
      handleApprovalSpeech(text)
      return
    }
    val combined = HandsFreePolicy.join(pendingUtterance, text)
    when {
      wakeMode && (VoiceCommands.isStopListening(text) || VoiceCommands.isStopListening(combined) || (inFollowUp && VoiceCommands.isDone(combined))) -> {
        // "Hey Claude" stays on; this only ends the conversation.
        clearPending()
        routing.reset()
        _ui.update { it.copy(partialSpeech = "") }
        setPhase(Phase.IDLE)
        addItem(ChatItem.System(key(), "Stopped listening. Say \"Hey Claude\" to start again."))
      }
      VoiceCommands.isStopListening(text) || VoiceCommands.isStopListening(combined) -> {
        clearPending()
        routing.reset()
        _ui.update { it.copy(partialSpeech = "") }
        setPhase(Phase.IDLE)
        announcePaused("Hands-free paused. Tap the mic to talk.", spoken = "Okay, I've stopped listening.")
      }
      combined.isBlank() -> flushPending()
      handsFreeActive -> {
        // Hold it for a moment: if you were only pausing, the rest joins this message.
        pendingUtterance = combined
        continuing = true
        startListening(quiet = true)
        // startListening can fail on the spot (and may already have sent it via onSpeechFailed).
        if (_ui.value.phase == Phase.LISTENING) {
          _ui.update { it.copy(partialSpeech = combined) }
          // Safety net in case the recognizer never reports ready; Ready restarts the short window.
          startContinueTimer(HandsFreePolicy.CONTINUE_WINDOW_MS + 2_500L)
        } else if (continuing) {
          flushPending()
        }
      }
      else -> {
        clearPending()
        routing.reset()
        _ui.update { it.copy(partialSpeech = "") }
        sendMessage(combined)
      }
    }
  }

  private fun onSpeechFailed(event: SpeechInput.Event.Failed) {
    if (continuing) {
      // Do not lose what was already said because the follow-up listen failed.
      flushPending()
      return
    }
    routing.reset()
    if (awaitingApproval) {
      awaitingApproval = false
      setPhase(Phase.IDLE)
      showBanner(event.message)
      return
    }
    if (wakeMode) {
      // "Hey Claude" picks up again by itself; a failed follow-up is not worth a message.
      val quiet = inFollowUp
      errorRetries = 0
      setPhase(Phase.IDLE)
      if (!quiet) showBanner(event.message)
      return
    }
    setPhase(Phase.IDLE)
    if (handsFreeActive && HandsFreePolicy.isRetryableError(event.code) && errorRetries < HandsFreePolicy.MAX_ERROR_RETRIES) {
      // Usually a busy or interrupted recognizer: try again instead of silently going deaf.
      val wait = HandsFreePolicy.retryDelayMs(errorRetries++)
      Log.i(TAG, "Recognizer error ${event.code} (${event.message}); retry $errorRetries in ${wait}ms")
      retryJob?.cancel()
      retryJob =
          scope.launch {
            delay(wait)
            if (_ui.value.phase == Phase.IDLE && handsFreeActive && _ui.value.permission == null) startListening(quiet = true)
          }
      return
    }
    errorRetries = 0
    if (handsFreeActive) {
      announcePaused("${event.message}. Hands-free paused; tap the mic to talk.", spoken = "Hands-free stopped: ${event.message}.")
    } else {
      showBanner(event.message)
    }
  }

  private fun startContinueTimer(ms: Long = HandsFreePolicy.CONTINUE_WINDOW_MS) {
    continueJob?.cancel()
    continueJob =
        scope.launch {
          delay(ms)
          if (continuing) flushPending()
        }
  }

  /** Sends what was held while waiting for you to carry on. */
  private fun flushPending() {
    val text = pendingUtterance
    clearPending()
    speechIn.cancel()
    routing.reset()
    _ui.update { it.copy(partialSpeech = "") }
    if (text.isBlank()) setPhase(Phase.IDLE) else sendMessage(text)
  }

  private fun clearPending() {
    continueJob?.cancel()
    continuing = false
    pendingUtterance = ""
  }

  /**
   * Hands-free stopped listening. Say so out loud as well as on screen, because with the
   * phone in a pocket (glasses) nobody sees the banner.
   */
  private fun announcePaused(banner: String, spoken: String) {
    showBanner(banner)
    if (settings.current.speakReplies && _ui.value.phase == Phase.IDLE) {
      setPhase(Phase.SPEAKING)
      speechOut.speak(spoken) { if (_ui.value.phase == Phase.SPEAKING) setPhase(Phase.IDLE) }
    }
  }

  // ── sending ────────────────────────────────────────────────────────────

  /**
   * Sends what you said (or typed) with a camera photo, depending on the photo setting.
   * [attach] forces a photo on (true) or off (false).
   */
  fun sendMessage(text: String, attach: Boolean? = null) {
    val s = settings.current
    if (link.value != LinkState.CONNECTED) {
      showBanner(if (s.isPaired) "Not connected to your computer yet." else "Pair with your computer first: scan the QR code on its dashboard.")
      setPhase(Phase.IDLE)
      return
    }
    val body = text.trim()
    val wantPhoto =
        attach
            ?: when (s.attachPolicy) {
              AttachPolicy.ALWAYS -> true
              AttachPolicy.NEVER -> false
              AttachPolicy.AUTO -> body.isEmpty() || VoiceCommands.probablyVisual(body)
            }
    val id = "a" + System.currentTimeMillis().toString(36) + (++seq)
    setPhase(Phase.SENDING)
    scope.launch {
      val photo = if (wantPhoto) capturePhoto(s) else null
      if (wantPhoto && photo == null) showBanner("No camera frame available; sending without a photo.")
      val source = if (s.frameSource == FrameSourceKind.GLASSES && photo != null) "rayban" else "android"
      val mode = modes.find(s.activeModeId)
      val payload =
          withContext(Dispatchers.Default) {
            JSONObject().apply {
              put("type", "message")
              put("id", id)
              put("text", body)
              put("source", source)
              if (mode.id != "general") {
                put("mode", mode.id)
                put("mode_name", mode.name)
                put("mode_prompt", mode.prompt)
              }
              if (photo != null) put("image", Base64.encodeToString(photo.first, Base64.NO_WRAP))
            }
          }
      addItem(ChatItem.User(id, body.ifEmpty { "(photo)" }, photo?.second, source))
      if (!channel.send(payload)) {
        updateUser(id, delivered = false, error = "Not sent: connection dropped")
        setPhase(Phase.IDLE)
        return@launch
      }
      setPhase(Phase.THINKING)
      replyTimeout?.cancel()
      replyTimeout =
          scope.launch {
            delay(90_000)
            if (_ui.value.phase == Phase.THINKING) {
              setPhase(Phase.IDLE)
              showBanner("No reply yet. Claude may still be working, or Claude Code was started without the Clairvoyant channel.")
            }
          }
    }
  }

  private suspend fun capturePhoto(s: AppSettings): Pair<ByteArray, Bitmap>? {
    _ui.update { it.copy(flash = System.currentTimeMillis()) }
    return try {
      when (s.frameSource) {
        FrameSourceKind.PHONE -> phoneCamera.captureJpeg(s.maxImageEdge, s.jpegQuality)
        FrameSourceKind.GLASSES -> glasses.captureJpeg(s.maxImageEdge, s.jpegQuality, s.glassesPhotos)
      }
    } catch (e: Exception) {
      Log.w(TAG, "capture failed", e)
      null
    }
  }

  // ── server events ──────────────────────────────────────────────────────

  private fun onServerEvent(event: ServerEvent) {
    when (event) {
      is ServerEvent.Status -> {
        _ui.update { it.copy(claudeConnected = event.claudeConnected, serverMode = event.mode, serverVoice = event.serverTts) }
        if (event.mode == "channel" && !event.claudeConnected) {
          showBanner("Connected to your computer, but Claude Code is not attached yet.")
        }
      }
      is ServerEvent.ClaudeStatus -> _ui.update { it.copy(claudeConnected = event.connected) }
      is ServerEvent.Ack -> {
        updateUser(event.id, event.delivered, event.error)
        if (!event.delivered) {
          replyTimeout?.cancel()
          setPhase(Phase.IDLE)
          event.error?.let { showBanner(it) }
        }
      }
      is ServerEvent.Thinking -> {
        _ui.update { it.copy(thinkingText = event.text.ifBlank { null }) }
        if (_ui.value.phase == Phase.IDLE || _ui.value.phase == Phase.SENDING) setPhase(Phase.THINKING)
      }
      is ServerEvent.Reply -> onReply(event)
      is ServerEvent.Audio -> {
        val (job, text) = audioWaits.remove(event.id) ?: return
        job.cancel()
        if (event.url != null) playServerAudio(event.url, text) else speakThen(text, null)
      }
      is ServerEvent.Notice -> {
        addItem(ChatItem.Notice(key(), event.text))
        followUpAfterSpeaking = false
        if (event.speak && settings.current.speakReplies && _ui.value.phase != Phase.LISTENING) speakThen(event.text, null)
      }
      is ServerEvent.PermissionRequest -> onPermissionRequest(event)
      is ServerEvent.PermissionResolved -> {
        if (_ui.value.permission?.requestId == event.requestId) {
          _ui.update { it.copy(permission = null) }
          if (awaitingApproval) stopListening()
          awaitingApproval = false
          armWake()
          if (event.by != "android") addItem(ChatItem.System(key(), "Request ${if (event.behavior == "allow") "approved" else "denied"} on ${event.by}."))
        }
      }
      is ServerEvent.CaptureRequest -> onCaptureRequest(event.requestId)
      is ServerEvent.Problem -> {
        showBanner(event.message)
        if (event.fatal) {
          SessionService.stop(app)
          setPhase(Phase.IDLE)
        }
      }
    }
  }

  private fun onReply(reply: ServerEvent.Reply) {
    if (reply.edit) {
      _ui.update { state ->
        state.copy(transcript = state.transcript.map { if (it is ChatItem.Assistant && it.key == reply.id) it.copy(text = reply.text) else it })
      }
      return
    }
    replyTimeout?.cancel()
    addItem(ChatItem.Assistant(reply.id, reply.text, reply.files))
    _ui.update { it.copy(thinkingText = null) }
    // Do not talk over the user while they are in the middle of saying something.
    if (_ui.value.phase == Phase.LISTENING && _ui.value.partialSpeech.isNotBlank()) return
    val s = settings.current
    followUpAfterSpeaking = reply.speak
    when {
      !reply.speak || !s.speakReplies || reply.text.isBlank() -> afterSpeaking()
      reply.audioPending && s.useServerVoice -> {
        setPhase(Phase.SPEAKING)
        val wait =
            scope.launch {
              delay(10_000)
              audioWaits.remove(reply.id)
              speakThen(reply.text, null)
            }
        audioWaits[reply.id] = wait to reply.text
      }
      reply.audioUrl != null && s.useServerVoice -> playServerAudio(reply.audioUrl, reply.text)
      else -> speakThen(reply.text, null)
    }
  }

  private fun onPermissionRequest(request: ServerEvent.PermissionRequest) {
    val prompt = PermissionPrompt(request.requestId, request.toolName, request.description, request.inputPreview)
    _ui.update { it.copy(permission = prompt) }
    approvalRetries = 0
    replyTimeout?.cancel()
    if (settings.current.voiceApprovals && hasPermission(Manifest.permission.RECORD_AUDIO)) {
      if (_ui.value.phase == Phase.LISTENING) stopListening()
      // The description of a connected app's tool is long and technical, so it is shown but not read out.
      val what = if (request.toolName.startsWith("mcp__")) "" else ": " + request.description.ifBlank { request.toolName }
      speakThen("Claude wants to ${friendlyTool(request.toolName)}$what. Say yes or no.") { startListening(forApproval = true) }
    } else {
      setPhase(Phase.IDLE)
    }
  }

  /** Answers the pending permission prompt (from a button or by voice). */
  fun answerPermission(allow: Boolean) {
    val prompt = _ui.value.permission ?: return
    channel.send(
        JSONObject()
            .put("type", "permission")
            .put("request_id", prompt.requestId)
            .put("behavior", if (allow) "allow" else "deny"),
    )
    awaitingApproval = false
    approvalRetries = 0
    _ui.update { it.copy(permission = null) }
    addItem(ChatItem.System(key(), if (allow) "Approved: ${prompt.toolName}" else "Denied: ${prompt.toolName}"))
    if (_ui.value.phase == Phase.LISTENING) stopListening()
    setPhase(if (allow) Phase.THINKING else Phase.IDLE)
    if (!allow && settings.current.handsFree && !settings.current.wakeWord) startListening(quiet = true)
  }

  private fun handleApprovalSpeech(text: String) {
    if (_ui.value.permission == null) {
      awaitingApproval = false
      setPhase(Phase.IDLE)
      return
    }
    when (VoiceCommands.parseVerdict(text)) {
      VoiceCommands.Verdict.ALLOW -> answerPermission(true)
      VoiceCommands.Verdict.DENY -> answerPermission(false)
      VoiceCommands.Verdict.UNKNOWN -> {
        awaitingApproval = false
        if (approvalRetries++ < 1) {
          speakThen("Sorry, please say yes or no.") { startListening(forApproval = true) }
        } else {
          setPhase(Phase.IDLE)
          showBanner("Waiting for your approval. Tap Approve or Deny.")
        }
      }
    }
  }

  private fun onCaptureRequest(requestId: String) {
    scope.launch {
      val s = settings.current
      val photo = capturePhoto(s)
      val message =
          withContext(Dispatchers.Default) {
            JSONObject().apply {
              put("type", "capture_response")
              put("request_id", requestId)
              put("source", if (s.frameSource == FrameSourceKind.GLASSES) "rayban" else "android")
              if (photo != null) put("image", Base64.encodeToString(photo.first, Base64.NO_WRAP)) else put("error", "camera not available")
            }
          }
      channel.send(message)
      if (photo != null) addItem(ChatItem.User(key(), "(Claude took a look)", photo.second, "camera"))
    }
  }

  // ── speaking ───────────────────────────────────────────────────────────

  private fun speakThen(text: String, then: (() -> Unit)?) {
    setPhase(Phase.SPEAKING)
    speechOut.speak(text) { if (then != null) then() else afterSpeaking() }
  }

  private fun playServerAudio(url: String, fallbackText: String) {
    setPhase(Phase.SPEAKING)
    speechOut.playUrl(url) { ok -> if (ok) afterSpeaking() else speakThen(fallbackText, null) }
  }

  private fun afterSpeaking() {
    val s = settings.current
    if (wakeMode) {
      // One follow-up without "Hey Claude". Capped, so a television in the background cannot keep
      // a conversation going for ever.
      val listenAgain =
          followUpAfterSpeaking && s.speakReplies && s.followUp && followUpsInARow < 6 &&
              link.value == LinkState.CONNECTED && _ui.value.permission == null && !routing.phoneCallActive() &&
              hasPermission(Manifest.permission.RECORD_AUDIO)
      followUpAfterSpeaking = false
      if (listenAgain) {
        followUpsInARow++
        startListening(quiet = true, followUp = true)
      } else {
        setPhase(Phase.IDLE)
      }
      return
    }
    setPhase(Phase.IDLE)
    if (s.handsFree && link.value == LinkState.CONNECTED && _ui.value.permission == null) startListening(quiet = true)
  }

  /** Says a test sentence the same way replies are spoken. */
  fun testVoice() {
    stopListening()
    scope.launch {
      disarmWake()
      wakeJob?.join()
      followUpAfterSpeaking = false
      speakThen("Hello. If you can hear this, Claude's replies are working.", null)
    }
  }

  fun tryNextVoice() {
    val next = speechOut.nextVoice()
    if (next == null) {
      showBanner("Your phone has only one voice for this language. Add more in its Text-to-speech settings.")
      return
    }
    settings.update { it.copy(voiceName = next) }
    speechOut.configure(settings.current.speechRate, settings.current.speechLanguage, next)
    testVoice()
  }

  fun stopSpeaking() {
    clearAudioWaits()
    speechOut.stop(notify = false)
    setPhase(Phase.IDLE)
  }

  private fun clearAudioWaits() {
    audioWaits.values.forEach { it.first.cancel() }
    audioWaits.clear()
  }

  // ── camera, modes, glasses ─────────────────────────────────────────────

  private fun onCode(code: DetectedCode) {
    val pairing = PairingParser.parse(code.value)
    if (pairing != null) {
      val s = settings.current
      if (!s.isPaired) {
        pair(pairing)
      } else if (pairing.token != s.token || pairing.host != s.host) {
        if (lastPairingOffer != code.value) {
          lastPairingOffer = code.value
          showToast(code.copy(format = "pairing"))
        }
      }
      return
    }
    if (settings.current.activeModeId == "qr_scanner" && link.value == LinkState.CONNECTED) {
      sendMessage("I scanned a ${code.format} code: ${code.value}. What is this?", attach = false)
    } else {
      showToast(code)
    }
  }

  fun acceptToast() {
    val code = _ui.value.codeToast ?: return
    dismissToast()
    val pairing = PairingParser.parse(code.value)
    if (pairing != null) pair(pairing) else sendMessage("I scanned a ${code.format} code: ${code.value}. What is this?", attach = false)
  }

  fun dismissToast() {
    toastJob?.cancel()
    _ui.update { it.copy(codeToast = null) }
  }

  private fun showToast(code: DetectedCode) {
    _ui.update { it.copy(codeToast = code) }
    toastJob?.cancel()
    toastJob =
        scope.launch {
          delay(7000)
          _ui.update { if (it.codeToast == code) it.copy(codeToast = null) else it }
        }
  }

  fun selectMode(id: String) = settings.update { it.copy(activeModeId = id) }

  fun setFrameSource(kind: FrameSourceKind) {
    settings.update { it.copy(frameSource = kind) }
    if (kind == FrameSourceKind.GLASSES) startGlasses() else glasses.stop()
  }

  fun startGlasses() {
    if (!glasses.isSupported) {
      showBanner("This build has no glasses support. Install the \"glasses\" APK.")
      return
    }
    glasses.initialize()
    glasses.start(settings.current.glassesQuality)
  }

  fun clearTranscript() = _ui.update { it.copy(transcript = emptyList()) }

  fun dismissBanner() = _ui.update { it.copy(banner = null) }

  // ── helpers ────────────────────────────────────────────────────────────

  private fun setPhase(phase: Phase) {
    if (phase != Phase.LISTENING && _ui.value.phase == Phase.LISTENING) {
      if (speechIn.listening.value) speechIn.cancel()
      routing.reset()
    }
    _ui.update { it.copy(phase = phase, partialSpeech = if (phase == Phase.LISTENING) it.partialSpeech else "") }
    if (phase == Phase.IDLE) armWake() else disarmWake()
  }

  private fun showBanner(text: String) {
    _ui.update { it.copy(banner = text) }
    bannerJob?.cancel()
    bannerJob =
        scope.launch {
          delay(8000)
          _ui.update { if (it.banner == text) it.copy(banner = null) else it }
        }
  }

  private fun addItem(item: ChatItem) {
    _ui.update { state ->
      if (state.transcript.any { it.key == item.key }) state
      else state.copy(transcript = (state.transcript + item).takeLast(120))
    }
  }

  private fun updateUser(id: String, delivered: Boolean, error: String?) {
    _ui.update { state ->
      state.copy(transcript = state.transcript.map { if (it is ChatItem.User && it.key == id) it.copy(delivered = delivered, error = error) else it })
    }
  }

  private fun key() = "k" + System.nanoTime().toString(36) + (++seq)

  private fun friendlyTool(name: String): String =
      when {
        name == "Bash" || name == "PowerShell" -> "run a command"
        name == "Write" || name == "Edit" || name == "MultiEdit" -> "change a file"
        name == "WebFetch" || name == "WebSearch" -> "use the web"
        else -> "use " + VoiceCommands.toolLabel(name)
      }

  companion object {
    private const val TAG = "SessionController"
  }
}
