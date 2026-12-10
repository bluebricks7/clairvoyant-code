package io.github.bluebricks7.clairvoyant.glasses

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Decodes the glasses' compressed (HEVC) video onto a Surface for the live preview.
 * Thread-safe; any decoder error just drops the preview until the next keyframe.
 */
class HevcSurfaceDecoder {
  private val lock = Any()
  private val parameterSets = HevcParameterSets()
  private var codec: MediaCodec? = null
  private var codecSurface: Surface? = null

  fun feed(data: ByteArray, presentationTimeUs: Long, width: Int, height: Int, surface: Surface?) {
    synchronized(lock) {
      parameterSets.offer(data)
      if (surface == null || !surface.isValid) {
        releaseLocked()
        return
      }
      if (codec != null && codecSurface !== surface) releaseLocked()
      if (codec == null) {
        val csd = parameterSets.complete() ?: return
        if (!Hevc.isKeyFrame(data)) return
        try {
          val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width.coerceAtLeast(16), height.coerceAtLeast(16))
          format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
          val created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
          created.configure(format, surface, null, 0)
          created.start()
          codec = created
          codecSurface = surface
        } catch (e: Exception) {
          Log.w(TAG, "Could not start HEVC decoder", e)
          releaseLocked()
          return
        }
      }
      val c = codec ?: return
      try {
        val inputIndex = c.dequeueInputBuffer(5_000)
        if (inputIndex >= 0) {
          val input = c.getInputBuffer(inputIndex)
          if (input != null && input.capacity() >= data.size) {
            input.clear()
            input.put(data)
            c.queueInputBuffer(inputIndex, 0, data.size, presentationTimeUs, 0)
          } else {
            c.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, 0)
          }
        }
        val info = MediaCodec.BufferInfo()
        for (i in 0 until 8) {
          val outputIndex = c.dequeueOutputBuffer(info, 0)
          if (outputIndex >= 0) c.releaseOutputBuffer(outputIndex, true)
          else if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
        }
      } catch (e: Exception) {
        Log.w(TAG, "HEVC decode error; waiting for the next keyframe", e)
        releaseLocked()
      }
    }
  }

  fun release() {
    synchronized(lock) { releaseLocked() }
  }

  private fun releaseLocked() {
    codec?.let {
      runCatching { it.stop() }
      runCatching { it.release() }
    }
    codec = null
    codecSurface = null
  }

  companion object {
    private const val TAG = "HevcSurfaceDecoder"
  }
}
