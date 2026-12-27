package io.github.bluebricks7.clairvoyant.glasses

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import io.github.bluebricks7.clairvoyant.camera.ImageUtils
import io.github.bluebricks7.clairvoyant.data.GlassesQuality
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Meta Ray-Ban (and other Meta AI glasses) camera through Meta's Wearables Device Access
 * Toolkit 1.1. Follows the SDK's documented lifecycle: initialize → register with Meta AI →
 * camera permission → DeviceSession → (STARTED) addCamera → stream.start().
 *
 * The stream is requested compressed (HEVC) because the SDK keeps compressed streams running
 * when the phone is locked or the app is in the background; raw streams pause.
 */
class MetaGlassesSource(private val app: Application) : GlassesSource {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val frameDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

  private val _state = MutableStateFlow(GlassesState())
  override val state: StateFlow<GlassesState> = _state.asStateFlow()
  override val isSupported = true
  @Volatile override var keepOn = false

  /** Size of the video for the preview's aspect ratio. */
  private val _videoSize = MutableStateFlow<Pair<Int, Int>?>(null)
  val videoSize: StateFlow<Pair<Int, Int>?> = _videoSize.asStateFlow()

  private var initialized = false
  private var session: DeviceSession? = null
  private var camera: Camera? = null
  private val sessionJobs = mutableListOf<Job>()
  private var permissionLauncher: ActivityResultLauncher<Permission>? = null
  private var permissionWaiter: CompletableDeferred<Boolean>? = null
  private var wantStreaming = false
  private var quality = GlassesQuality.HIGH
  private var opening = false
  private var openJob: Job? = null
  private var closeJob: Job? = null
  private val captureLock = Mutex()

  private val decoder = HevcSurfaceDecoder()
  private val grabber = HevcFrameGrabber()
  @Volatile private var previewSurface: Surface? = null
  @Volatile private var lastFrameAt = 0L

  /** Set by the preview: grabs the frame currently on screen. Main thread only. */
  @Volatile var snapshot: (() -> Bitmap?)? = null

