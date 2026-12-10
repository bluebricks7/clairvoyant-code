package io.github.bluebricks7.clairvoyant.net

import android.os.Build
import android.util.Log
import io.github.bluebricks7.clairvoyant.BuildConfig
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

enum class LinkState { DISCONNECTED, CONNECTING, CONNECTED }

data class FileAttachment(val url: String, val name: String, val mime: String)

/** Everything the computer can send to the phone. */
sealed interface ServerEvent {
  data class Status(val mode: String, val claudeConnected: Boolean, val serverTts: Boolean) : ServerEvent

  data class Reply(
      val id: String,
      val text: String,
      val replyTo: String?,
      val speak: Boolean,
      val audioPending: Boolean,
      val audioUrl: String?,
      val edit: Boolean,
      val files: List<FileAttachment>,
  ) : ServerEvent

  data class Audio(val id: String, val url: String?, val error: String?) : ServerEvent

  data class Notice(val text: String, val speak: Boolean) : ServerEvent

  data class Thinking(val text: String, val id: String?) : ServerEvent

  data class Ack(val id: String, val delivered: Boolean, val error: String?) : ServerEvent

  data class PermissionRequest(
      val requestId: String,
      val toolName: String,
      val description: String,
      val inputPreview: String,
  ) : ServerEvent

  data class PermissionResolved(val requestId: String, val behavior: String, val by: String) : ServerEvent

  data class CaptureRequest(val requestId: String) : ServerEvent

  data class ClaudeStatus(val connected: Boolean) : ServerEvent

  data class Problem(val message: String, val fatal: Boolean = false) : ServerEvent
}

/**
 * WebSocket link to the Clairvoyant server on your computer. Reconnects by itself
 * (with back-off) until [disconnect] is called or the token is rejected.
 */
class ChannelClient(private val scope: CoroutineScope) {
  private val http =
      OkHttpClient.Builder()
          .connectTimeout(8, TimeUnit.SECONDS)
          .readTimeout(0, TimeUnit.MILLISECONDS)
          .writeTimeout(30, TimeUnit.SECONDS)
          .pingInterval(20, TimeUnit.SECONDS)
          .build()

  private val _state = MutableStateFlow(LinkState.DISCONNECTED)
  val state: StateFlow<LinkState> = _state.asStateFlow()

