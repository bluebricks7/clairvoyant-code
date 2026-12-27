package io.github.bluebricks7.clairvoyant.ui

import android.Manifest
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.bluebricks7.clairvoyant.camera.DetectedCode
import io.github.bluebricks7.clairvoyant.camera.PhoneCamera
import io.github.bluebricks7.clairvoyant.data.AppSettings
import io.github.bluebricks7.clairvoyant.data.FrameSourceKind
import io.github.bluebricks7.clairvoyant.glasses.GlassesPreview
import io.github.bluebricks7.clairvoyant.net.LinkState
import io.github.bluebricks7.clairvoyant.session.Phase
import io.github.bluebricks7.clairvoyant.session.SessionController
import io.github.bluebricks7.clairvoyant.session.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(controller: SessionController, onOpenSettings: () -> Unit, onRequestPermissions: () -> Unit) {
  val ui by controller.ui.collectAsStateWithLifecycle()
  val link by controller.link.collectAsStateWithLifecycle()
  val settings by controller.settings.state.collectAsStateWithLifecycle()
  val modes by controller.modes.modes.collectAsStateWithLifecycle()
  val level by controller.speechIn.level.collectAsStateWithLifecycle()
  val permissionsVersion by controller.permissionsVersion.collectAsStateWithLifecycle()
  val hasCamera = remember(permissionsVersion) { controller.hasPermission(Manifest.permission.CAMERA) }
  val hasMic = remember(permissionsVersion) { controller.hasPermission(Manifest.permission.RECORD_AUDIO) }
  var typed by rememberSaveable { mutableStateOf("") }
  val listState = rememberLazyListState()
  val visibleModes = modes.filter { it.id !in settings.hiddenModeIds }
  val activeMode = modes.firstOrNull { it.id == settings.activeModeId } ?: modes.first()

  val itemCount = (if (ui.transcript.isEmpty()) 1 else 0) + ui.transcript.size + (if (ui.phase == Phase.THINKING) 1 else 0)
  LaunchedEffect(itemCount) {
    if (itemCount > 0) listState.animateScrollToItem(itemCount - 1)
  }

  fun sendTyped() {
    val text = typed.trim()
    if (text.isNotEmpty()) {
      controller.sendMessage(text)
      typed = ""
    }
  }

  Scaffold(
      containerColor = MaterialTheme.colorScheme.background,
      topBar = {
        TopAppBar(
            title = {
              Column {
                Text("Clairvoyant", fontWeight = FontWeight.Bold, color = Accent, fontSize = 20.sp)
                ConnectionLine(link, ui, settings)
              }
            },
            actions = {
              val glasses = settings.frameSource == FrameSourceKind.GLASSES
              TextButton(onClick = { controller.setFrameSource(if (glasses) FrameSourceKind.PHONE else FrameSourceKind.GLASSES) }) {
                Icon(if (glasses) Icons.Filled.Visibility else Icons.Filled.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (glasses) "Glasses camera" else "Phone camera")
              }
              IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
      },
      bottomBar = {
        Column(
            Modifier.fillMaxWidth()
                .background(Color(0xFF0E0E10))
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          if (ui.partialSpeech.isNotBlank()) {
            Text(
                "“${ui.partialSpeech}”",
                fontStyle = FontStyle.Italic,
                color = AccentSoft,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            )
          }
          Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Type, or tap the mic") },
                maxLines = 3,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { sendTyped() }),
            )
            if (typed.isNotBlank()) {
              IconButton(onClick = { sendTyped() }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Accent) }
            } else {
              IconButton(onClick = { controller.sendMessage("", attach = true) }) {
                Icon(Icons.Filled.CameraAlt, contentDescription = "Send a photo", tint = AccentSoft)
              }
            }
            Spacer(Modifier.width(6.dp))
            MicButton(ui.phase, level, enabled = link == LinkState.CONNECTED) {
              if (!hasMic) onRequestPermissions() else controller.micPressed()
            }
          }
          Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = settings.handsFree,
                onClick = {
                  val next = !settings.handsFree
                  controller.settings.update { it.copy(handsFree = next) }
                  if (!next) controller.stopListening()
                },
                label = { Text(if (settings.wakeWord) "Hey Claude" else "Hands-free") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF3A1F0E), selectedLabelColor = AccentSoft),
            )
            Spacer(Modifier.width(10.dp))
            Text(phaseLabel(ui), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      },
  ) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
      Box(
          Modifier.fillMaxWidth()
              .aspectRatio(4f / 3f)
              .padding(horizontal = 12.dp)
              .clip(RoundedCornerShape(16.dp))
              .background(Color.Black),
      ) {
        when {
          settings.frameSource == FrameSourceKind.GLASSES -> GlassesPreview(controller.glasses, Modifier.fillMaxSize())
          hasCamera -> CameraPreview(controller.phoneCamera, Modifier.fillMaxSize())
          else ->
              Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Clairvoyant needs the camera to see what you see.", textAlign = TextAlign.Center)
                TextButton(onClick = onRequestPermissions) { Text("Allow camera and microphone") }
              }
        }
        FlashOverlay(ui.flash)
        PhasePill(ui.phase, ui.bluetoothMic, Modifier.align(Alignment.TopStart).padding(10.dp))
        if (!settings.isPaired) PairingOverlay(settings.frameSource == FrameSourceKind.PHONE, Modifier.align(Alignment.Center))
        ui.codeToast?.let { code ->
          CodeToast(code, onAccept = controller::acceptToast, onDismiss = controller::dismissToast, modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp))
        }
      }

      LazyRow(
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        items(visibleModes, key = { it.id }) { mode ->
          FilterChip(
              selected = mode.id == activeMode.id,
              onClick = { controller.selectMode(mode.id) },
              label = { Text(mode.name) },
              leadingIcon = { Icon(modeIcon(mode.icon), contentDescription = null, modifier = Modifier.size(16.dp), tint = Color(mode.color)) },
          )
        }
      }
      LazyRow(
          contentPadding = PaddingValues(horizontal = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        items(activeMode.quickActions) { action ->
          SuggestionChip(onClick = { controller.sendMessage(action) }, label = { Text(action, fontSize = 12.sp) }, enabled = link == LinkState.CONNECTED)
        }
      }

      ui.permission?.let { prompt -> PermissionCard(prompt) { allow -> controller.answerPermission(allow) } }
      ui.banner?.let { text -> Banner(text) { controller.dismissBanner() } }

      LazyColumn(
          state = listState,
          modifier = Modifier.weight(1f).fillMaxWidth(),
          contentPadding = PaddingValues(12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (ui.transcript.isEmpty()) item { EmptyHint(settings.isPaired) }
        items(ui.transcript, key = { it.key }) { item -> ChatBubble(item) }
        if (ui.phase == Phase.THINKING) {
          item {
            Row(verticalAlignment = Alignment.CenterVertically) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Accent)
              Spacer(Modifier.width(8.dp))
              Text(ui.thinkingText ?: "Claude is thinking…", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ConnectionLine(link: LinkState, ui: UiState, settings: AppSettings) {
  val (color, text) =
      when {
        !settings.isPaired -> Warn to "Not paired"
        link == LinkState.CONNECTED && ui.claudeConnected -> Ok to "${settings.serverName.ifBlank { settings.host }} · Claude ready"
        link == LinkState.CONNECTED -> Warn to "${settings.serverName.ifBlank { settings.host }} · waiting for Claude"
        link == LinkState.CONNECTING -> Warn to "Connecting…"
        else -> Bad to "Offline"
      }
  Row(verticalAlignment = Alignment.CenterVertically) {
    StatusDot(color)
    Spacer(Modifier.width(6.dp))
    Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
  }
}

@Composable
fun CameraPreview(camera: PhoneCamera, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  val previewView =
      remember {
        PreviewView(context).apply {
          scaleType = PreviewView.ScaleType.FILL_CENTER
          implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
      }
  AndroidView(factory = { previewView }, modifier = modifier)
  DisposableEffect(owner, previewView) {
    camera.bind(owner, previewView)
    onDispose { camera.unbind() }
  }
}

@Composable
private fun FlashOverlay(flash: Long) {
  val alpha = remember { Animatable(0f) }
  LaunchedEffect(flash) {
    if (flash > 0) {
      alpha.snapTo(0.55f)
      alpha.animateTo(0f, tween(350))
    }
  }
  if (alpha.value > 0f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = alpha.value)))
}

@Composable
private fun PhasePill(phase: Phase, bluetoothMic: String?, modifier: Modifier = Modifier) {
  val (color, label) =
      when (phase) {
        Phase.LISTENING -> Accent to (if (bluetoothMic != null) "Listening · $bluetoothMic" else "Listening")
        Phase.SENDING -> AccentSoft to "Looking"
        Phase.THINKING -> Warn to "Thinking"
        Phase.SPEAKING -> Ok to "Speaking"
        Phase.IDLE -> return
      }
  Row(
      modifier.clip(RoundedCornerShape(50)).background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    StatusDot(color)
    Spacer(Modifier.width(6.dp))
    Text(label, fontSize = 12.sp, color = Color.White)
  }
}

@Composable
private fun PairingOverlay(phoneCamera: Boolean, modifier: Modifier = Modifier) {
  Column(
      modifier.padding(20.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xCC000000)).padding(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text("Pair with your computer", fontWeight = FontWeight.Bold, color = AccentSoft)
    Text(
        if (phoneCamera) "Open the Clairvoyant dashboard on your computer (it opens when the server starts, or go to http://localhost:18790) and point this camera at its QR code."
        else "Switch to the phone camera (top right) to scan the pairing QR code, or enter it in Settings.",
        textAlign = TextAlign.Center,
        fontSize = 13.sp,
        color = Color.White,
    )
  }
}

@Composable
private fun CodeToast(code: DetectedCode, onAccept: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
  Row(
      modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xE6151518)).border(1.dp, Accent, RoundedCornerShape(12.dp)).padding(start = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
      Text(if (code.format == "pairing") "New pairing code" else "${code.format} code", fontSize = 11.sp, color = Accent)
      Text(code.value, fontSize = 13.sp, maxLines = 2, color = Color.White)
    }
    TextButton(onClick = onAccept) { Text(if (code.format == "pairing") "Use" else "Ask Claude") }
    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Dismiss") }
  }
}

@Composable
private fun Banner(text: String, onDismiss: () -> Unit) {
  Row(
      Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF241D07)).clickable(onClick = onDismiss).padding(10.dp),
      verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, color = Color(0xFFF5DF8A), fontSize = 13.sp, modifier = Modifier.weight(1f))
    Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = Color(0xFFF5DF8A), modifier = Modifier.size(16.dp))
  }
}