  override fun attach(activity: ComponentActivity) {
    permissionLauncher =
        activity.registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
          val granted = result.getOrDefault(PermissionStatus.Denied) == PermissionStatus.Granted
          permissionWaiter?.complete(granted)
          permissionWaiter = null
        }
  }

  override fun initialize() {
    if (initialized) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
      _state.update { it.copy(message = "Allow Bluetooth so Clairvoyant can find your glasses.") }
      return
    }
    val ok =
        Wearables.initialize(app)
            .fold(
                onSuccess = { true },
                onFailure = { error, _ ->
                  _state.update { it.copy(message = "Meta SDK could not start: ${error.description}") }
                  false
                },
            )
    if (!ok) return
    initialized = true
    scope.launch {
      Wearables.registrationState.collect { registration ->
        _state.update { it.copy(registration = registration.label()) }
        if (registration == RegistrationState.REGISTERED && wantStreaming && session == null) openSession()
      }
    }
    scope.launch { Wearables.devices.collect { devices -> _state.update { it.copy(deviceConnected = devices.isNotEmpty()) } } }
  }

  override fun register(activity: Activity) {
    initialize()
    if (!initialized) return
    _state.update { it.copy(message = "Approve Clairvoyant in the Meta AI app, then come back. If Meta AI shows nothing, check that Developer Mode is on there.") }
    Wearables.startRegistration(activity)
  }

  override fun unregister(activity: Activity) {
    if (!initialized) return
    stop()
    Wearables.startUnregistration(activity)
  }

  override fun start(quality: GlassesQuality) {
    this.quality = quality
    wantStreaming = keepOn
    initialize()
    if (!initialized || session != null || opening) return
    if (Wearables.registrationState.value != RegistrationState.REGISTERED) {
      _state.update { it.copy(message = "Connect your glasses first: Settings → Connect glasses via Meta AI.") }
      return
    }
    if (keepOn) openSession() else _state.update { it.copy(message = null) }
  }

  override fun stop() {
    wantStreaming = false
    teardown()
  }

  private fun openSession() {
    if (opening || session != null) return
    opening = true
    openJob = scope.launch {
      try {
        if (!ensureCameraPermission()) {
          _state.update { it.copy(cameraPermission = false, message = "Camera access for the glasses was not allowed in Meta AI.") }
          return@launch
        }
        _state.update { it.copy(cameraPermission = true, stream = "starting", message = null) }
        Wearables.createSession(AutoDeviceSelector())
            .fold(
                onSuccess = { created ->
                  session = created
                  watchSession(created)
                  created.start()
                },
                onFailure = { error, _ -> _state.update { it.copy(stream = "idle", message = "Could not reach the glasses: ${error.description}") } },
            )
      } finally {
        opening = false
      }
    }
  }

  private suspend fun ensureCameraPermission(): Boolean {
    var status: PermissionStatus? = null
    Wearables.checkPermissionStatus(Permission.CAMERA)
        .onSuccess { status = it }
        .onFailure { error, _ -> Log.w(TAG, "Permission check failed: ${error.description}") }
    if (status == PermissionStatus.Granted) return true
    val launcher = permissionLauncher ?: return false
    val waiter = CompletableDeferred<Boolean>()
    permissionWaiter = waiter
    launcher.launch(Permission.CAMERA)
    return waiter.await()
  }

  private fun watchSession(s: DeviceSession) {
    sessionJobs += scope.launch { s.errors.collect { error -> _state.update { it.copy(message = error.description) } } }
    sessionJobs +=
        scope.launch {
          s.state.collect { sessionState ->
            when (sessionState) {
              DeviceSessionState.STARTED -> if (camera == null) attachCamera(s) else _state.update { it.copy(stream = "streaming") }
              DeviceSessionState.PAUSED -> _state.update { it.copy(stream = "paused") }
              DeviceSessionState.STOPPED -> {
                if (session === s) {
                  teardown()
                  if (wantStreaming) {
                    // Glasses folded, out of range, etc. Try again shortly.
                    scope.launch {
                      delay(4000)
                      if (wantStreaming && session == null) openSession()
                    }
                  }
                }
              }
              else -> Unit
            }
          }
        }
  }

  private fun attachCamera(s: DeviceSession) {
    val config =
        StreamConfiguration(
            videoQuality =
                when (quality) {
                  GlassesQuality.LOW -> VideoQuality.LOW
                  GlassesQuality.MEDIUM -> VideoQuality.MEDIUM
                  GlassesQuality.HIGH -> VideoQuality.HIGH
                },
            frameRate = 15,
            compressVideo = true,
        )
    s.addCamera(config)
        .fold(
            onSuccess = { added ->
              camera = added
              val stream = added.stream
              sessionJobs += scope.launch(frameDispatcher) { stream.videoStream.collect { frame -> onFrame(frame) } }
              sessionJobs += scope.launch { stream.state.collect { st -> _state.update { it.copy(stream = st.toString().lowercase()) } } }
              sessionJobs += scope.launch { stream.errorStream.collect { error -> _state.update { it.copy(message = error.description) } } }
              stream.start().onFailure { error, _ -> _state.update { it.copy(message = "Glasses video did not start: ${error.description}") } }
            },
            onFailure = { error, _ -> _state.update { it.copy(message = "Glasses camera unavailable: ${error.description}") } },
        )
  }

  private fun onFrame(frame: VideoFrame) {
    if (!frame.isCompressed) return
    val buffer = frame.buffer.duplicate()
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    lastFrameAt = SystemClock.elapsedRealtime()
    if (frame.width > 0 && frame.height > 0 && _videoSize.value != (frame.width to frame.height)) {
      _videoSize.value = frame.width to frame.height
    }
    grabber.offer(bytes, frame.presentationTimeUs, frame.width, frame.height)
    decoder.feed(bytes, frame.presentationTimeUs, frame.width, frame.height, previewSurface)
  }

  fun setPreviewSurface(surface: Surface?) {
    previewSurface = surface
    if (surface == null) decoder.release()
  }

  override suspend fun captureJpeg(maxEdge: Int, quality: Int, preferStill: Boolean): Pair<ByteArray, Bitmap>? =
      captureLock.withLock {
        if (keepOn) captureNow(maxEdge, quality, preferStill, 12_000)
        else withContext(Dispatchers.Main.immediate) { captureOnDemand(maxEdge, quality, preferStill) }
      }

  /**
   * Camera off between photos (saves the glasses' battery, and their light stays off): turn it on,
   * take one picture, and turn it off again a few seconds later.
   */
  private suspend fun captureOnDemand(maxEdge: Int, quality: Int, preferStill: Boolean): Pair<ByteArray, Bitmap>? {
    closeJob?.cancel()
    try {
      if (camera == null) {
        initialize()
        if (!initialized || Wearables.registrationState.value != RegistrationState.REGISTERED) {
          _state.update { it.copy(message = "Connect your glasses first: Settings → Connect glasses via Meta AI.") }
          return null
        }
        val began = SystemClock.elapsedRealtime()
        openSession()
        val ready = withTimeoutOrNull(7_000) { while (lastFrameAt < began) delay(100); true }
        if (ready == null) {
          teardown()
          return null
        }
        // Exposure settles over the first moment of video; a picture taken at once is often dark.
        if (!preferStill) delay(SETTLE_MS)
      }
      // The computer gives up after 15 s, so every step together has to stay under that.
      return captureNow(maxEdge, quality, preferStill, timeoutMs = if (preferStill) 6_000 else 4_500)
    } finally {
      // A short wait, so a second look straight after does not have to start again.
      closeJob =
          scope.launch {
            delay(4_000)
            if (!keepOn) teardown()
          }
    }
  }

  /**
   * A picture for Claude. Prefers the live video (instant, silent, works with the phone locked);
   * a still photo from the glasses is sharper but slow and plays the glasses' shutter sound, so
   * it is used only when asked for ([preferStill]) or when there is no usable video.
   */
  private suspend fun captureNow(maxEdge: Int, quality: Int, preferStill: Boolean, timeoutMs: Long): Pair<ByteArray, Bitmap>? {
    if (!preferStill && SystemClock.elapsedRealtime() - lastFrameAt < 3000) {
      // Decoded from the stream itself, so it does not depend on the preview being on screen.
      val decoded = withContext(Dispatchers.Default) { grabber.grab()?.takeUnless { ImageUtils.isBlank(it) } }
      if (decoded != null) return withContext(Dispatchers.Default) { encode(decoded, maxEdge, quality) }
      // The preview is black when the screen is off or it has not drawn yet; never send that.
      val onScreen = withContext(Dispatchers.Main) { runCatching { snapshot?.invoke() }.getOrNull() }
      if (onScreen != null && !ImageUtils.isBlank(onScreen)) return withContext(Dispatchers.Default) { encode(onScreen, maxEdge, quality) }
      Log.w(TAG, "No usable video frame; falling back to a still photo")
    }
    val stream = camera?.stream ?: return null
    val photo =
        withTimeoutOrNull(timeoutMs) {
          stream
              .capturePhoto()
              .fold(
                  onSuccess = { it },
                  onFailure = { error, _ ->
                    Log.w(TAG, "Glasses photo failed: ${error.description}")
                    null
                  },
              )
        } ?: return null
    return withContext(Dispatchers.Default) {
      val bitmap: Bitmap? =
          when (photo) {
            is PhotoData.Bitmap -> photo.bitmap
            is PhotoData.HEIC -> {
              val buffer = photo.data.duplicate()
              buffer.rewind()
              val bytes = ByteArray(buffer.remaining())
              buffer.get(bytes)
              decodeUpright(bytes)
            }
            else -> null
          }
      bitmap?.let { encode(portrait(it), maxEdge, quality) }
    }
  }

  /**
   * HEIC from the glasses carries its rotation in EXIF, which BitmapFactory ignores (photos came
   * out sideways). ImageDecoder applies it.
   */
  private fun decodeUpright(bytes: ByteArray): Bitmap? =
      runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
              decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
          }
          .onFailure { Log.w(TAG, "ImageDecoder failed; decoding without rotation", it) }
          .getOrNull() ?: BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

  /**
   * The glasses are worn upright and their video is portrait, but stills can arrive in the
   * sensor's landscape orientation with nothing saying so. Turn those a quarter clockwise,
   * which is how they came out in field tests.
   */
  private fun portrait(bitmap: Bitmap): Bitmap {
    val video = _videoSize.value
    val videoPortrait = video == null || video.second >= video.first
    return if (videoPortrait && bitmap.width > bitmap.height) ImageUtils.uprightScaled(bitmap, 90, 0) else bitmap
  }

  private fun encode(bitmap: Bitmap, maxEdge: Int, quality: Int): Pair<ByteArray, Bitmap> {
    val scaled = ImageUtils.scaleToLongEdge(bitmap, maxEdge)
    return ImageUtils.toJpeg(scaled, quality) to ImageUtils.thumbnail(scaled)
  }

  private fun teardown() {
    openJob?.cancel()
    openJob = null
    sessionJobs.forEach { it.cancel() }
    sessionJobs.clear()
    runCatching { camera?.stop() }
    camera = null
    runCatching { session?.stop() }
    session = null
    decoder.release()
    grabber.clear()
    lastFrameAt = 0L
    _state.update { it.copy(stream = "idle") }
  }

  private fun RegistrationState.label(): String =
      when (this) {
        RegistrationState.REGISTERED -> "registered"
        RegistrationState.REGISTERING -> "registering"
        RegistrationState.AVAILABLE -> "available"
        RegistrationState.UNAVAILABLE -> "unavailable"
        RegistrationState.UNREGISTERING -> "unregistering"
        else -> toString().lowercase()
      }

  companion object {
    private const val TAG = "MetaGlassesSource"
    /** How long the video runs before an on-demand picture is taken from it. */
    private const val SETTLE_MS = 1_000L
  }
}
