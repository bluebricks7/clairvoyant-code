package io.github.bluebricks7.clairvoyant.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.bluebricks7.clairvoyant.MainActivity
import io.github.bluebricks7.clairvoyant.R
import io.github.bluebricks7.clairvoyant.ClairvoyantApp

/**
 * Keeps the session alive while the phone is in your pocket: a foreground service lets the
 * app keep its connection and use the microphone with the screen off (Android requires it).
 * The actual work happens in SessionController; this service only holds the process up.
 */
class SessionService : Service() {
  private var wakeLock: PowerManager.WakeLock? = null
  private val handler = Handler(Looper.getMainLooper())

  /** Renewed every hour while connected, so "Hey Claude" lasts all day but never outlives the session by much. */
  private val renewWakeLock =
      object : Runnable {
        override fun run() {
          wakeLock?.acquire(90 * 60 * 1000L)
          handler.postDelayed(this, 60 * 60 * 1000L)
        }
      }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      (application as ClairvoyantApp).controller.disconnect()
      stopSelf()
      return START_NOT_STICKY
    }
    ensureChannel()
    val notification = buildNotification()
    val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val types =
        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            (if (micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
    try {
      ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, types)
    } catch (e: Exception) {
      Log.w(TAG, "startForeground with microphone failed, retrying without it", e)
      try {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
      } catch (e2: Exception) {
        Log.e(TAG, "Could not start foreground service", e2)
        stopSelf()
        return START_NOT_STICKY
      }
    }
    if (wakeLock == null) {
      wakeLock =
          getSystemService(PowerManager::class.java)
              ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Clairvoyant:session")
              ?.apply { setReferenceCounted(false) }
      renewWakeLock.run()
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    handler.removeCallbacks(renewWakeLock)
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock = null
    super.onDestroy()
  }

  private fun ensureChannel() {
    val manager = getSystemService(NotificationManager::class.java) ?: return
    if (manager.getNotificationChannel(CHANNEL_ID) == null) {
      manager.createNotificationChannel(
          NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_session), NotificationManager.IMPORTANCE_LOW),
      )
    }
  }

  private fun buildNotification(): Notification {
    val open =
        PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    val stop =
        PendingIntent.getService(
            this, 1, Intent(this, SessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    val host = (application as ClairvoyantApp).controller.settings.current.let { it.serverName.ifBlank { it.host } }
    return NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_eye)
        .setContentTitle(getString(R.string.notification_session_title))
        .setContentText(getString(R.string.notification_session_text, host))
        .setContentIntent(open)
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .addAction(0, getString(R.string.notification_disconnect), stop)
        .build()
  }

  companion object {
    private const val TAG = "SessionService"
    private const val CHANNEL_ID = "session"
    private const val NOTIFICATION_ID = 42
    private const val ACTION_STOP = "io.github.bluebricks7.clairvoyant.STOP"

    fun start(context: Context) {
      try {
        ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
      } catch (e: Exception) {
        // Android refuses to start it from the background; the session still works while open.
        Log.w(TAG, "Could not start the session service", e)
      }
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, SessionService::class.java))
    }
  }
}
