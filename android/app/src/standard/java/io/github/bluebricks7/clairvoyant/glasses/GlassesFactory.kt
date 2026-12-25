package io.github.bluebricks7.clairvoyant.glasses

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bluebricks7.clairvoyant.data.GlassesQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Standard build: no Meta SDK, so glasses are not available. */
object GlassesFactory {
  fun create(app: Application): GlassesSource = NoGlasses
}

private object NoGlasses : GlassesSource {
  private val _state =
      MutableStateFlow(GlassesState(message = "Glasses support is in the \"glasses\" build of the app."))

  override val isSupported = false
  override var keepOn = false
  override val state: StateFlow<GlassesState> = _state.asStateFlow()

  override fun attach(activity: ComponentActivity) = Unit

  override fun initialize() = Unit

  override fun register(activity: Activity) = Unit

  override fun unregister(activity: Activity) = Unit

  override fun start(quality: GlassesQuality) = Unit

  override fun stop() = Unit

  override suspend fun captureJpeg(maxEdge: Int, quality: Int, preferStill: Boolean): Pair<ByteArray, Bitmap>? = null
}

@Composable
fun GlassesPreview(source: GlassesSource, modifier: Modifier = Modifier) {
  Box(modifier, contentAlignment = Alignment.Center) {
    Text(
        "This build supports the phone camera only.\nInstall the \"glasses\" APK for Meta Ray-Ban glasses.",
        color = Color.White,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(24.dp),
    )
  }
}
