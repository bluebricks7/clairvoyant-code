package io.github.bluebricks7.clairvoyant.glasses

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Turns the glasses' compressed video into a still picture on demand, without the on-screen
 * preview. The preview only decodes while it is visible, so with the phone locked or in a
 * pocket a screenshot of it is black. This keeps the frames since the last keyframe and,
 * when a photo is wanted, decodes them into the newest picture. No shutter sound, no delay
 * waiting for the glasses.
 *
 * Thread-safe. [offer] is cheap (copies a reference); [grab] blocks for the decode, so call it
 * off the main thread and off the thread that delivers frames.
 */
class HevcFrameGrabber {
  private class Frame(val data: ByteArray, val ptsUs: Long)

  private val lock = Any()
  private val parameterSets = HevcParameterSets()
  private val gop = ArrayList<Frame>()
  private var gopBytes = 0
  private var width = 0
  private var height = 0

  fun offer(data: ByteArray, presentationTimeUs: Long, width: Int, height: Int) {
    val keyFrame = Hevc.isKeyFrame(data)
    synchronized(lock) {
      parameterSets.offer(data)
      if (keyFrame) {
        gop.clear()
        gopBytes = 0
      } else if (gop.isEmpty()) {
        return // nothing to decode from until the first keyframe
      }
      // Past the cap the picture goes stale rather than memory growing without end.
      if (gop.size >= MAX_FRAMES || gopBytes + data.size > MAX_BYTES) return
      gop += Frame(data, presentationTimeUs)
      gopBytes += data.size
      if (width > 0 && height > 0) {
        this.width = width
        this.height = height
      }
    }
  }

  fun clear() {
    synchronized(lock) {
      gop.clear()
      gopBytes = 0
    }
  }

  /** Decodes the newest frame, or null when there is nothing to decode or the decoder fails. */
  fun grab(timeoutMs: Long = 1_500): Bitmap? {
    val frames: List<Frame>
    val csd: ByteArray
    val w: Int
    val h: Int
    synchronized(lock) {
      if (gop.isEmpty()) return null
      csd = parameterSets.complete() ?: return null
      frames = ArrayList(gop)
      w = width
      h = height
    }
    val started = SystemClock.elapsedRealtime()
    var codec: MediaCodec? = null
    return try {
      val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, w.coerceAtLeast(16), h.coerceAtLeast(16))
      format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
      format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
      val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
      codec = c
      c.configure(format, null, null, 0)
      c.start()
      decodeNewest(c, frames, started + timeoutMs)
    } catch (e: Exception) {
      Log.w(TAG, "Could not decode a glasses frame", e)
      null
    } finally {
      codec?.let {
        runCatching { it.stop() }
        runCatching { it.release() }
      }
      Log.d(TAG, "grab took ${SystemClock.elapsedRealtime() - started} ms for ${frames.size} frames")
    }
  }

  private fun decodeNewest(c: MediaCodec, frames: List<Frame>, deadline: Long): Bitmap? {
    val lastPts = frames.last().ptsUs
    val info = MediaCodec.BufferInfo()
    var next = 0
    var eosQueued = false
    var newest: Bitmap? = null
    while (SystemClock.elapsedRealtime() < deadline) {
      if (!eosQueued) {
        val inputIndex = c.dequeueInputBuffer(2_000)
        if (inputIndex >= 0) {
          val input = c.getInputBuffer(inputIndex)
          if (next < frames.size) {
            val frame = frames[next++]
            if (input != null && input.capacity() >= frame.data.size) {
              input.clear()
              input.put(frame.data)
              c.queueInputBuffer(inputIndex, 0, frame.data.size, frame.ptsUs, 0)
            } else {
              c.queueInputBuffer(inputIndex, 0, 0, frame.ptsUs, 0)
            }
          } else {
            c.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            eosQueued = true
          }
        }
      }
      val outputIndex = c.dequeueOutputBuffer(info, 2_000)
      if (outputIndex >= 0) {
        val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        // Only convert the picture we want; converting every frame would waste the time saved.
        if (info.size > 0 && info.presentationTimeUs >= lastPts) {
          c.getOutputImage(outputIndex)?.use { image -> newest = imageToBitmap(image) ?: newest }
        }
        c.releaseOutputBuffer(outputIndex, false)
        if (newest != null || isEos) break
      }
    }
    return newest
  }

  companion object {
    private const val TAG = "HevcFrameGrabber"
    /** About 20 s at 15 fps: well beyond a normal keyframe interval. */
    private const val MAX_FRAMES = 300
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** YUV_420_888 decoder output → Bitmap, through NV21 and the platform JPEG encoder. */
    fun imageToBitmap(image: Image): Bitmap? {
      if (image.format != ImageFormat.YUV_420_888 || image.planes.size < 3) return null
      val crop = image.cropRect
      val w = crop.width() and 1.inv()
      val h = crop.height() and 1.inv()
      if (w <= 0 || h <= 0) return null
      val nv21 = ByteArray(w * h * 3 / 2)

      val y = image.planes[0]
      val yBuf = y.buffer
      var pos = 0
      for (row in 0 until h) {
        val base = (crop.top + row) * y.rowStride + crop.left * y.pixelStride
        if (y.pixelStride == 1) {
          yBuf.position(base)
          yBuf.get(nv21, pos, w)
          pos += w
        } else {
          for (col in 0 until w) nv21[pos++] = yBuf.get(base + col * y.pixelStride)
        }
      }

      val u = image.planes[1]
      val v = image.planes[2]
      val uBuf = u.buffer
      val vBuf = v.buffer
      for (row in 0 until h / 2) {
        val r = crop.top / 2 + row
        for (col in 0 until w / 2) {
          val cIdx = crop.left / 2 + col
          nv21[pos++] = vBuf.get(r * v.rowStride + cIdx * v.pixelStride)
          nv21[pos++] = uBuf.get(r * u.rowStride + cIdx * u.pixelStride)
        }
      }

      val jpeg =
          ByteArrayOutputStream(w * h / 4).use { out ->
            if (!YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 92, out)) return null
            out.toByteArray()
          }
      return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    }
  }
}
