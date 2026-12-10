package com.visionclaude.android

import android.app.Application
import com.visionclaude.android.session.SessionController

class VisionClaudeApp : Application() {
  lateinit var controller: SessionController
    private set

  override fun onCreate() {
    super.onCreate()
    controller = SessionController(this)
  }
}
