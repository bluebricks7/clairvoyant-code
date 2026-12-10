package io.github.bluebricks7.clairvoyant

import android.app.Application
import io.github.bluebricks7.clairvoyant.session.SessionController

class ClairvoyantApp : Application() {
  lateinit var controller: SessionController
    private set

  override fun onCreate() {
    super.onCreate()
    controller = SessionController(this)
  }
}
