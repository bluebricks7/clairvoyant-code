package io.github.bluebricks7.clairvoyant.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object ImageUtils {
  /** Rotates upright and scales so the long edge is at most [maxEdge]. */
  fun uprightScaled(source: Bitmap, rotationDegrees: Int, maxEdge: Int): Bitmap {
    val longEdge = max(source.width, source.height)
    val scale = if (maxEdge in 1 until longEdge) maxEdge.toFloat() / longEdge else 1f
    if (rotationDegrees % 360 == 0 && scale == 1f) return source
    val matrix =
        Matrix().apply {
          if (scale != 1f) postScale(scale, scale)
          if (rotationDegrees % 360 != 0) postRotate(rotationDegrees.toFloat())
        }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
  }

  fun scaleToLongEdge(source: Bitmap, maxEdge: Int): Bitmap {
    val longEdge = max(source.width, source.height)
    if (maxEdge <= 0 || longEdge <= maxEdge) return source
    val scale = maxEdge.toFloat() / longEdge
    return Bitmap.createScaledBitmap(source, (source.width * scale).roundToInt().coerceAtLeast(1), (source.height * scale).roundToInt().coerceAtLeast(1), true)
  }

  fun toJpeg(bitmap: Bitmap, quality: Int): ByteArray =
      ByteArrayOutputStream(256 * 1024).use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 100), out)
        out.toByteArray()
      }

  /**
   * True when the picture is (nearly) all black, such as a video preview captured while the
   * screen was off. Samples a 16×16 grid, so it is cheap.
   */
  fun isBlank(bitmap: Bitmap, threshold: Int = 10): Boolean {
    if (bitmap.width <= 0 || bitmap.height <= 0) return true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) return false
    val pixels = IntArray(GRID * GRID)
    for (gy in 0 until GRID) {
      for (gx in 0 until GRID) {
        val x = ((gx + 0.5f) * bitmap.width / GRID).toInt().coerceIn(0, bitmap.width - 1)
        val y = ((gy + 0.5f) * bitmap.height / GRID).toInt().coerceIn(0, bitmap.height - 1)
        pixels[gy * GRID + gx] = bitmap.getPixel(x, y)
      }
    }
    return isBlank(pixels, threshold)
  }

  /** [isBlank] on ARGB pixels; separate so it can be unit-tested without Android. */
  fun isBlank(argb: IntArray, threshold: Int = 10): Boolean =
      argb.all { p -> (p shr 16 and 0xFF) <= threshold && (p shr 8 and 0xFF) <= threshold && (p and 0xFF) <= threshold }

  private const val GRID = 16

  /** A small copy for the chat history. */
  fun thumbnail(bitmap: Bitmap, edge: Int = 320): Bitmap = scaleToLongEdge(bitmap, edge)
}
