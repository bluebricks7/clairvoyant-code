package io.github.bluebricks7.clairvoyant.camera

import android.graphics.Bitmap
import android.graphics.Matrix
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

  /** A small copy for the chat history. */
  fun thumbnail(bitmap: Bitmap, edge: Int = 320): Bitmap = scaleToLongEdge(bitmap, edge)
}
