package io.github.bluebricks7.clairvoyant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.bluebricks7.clairvoyant.data.PairingParser
import io.github.bluebricks7.clairvoyant.net.LinkState
import io.github.bluebricks7.clairvoyant.ui.MainScreen
import io.github.bluebricks7.clairvoyant.ui.SettingsScreen
import io.github.bluebricks7.clairvoyant.ui.ClairvoyantTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  private val controller by lazy { (application as ClairvoyantApp).controller }
  private var afterBluetooth: (() -> Unit)? = null

  private val corePermissions =
      registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        controller.onPermissionsChanged()
        if (controller.settings.current.isPaired) controller.connect()
      }

  private val bluetoothPermission =
      registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        controller.onPermissionsChanged()
        val next = afterBluetooth
        afterBluetooth = null
        if (granted) next?.invoke()
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    controller.glasses.attach(this)
    handleIntent(intent)

    setContent {
      ClairvoyantTheme {
        var screen by rememberSaveable { mutableStateOf("main") }
        BackHandler(enabled = screen != "main") { screen = "main" }
        if (screen == "settings") {
          SettingsScreen(controller, onBack = { screen = "main" }, onRequestBluetooth = ::withBluetooth)
        } else {
          MainScreen(controller, onOpenSettings = { screen = "settings" }, onRequestPermissions = ::requestCorePermissions)
        }
      }
    }

    // Keep the screen on during a session if the setting is enabled.
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        combine(controller.link, controller.settings.state) { link, s -> link != LinkState.DISCONNECTED && s.keepScreenOn }
            .collect { keepOn ->
              if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
              else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
      }
    }
  }

  override fun onStart() {
    super.onStart()
    if (missing(corePermissionList()).isNotEmpty()) requestCorePermissions()
    controller.onAppForeground()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntent(intent)
  }

  private fun handleIntent(intent: Intent?) {
    val data = intent?.dataString ?: return
    PairingParser.parse(data)?.let { controller.pair(it) }
  }

  private fun corePermissionList(): List<String> =
      buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
      }

  private fun missing(perms: List<String>) =
      perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

  private fun requestCorePermissions() {
    val needed = missing(corePermissionList())
    if (needed.isNotEmpty()) corePermissions.launch(needed.toTypedArray())
  }

  /** Runs [then] once the Bluetooth permission (Android 12+) is granted. */
  private fun withBluetooth(then: () -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
      then()
      return
    }
    afterBluetooth = then
    bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
  }
}