@Composable
private fun EmptyHint(paired: Boolean) {
  Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    if (paired) {
      Text("Try: “What am I looking at?”", color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text("or “Read this label”, “Email this to me”…", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    } else {
      Text("1. On your computer run scripts/setup, then scripts/start", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
      Text("2. Scan the QR code on the dashboard with this camera", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
  }
}

@Composable
private fun MicButton(phase: Phase, level: Float, enabled: Boolean, onClick: () -> Unit) {
  val listening = phase == Phase.LISTENING
  val background =
      when {
        !enabled -> Color(0xFF2A2A2E)
        listening -> Accent
        phase == Phase.SPEAKING -> Color(0xFF1F3A2A)
        else -> Color(0xFF3A1F0E)
      }
  Box(
      Modifier.size(58.dp)
          .scale(if (listening) 1f + level * 0.18f else 1f)
          .clip(CircleShape)
          .background(background)
          .clickable(enabled = enabled, onClick = onClick),
      contentAlignment = Alignment.Center,
  ) {
    when (phase) {
      Phase.THINKING, Phase.SENDING -> CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.dp, color = AccentSoft)
      Phase.SPEAKING -> Icon(Icons.Filled.Stop, contentDescription = "Stop and talk", tint = Ok)
      else ->
          Icon(
              if (enabled) Icons.Filled.Mic else Icons.Filled.MicOff,
              contentDescription = if (listening) "Finish speaking" else "Talk",
              tint = if (listening) Color(0xFF1A0E05) else AccentSoft,
              modifier = Modifier.size(28.dp),
          )
    }
  }
}

private fun phaseLabel(ui: UiState): String =
    when (ui.phase) {
      Phase.IDLE -> if (ui.waitingForWake) "Say \"Hey Claude\" · ${if (ui.wakeMic != null) "glasses mic" else "phone mic"}" else "Tap the mic and speak"
      Phase.LISTENING -> "Listening… tap to finish"
      Phase.SENDING -> "Taking a photo…"
      Phase.THINKING -> "Waiting for Claude"
      Phase.SPEAKING -> "Speaking · tap to interrupt"
    }