  private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 128)
  val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

  @Volatile private var socket: WebSocket? = null
  @Volatile private var wanted = false
  @Volatile private var generation = 0
  private var reconnectJob: Job? = null
  private var attempts = 0
  private var host = ""
  private var port = 0
  private var token = ""

  val baseUrl: String
    get() = "http://$host:$port"

  /** Absolute URL for a server path such as /files/x.mp3. */
  fun resolve(path: String): String = if (path.startsWith("http")) path else baseUrl + path

  fun connect(host: String, port: Int, token: String) {
    this.host = host
    this.port = port
    this.token = token
    wanted = true
    attempts = 0
    reconnectJob?.cancel()
    open()
  }

  fun disconnect() {
    wanted = false
    reconnectJob?.cancel()
    generation++
    socket?.close(1000, "bye")
    socket = null
    _state.value = LinkState.DISCONNECTED
  }

  fun send(message: JSONObject): Boolean {
    val ws = socket ?: return false
    if (_state.value != LinkState.CONNECTED) return false
    return ws.send(message.toString())
  }

  /** Checks the computer is reachable, without the token (GET /health). */
  suspend fun health(host: String, port: Int): Result<JSONObject> =
      withContext(Dispatchers.IO) {
        runCatching {
          val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
          val request = Request.Builder().url("http://$h:$port/health").build()
          http.newCall(request).execute().use { res ->
            if (!res.isSuccessful) error("HTTP ${res.code}")
            JSONObject(res.body?.string().orEmpty())
          }
        }
      }

  private fun open() {
    val myGeneration = ++generation
    _state.value = LinkState.CONNECTING
    val request =
        Request.Builder()
            .url("ws://$host:$port/ws")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "Clairvoyant-Android/${BuildConfig.VERSION_NAME}")
            .build()
    socket =
        http.newWebSocket(
            request,
            object : WebSocketListener() {
              override fun onOpen(webSocket: WebSocket, response: Response) {
                if (myGeneration != generation) return webSocket.cancel()
                attempts = 0
                webSocket.send(hello().toString())
              }

              override fun onMessage(webSocket: WebSocket, text: String) {
                if (myGeneration != generation) return
                handle(text)
              }

              override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
              }

              override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (myGeneration != generation) return
                if (code == 4001) {
                  wanted = false
                  _events.tryEmit(ServerEvent.Problem("The computer created a new pairing code. Scan it again.", fatal = true))
                }
                lost("closed ($code)")
              }

              override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (myGeneration != generation) return
                if (response?.code == 401) {
                  wanted = false
                  _events.tryEmit(ServerEvent.Problem("The computer rejected the pairing token. Scan the QR code on the dashboard again.", fatal = true))
                }
                lost(t.message ?: t.javaClass.simpleName)
              }
            },
        )
  }

  private fun lost(reason: String) {
    Log.i(TAG, "link lost: $reason")
    socket = null
    _state.value = LinkState.DISCONNECTED
    if (!wanted) return
    _state.value = LinkState.CONNECTING
    reconnectJob?.cancel()
    reconnectJob =
        scope.launch {
          val wait = (1000L shl attempts.coerceAtMost(4)).coerceAtMost(15_000L)
          attempts++
          delay(wait)
          if (wanted) open()
        }
  }

  private fun hello() =
      JSONObject()
          .put("type", "hello")
          .put("app", "clairvoyant-android")
          .put("version", BuildConfig.VERSION_NAME)
          .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
          .put("platform", "android")
          .put("features", JSONArray(listOf("split_audio", "permission_relay", "capture", "notice", "ack")))

  private fun handle(text: String) {
    val m = runCatching { JSONObject(text) }.getOrNull() ?: return
    val event: ServerEvent? =
        when (m.optString("type")) {
          "status" -> {
            if (m.optString("status") == "connected") _state.value = LinkState.CONNECTED
            ServerEvent.Status(m.optString("mode", "channel"), m.optBoolean("claude_connected", true), m.optBoolean("tts", false))
          }
          "reply" ->
              ServerEvent.Reply(
                  id = m.optString("id"),
                  text = m.optString("text"),
                  replyTo = m.optString("reply_to").ifEmpty { null },
                  speak = m.optBoolean("speak", true),
                  audioPending = m.optString("audio") == "pending",
                  audioUrl = m.optString("audio_url").ifEmpty { null }?.let(::resolve),
                  edit = m.optBoolean("edit", false),
                  files = parseFiles(m.optJSONArray("files")),
              )
          "audio" -> ServerEvent.Audio(m.optString("id"), m.optString("url").ifEmpty { null }?.let(::resolve), m.optString("error").ifEmpty { null })
          "notice" -> ServerEvent.Notice(m.optString("text"), m.optBoolean("speak", true))
          "thinking" -> ServerEvent.Thinking(m.optString("text"), m.optString("id").ifEmpty { null })
          "ack" -> ServerEvent.Ack(m.optString("id"), m.optBoolean("delivered", false), m.optString("error").ifEmpty { null })
          "permission_request" ->
              ServerEvent.PermissionRequest(
                  m.optString("request_id"),
                  m.optString("tool_name"),
                  m.optString("description"),
                  m.optString("input_preview"),
              )
          "permission_resolved" -> ServerEvent.PermissionResolved(m.optString("request_id"), m.optString("behavior"), m.optString("by"))
          "capture_request" -> ServerEvent.CaptureRequest(m.optString("request_id"))
          "claude_status" -> ServerEvent.ClaudeStatus(m.optBoolean("connected", false))
          "error" -> ServerEvent.Problem(m.optString("message", "Server error"))
          else -> null
        }
    if (event != null) _events.tryEmit(event)
  }

  private fun parseFiles(arr: JSONArray?): List<FileAttachment> {
    if (arr == null) return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      val f = arr.optJSONObject(i) ?: return@mapNotNull null
      FileAttachment(resolve(f.optString("url")), f.optString("name"), f.optString("mime"))
    }
  }

  companion object {
    private const val TAG = "ChannelClient"
  }
}
