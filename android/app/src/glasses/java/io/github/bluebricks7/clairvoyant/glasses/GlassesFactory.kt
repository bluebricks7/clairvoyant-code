package io.github.bluebricks7.clairvoyant.glasses

import android.app.Application
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Glasses build: Meta Wearables Device Access Toolkit. */
object GlassesFactory {
  fun create(app: Application): GlassesSource = MetaGlassesSource(app)
}

private fun MetaGlassesSource?.keepOnOrFalse() = this?.keepOn ?: false

/** Live view from the glasses, decoded from the HEVC stream onto a TextureView. */
@Composable
fun GlassesPreview(source: GlassesSource, modifier: Modifier = Modifier) {
  val meta = source as? MetaGlassesSource
  val state by source.state.collectAsStateWithLifecycle()
  Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
    if (meta != null) {
      val size by meta.videoSize.collectAsStateWithLifecycle()
      val ratio = size?.let { (w, h) -> w.toFloat() / h.toFloat() } ?: (9f / 16f)
      AndroidView(
          factory = { context ->
            TextureView(context).apply {
              surfaceTextureListener =
                  object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null

                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                      val created = Surface(texture)
                      surface = created
                      meta.setPreviewSurface(created)
                      meta.snapshot = { this@apply.bitmap }
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                      meta.snapshot = null
                      meta.setPreviewSurface(null)
                      surface?.release()
                      surface = null
                      return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                  }
            }
          },
          modifier = Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true),
      )
      DisposableEffect(meta) {
        onDispose {
          meta.snapshot = null
          meta.setPreviewSurface(null)
        }
      }
    }
    if (state.stream != "streaming") {
      val text =
          when {
            state.registration != "registered" -> "Glasses not connected.\nSettings → Connect glasses via Meta AI."
            !state.deviceConnected -> "Looking for your glasses…\nPower them on and unfold them."
            !meta.keepOnOrFalse() && state.stream == "idle" -> "Camera off. It comes on for a few seconds when Claude needs a photo."
            state.stream == "paused" -> "Glasses paused the video (tap or put them back on)."
            else -> "Starting the glasses camera…"
          }
      Text(
          (state.message?.let { "$it\n\n" } ?: "") + text,
          color = Color.White,
          textAlign = TextAlign.Center,
          fontSize = 13.sp,
          modifier = Modifier.padding(20.dp).background(Color(0x99000000)).padding(10.dp),
      )
    }
  }
}
