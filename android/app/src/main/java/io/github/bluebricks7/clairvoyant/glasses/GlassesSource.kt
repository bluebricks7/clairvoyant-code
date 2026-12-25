package io.github.bluebricks7.clairvoyant.glasses

import android.app.Activity
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import io.github.bluebricks7.clairvoyant.data.GlassesQuality
import kotlinx.coroutines.flow.StateFlow

/** What the UI shows about the glasses. */
data class GlassesState(
    /** unavailable | available | registering | registered | unregistering */
    val registration: String = "unavailable",
    val deviceConnected: Boolean = false,
    /** idle | starting | streaming | paused | stopped */
    val stream: String = "idle",
    val cameraPermission: Boolean? = null,
    val message: String? = null,
)

/**
 * Meta Ray-Ban camera access. The "glasses" build implements this with Meta's Wearables
 * Device Access Toolkit; the "standard" build has a stub that reports it is not included.
 * Implemented in src/glasses/... and src/standard/... (see GlassesFactory).
 */
interface GlassesSource {
  /** False in the standard build. */
  val isSupported: Boolean

  val state: StateFlow<GlassesState>

  /** Call from Activity.onCreate (registers the Meta AI permission launcher). */
  fun attach(activity: ComponentActivity)

  /** Starts the SDK. Needs the Bluetooth permission on Android 12+. */
  fun initialize()

  /** Opens the Meta AI app to connect Clairvoyant to your glasses. */
  fun register(activity: Activity)

  fun unregister(activity: Activity)

  /** False (the default): the glasses camera, and its light, come on only while a photo is taken. */
  var keepOn: Boolean

  /** Gets the glasses ready, and starts live video if [keepOn] is set. */
  fun start(quality: GlassesQuality)

  fun stop()

  /**
   * A photo from the glasses as JPEG plus a thumbnail. Uses the live video when it is on
   * screen (fast), otherwise asks the glasses for a still photo (slower, better quality).
   */
  suspend fun captureJpeg(maxEdge: Int, quality: Int, preferStill: Boolean): Pair<ByteArray, Bitmap>?
}
