package io.github.bluebricks7.clairvoyant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class FrameSourceKind { PHONE, GLASSES }

/** When to attach a camera photo to what you say. */
enum class AttachPolicy { ALWAYS, AUTO, NEVER }

enum class GlassesQuality { LOW, MEDIUM, HIGH }

data class AppSettings(
    val host: String = "",
    val port: Int = 18790,
    val token: String = "",
    val serverName: String = "",
    val frameSource: FrameSourceKind = FrameSourceKind.PHONE,
    val attachPolicy: AttachPolicy = AttachPolicy.ALWAYS,
    val maxImageEdge: Int = 1280,
    val jpegQuality: Int = 80,
    val handsFree: Boolean = true,
    /** Minutes of silence before hands-free pauses; 0 keeps listening until "stop listening". */
    val handsFreeIdleMinutes: Int = 5,
    /** Mute the recognizer's start beep whenever hands-free turns the mic on by itself. */
    val quietRelisten: Boolean = true,
    val speakReplies: Boolean = true,
    val useServerVoice: Boolean = true,
    val speechLanguage: String = "",
    val speechRate: Float = 1.0f,
    val voiceApprovals: Boolean = true,
    val keepScreenOn: Boolean = true,
    val useBluetoothMic: Boolean = true,
    val glassesQuality: GlassesQuality = GlassesQuality.HIGH,
    val glassesPhotos: Boolean = false,
    val activeModeId: String = "general",
    val hiddenModeIds: Set<String> = emptySet(),
) {
  val isPaired: Boolean
    get() = host.isNotBlank() && token.isNotBlank()

  val hostForUrl: String
    get() = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
}

/** Settings persisted in SharedPreferences and exposed as a StateFlow. */
class SettingsStore(context: Context) {
  private val prefs = context.getSharedPreferences("clairvoyant_settings", Context.MODE_PRIVATE)
  private val _state = MutableStateFlow(load())
  val state: StateFlow<AppSettings> = _state.asStateFlow()
  val current: AppSettings
    get() = _state.value

  @Synchronized
  fun update(transform: (AppSettings) -> AppSettings) {
    val next = transform(_state.value)
    if (next == _state.value) return
    save(next)
    _state.value = next
  }

  fun applyPairing(pairing: Pairing) = update {
    it.copy(host = pairing.host, port = pairing.port, token = pairing.token, serverName = pairing.name)
  }

  private inline fun <reified T : Enum<T>> enumOf(name: String?, fallback: T): T =
      runCatching { enumValueOf<T>(name ?: "") }.getOrDefault(fallback)

  private fun load(): AppSettings {
    val d = AppSettings()
    return AppSettings(
        host = prefs.getString("host", d.host) ?: d.host,
        port = prefs.getInt("port", d.port),
        token = prefs.getString("token", d.token) ?: d.token,
        serverName = prefs.getString("serverName", d.serverName) ?: d.serverName,
        frameSource = enumOf(prefs.getString("frameSource", null), d.frameSource),
        attachPolicy = enumOf(prefs.getString("attachPolicy", null), d.attachPolicy),
        maxImageEdge = prefs.getInt("maxImageEdge", d.maxImageEdge),
        jpegQuality = prefs.getInt("jpegQuality", d.jpegQuality),
        handsFree = prefs.getBoolean("handsFree", d.handsFree),
        handsFreeIdleMinutes = prefs.getInt("handsFreeIdleMinutes", d.handsFreeIdleMinutes),
        quietRelisten = prefs.getBoolean("quietRelisten", d.quietRelisten),
        speakReplies = prefs.getBoolean("speakReplies", d.speakReplies),
        useServerVoice = prefs.getBoolean("useServerVoice", d.useServerVoice),
        speechLanguage = prefs.getString("speechLanguage", d.speechLanguage) ?: d.speechLanguage,
        speechRate = prefs.getFloat("speechRate", d.speechRate),
        voiceApprovals = prefs.getBoolean("voiceApprovals", d.voiceApprovals),
        keepScreenOn = prefs.getBoolean("keepScreenOn", d.keepScreenOn),
        useBluetoothMic = prefs.getBoolean("useBluetoothMic", d.useBluetoothMic),
        glassesQuality = enumOf(prefs.getString("glassesQuality", null), d.glassesQuality),
        glassesPhotos = prefs.getBoolean("glassesPhotos", d.glassesPhotos),
        activeModeId = prefs.getString("activeModeId", d.activeModeId) ?: d.activeModeId,
        hiddenModeIds = prefs.getStringSet("hiddenModeIds", d.hiddenModeIds)?.toSet() ?: d.hiddenModeIds,
    )
  }

  private fun save(s: AppSettings) {
    prefs
        .edit()
        .putString("host", s.host)
        .putInt("port", s.port)
        .putString("token", s.token)
        .putString("serverName", s.serverName)
        .putString("frameSource", s.frameSource.name)
        .putString("attachPolicy", s.attachPolicy.name)
        .putInt("maxImageEdge", s.maxImageEdge)
        .putInt("jpegQuality", s.jpegQuality)
        .putBoolean("handsFree", s.handsFree)
        .putInt("handsFreeIdleMinutes", s.handsFreeIdleMinutes)
        .putBoolean("quietRelisten", s.quietRelisten)
        .putBoolean("speakReplies", s.speakReplies)
        .putBoolean("useServerVoice", s.useServerVoice)
        .putString("speechLanguage", s.speechLanguage)
        .putFloat("speechRate", s.speechRate)
        .putBoolean("voiceApprovals", s.voiceApprovals)
        .putBoolean("keepScreenOn", s.keepScreenOn)
        .putBoolean("useBluetoothMic", s.useBluetoothMic)
        .putString("glassesQuality", s.glassesQuality.name)
        .putBoolean("glassesPhotos", s.glassesPhotos)
        .putString("activeModeId", s.activeModeId)
        .putStringSet("hiddenModeIds", s.hiddenModeIds)
        .apply()
  }
}
