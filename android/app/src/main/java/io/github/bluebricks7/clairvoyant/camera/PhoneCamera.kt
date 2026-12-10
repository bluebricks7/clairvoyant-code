package io.github.bluebricks7.clairvoyant.camera

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class DetectedCode(val format: String, val value: String, val at: Long = System.currentTimeMillis())

/**
 * The phone's back camera through CameraX. Frames are only converted when a photo is
 * actually needed (when you speak), so the camera costs little battery while idle.
 * ML Kit scans QR codes and barcodes on-device when [scanCodes] is on.
 */
class PhoneCamera(private val context: Context) {
  private val executor: ExecutorService = Executors.newSingleThreadExecutor()
  private val pendingCapture = AtomicReference<CompletableDeferred<Pair<Bitmap, Int>>?>(null)
  private val scanner: BarcodeScanner =
      BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build())

  @Volatile var scanCodes: Boolean = false
  @Volatile private var scanBusy = false
  @Volatile private var lastScanAt = 0L
  private var lastCodeValue: String? = null
  private var lastCodeAt = 0L

  private val _codes = MutableSharedFlow<DetectedCode>(extraBufferCapacity = 8)
  val codes: SharedFlow<DetectedCode> = _codes.asSharedFlow()

  private val _running = MutableStateFlow(false)
  val running: StateFlow<Boolean> = _running.asStateFlow()

  private var provider: ProcessCameraProvider? = null

  fun bind(owner: LifecycleOwner, previewView: PreviewView) {
    val future = ProcessCameraProvider.getInstance(context)
    future.addListener(
        {
          try {
            val cameraProvider = future.get()
            provider = cameraProvider
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val analysis =
                ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                            )
                            .build(),
                    )
                    .build()
            analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            _running.value = true
          } catch (e: Exception) {
            Log.e(TAG, "Camera bind failed", e)
            _running.value = false
          }
        },
        ContextCompat.getMainExecutor(context),
    )
  }

  fun unbind() {
    runCatching { provider?.unbindAll() }
    _running.value = false
    pendingCapture.getAndSet(null)?.cancel()
  }

  /** Grabs the next camera frame as an upright JPEG, or null if the camera is not running. */
  suspend fun captureJpeg(maxEdge: Int, quality: Int, timeoutMs: Long = 1500): Pair<ByteArray, Bitmap>? {
    if (!_running.value) return null
    val request = CompletableDeferred<Pair<Bitmap, Int>>()
    pendingCapture.getAndSet(request)?.cancel()
    val (raw, rotation) = withTimeoutOrNull(timeoutMs) { request.await() } ?: return null
    return withContext(Dispatchers.Default) {
      val upright = ImageUtils.uprightScaled(raw, rotation, maxEdge)
      ImageUtils.toJpeg(upright, quality) to ImageUtils.thumbnail(upright)
    }
  }

  @OptIn(ExperimentalGetImage::class)
  private fun analyze(proxy: ImageProxy) {
    val rotation = proxy.imageInfo.rotationDegrees
    pendingCapture.getAndSet(null)?.let { request ->
      try {
        request.complete(proxy.toBitmap() to rotation)
      } catch (e: Exception) {
        request.completeExceptionally(e)
      }
    }

    val now = SystemClock.elapsedRealtime()
    val media = proxy.image
    if (scanCodes && !scanBusy && now - lastScanAt > 450 && media != null) {
      scanBusy = true
      lastScanAt = now
      scanner
          .process(InputImage.fromMediaImage(media, rotation))
          .addOnSuccessListener { barcodes -> barcodes.firstOrNull { !it.rawValue.isNullOrEmpty() }?.let(::onBarcode) }
          .addOnCompleteListener {
            scanBusy = false
            proxy.close()
          }
      return // closed by the listener above
    }
    proxy.close()
  }

  private fun onBarcode(barcode: Barcode) {
    val value = barcode.rawValue ?: return
    val now = System.currentTimeMillis()
    if (value == lastCodeValue && now - lastCodeAt < 3000) return
    lastCodeValue = value
    lastCodeAt = now
    _codes.tryEmit(DetectedCode(formatName(barcode.format), value, now))
  }

  private fun formatName(format: Int): String =
      when (format) {
        Barcode.FORMAT_QR_CODE -> "QR"
        Barcode.FORMAT_EAN_13 -> "EAN-13"
        Barcode.FORMAT_EAN_8 -> "EAN-8"
        Barcode.FORMAT_UPC_A -> "UPC-A"
        Barcode.FORMAT_UPC_E -> "UPC-E"
        Barcode.FORMAT_CODE_128 -> "Code 128"
        Barcode.FORMAT_CODE_39 -> "Code 39"
        Barcode.FORMAT_PDF417 -> "PDF417"
        Barcode.FORMAT_AZTEC -> "Aztec"
        Barcode.FORMAT_DATA_MATRIX -> "Data Matrix"
        else -> "barcode"
      }

  fun close() {
    unbind()
    scanner.close()
    executor.shutdown()
  }

  companion object {
    private const val TAG = "PhoneCamera"
  }
}
