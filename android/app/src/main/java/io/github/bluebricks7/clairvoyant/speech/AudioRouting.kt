package io.github.bluebricks7.clairvoyant.speech

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends the microphone through a Bluetooth headset (such as Ray-Ban Meta glasses) while
 * listening, and back to normal afterwards so replies play in full quality over A2DP.
 * Bluetooth "call audio" (SCO) routing varies by phone; this is best effort.
 *
 * Switching costs time and makes the headset click, so callers keep the route up across
 * back-to-back listening attempts and only [reset] when they stop listening.
 */
class AudioRouting(context: Context) {
  private val am = context.getSystemService(AudioManager::class.java)
  private var active = false
  private var activeName: String? = null

  /** True while the Bluetooth mic is selected, so another listen can start without waiting. */
  val isActive: Boolean
    get() = active

  /** True while the glasses' (or headset's) microphone link is really open, not just requested. */
  private val scoOpen = MutableStateFlow(false)

  init {
    val receiver =
        object : BroadcastReceiver() {
          override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
            if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) scoOpen.value = true
            if (state == AudioManager.SCO_AUDIO_STATE_DISCONNECTED) scoOpen.value = false
          }
        }
    runCatching {
      ContextCompat.registerReceiver(
          context.applicationContext, receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED), ContextCompat.RECEIVER_EXPORTED)
    }
  }

  /** Waits until the Bluetooth microphone carries sound. Phones take from half a second to a few seconds. */
  suspend fun awaitBluetoothMic() {
    if (scoOpen.value) return
    withTimeoutOrNull(4000) { scoOpen.first { it } }
    delay(300)
  }

  /** A phone call is ringing or in progress, so the microphone and glasses belong to it. */
  fun phoneCallActive(): Boolean = am?.mode.let { it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_RINGTONE }

  fun bluetoothHeadsetConnected(): Boolean {
    val manager = am ?: return false
    return manager.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
  }

  /** Returns the device name when the Bluetooth mic was selected (or already was). */
  fun useBluetoothMic(): String? {
    if (active) return activeName
    val manager = am ?: return null
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val device =
            manager.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: return null
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (!manager.setCommunicationDevice(device)) {
          // Staying in call mode would send Claude's voice to the wrong place.
          manager.mode = AudioManager.MODE_NORMAL
          return null
        }
        active = true
        activeName = device.productName?.toString() ?: "Bluetooth headset"
        activeName
      } else {
        if (!bluetoothHeadsetConnected()) return null
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        manager.startBluetoothSco()
        @Suppress("DEPRECATION")
        manager.isBluetoothScoOn = true
        active = true
        activeName = "Bluetooth headset"
        activeName
      }
    } catch (e: Exception) {
      Log.w(TAG, "Bluetooth mic routing failed", e)
      null
    }
  }

  fun reset() {
    if (!active) return
    val manager = am ?: return
    active = false
    activeName = null
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        manager.clearCommunicationDevice()
      } else {
        @Suppress("DEPRECATION")
        manager.isBluetoothScoOn = false
        @Suppress("DEPRECATION")
        manager.stopBluetoothSco()
      }
      manager.mode = AudioManager.MODE_NORMAL
    } catch (e: Exception) {
      Log.w(TAG, "Bluetooth mic reset failed", e)
    }
  }

  companion object {
    private const val TAG = "AudioRouting"
  }
}
