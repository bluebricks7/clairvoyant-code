package io.github.bluebricks7.clairvoyant.speech

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Sends the microphone through a Bluetooth headset (such as Ray-Ban Meta glasses) while
 * listening, and back to normal afterwards so replies play in full quality over A2DP.
 * Bluetooth "call audio" (SCO) routing varies by phone; this is best effort.
 */
class AudioRouting(context: Context) {
  private val am = context.getSystemService(AudioManager::class.java)
  private var active = false

  fun bluetoothHeadsetConnected(): Boolean {
    val manager = am ?: return false
    return manager.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
  }

  /** Returns the device name when the Bluetooth mic was selected. */
  fun useBluetoothMic(): String? {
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
          active = false
          return null
        }
        active = true
        device.productName?.toString()
      } else {
        if (!bluetoothHeadsetConnected()) return null
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        manager.startBluetoothSco()
        @Suppress("DEPRECATION")
        manager.isBluetoothScoOn = true
        active = true
        "Bluetooth headset"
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
