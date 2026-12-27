package io.github.bluebricks7.clairvoyant.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.bluebricks7.clairvoyant.BuildConfig
import io.github.bluebricks7.clairvoyant.data.AttachPolicy
import io.github.bluebricks7.clairvoyant.data.FrameSourceKind
import io.github.bluebricks7.clairvoyant.data.GlassesQuality
import io.github.bluebricks7.clairvoyant.data.WakeSensitivity
import io.github.bluebricks7.clairvoyant.data.Pairing
import io.github.bluebricks7.clairvoyant.data.PairingParser
import io.github.bluebricks7.clairvoyant.net.LinkState
import io.github.bluebricks7.clairvoyant.session.HandsFreePolicy
import io.github.bluebricks7.clairvoyant.session.SessionController
import kotlinx.coroutines.launch

fun Context.findActivity(): Activity? {
  var c: Context? = this
  while (c is ContextWrapper) {
    if (c is Activity) return c
    c = c.baseContext
  }
  return null
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(controller: SessionController, onBack: () -> Unit, onRequestBluetooth: (() -> Unit) -> Unit) {
  val settings by controller.settings.state.collectAsStateWithLifecycle()
  val link by controller.link.collectAsStateWithLifecycle()
  val modes by controller.modes.modes.collectAsStateWithLifecycle()
  val glassesState by controller.glasses.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  var host by rememberSaveable { mutableStateOf(settings.host) }
  var port by rememberSaveable { mutableStateOf(settings.port.toString()) }
  var token by rememberSaveable { mutableStateOf(settings.token) }
  var showToken by remember { mutableStateOf(false) }
  var testResult by remember { mutableStateOf<String?>(null) }
  var addingMode by remember { mutableStateOf(false) }

  fun update(block: (io.github.bluebricks7.clairvoyant.data.AppSettings) -> io.github.bluebricks7.clairvoyant.data.AppSettings) = controller.settings.update(block)

  Scaffold(
      containerColor = MaterialTheme.colorScheme.background,
      topBar = {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
      },
  ) { padding ->
    LazyColumn(
        Modifier.padding(padding).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      item { Section("Computer") }
      item {
        Text(
            when (link) {
              LinkState.CONNECTED -> "Connected to ${settings.serverName.ifBlank { settings.host }}"
              LinkState.CONNECTING -> "Connecting…"
              LinkState.DISCONNECTED -> if (settings.isPaired) "Disconnected" else "Not paired. Scan the dashboard QR code with the phone camera."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      item {
        OutlinedTextField(host, { host = it.trim() }, label = { Text("Computer address (IP or name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
      }
      item {
        OutlinedTextField(
            port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
        )
      }
      item {
        OutlinedTextField(
            token, { token = it.trim() }, label = { Text("Pairing token") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") } },
        )
      }
      item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Button(
              onClick = {
                val pairing = Pairing(host, port.toIntOrNull() ?: 18790, token, settings.serverName)
                controller.pair(pairing)
                controller.connect()
              },
              enabled = host.isNotBlank() && token.length >= 16,
              colors = ButtonDefaults.buttonColors(containerColor = Accent),
          ) {
            Text("Save & connect")
          }
          OutlinedButton(onClick = { controller.disconnect() }, enabled = link != LinkState.DISCONNECTED) { Text("Disconnect") }
          OutlinedButton(
              onClick = {
                testResult = "Checking…"
                scope.launch {
                  val result = controller.channel.health(host, port.toIntOrNull() ?: 18790)
                  testResult =
                      result.fold(
                          onSuccess = { "Reachable · ${it.optString("mode")} mode · ${it.optInt("clients")} phone(s) · Claude ${if (it.optBoolean("claude_connected")) "connected" else "not connected"}" },
                          onFailure = { "Not reachable: ${it.message}. Same Wi-Fi? Firewall allows port ${port}?" },
                      )
                }
              },
          ) {
            Text("Test")
          }
          OutlinedButton(
              onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                val pairing = PairingParser.parse(clip)
                if (pairing != null) {
                  host = pairing.host
                  port = pairing.port.toString()
                  token = pairing.token
                  controller.pair(pairing)
                  testResult = "Pairing link pasted."
                } else {
                  testResult = "The clipboard has no Clairvoyant pairing link. Use \"Copy settings\" on the dashboard."
                }
              },
          ) {
            Text("Paste link")
          }
        }
      }
      testResult?.let { item { Text(it, fontSize = 13.sp, color = AccentSoft) } }

      item { Section("Camera") }
      item {
        ChoiceRow("Camera", listOf(FrameSourceKind.PHONE to "Phone", FrameSourceKind.GLASSES to "Ray-Ban glasses"), settings.frameSource) {
          controller.setFrameSource(it)
        }
      }
      item {
        ChoiceRow(
            "Attach a photo",
            listOf(AttachPolicy.ALWAYS to "Always", AttachPolicy.AUTO to "When it sounds visual", AttachPolicy.NEVER to "Never"),
            settings.attachPolicy,
        ) { value -> update { it.copy(attachPolicy = value) } }
      }
      item {
        ChoiceRow("Photo size (long edge)", listOf(768 to "768", 1024 to "1024", 1280 to "1280", 1600 to "1600"), settings.maxImageEdge) { value ->
          update { it.copy(maxImageEdge = value) }
        }
      }
      item {
        LabeledSlider("JPEG quality ${settings.jpegQuality}%", settings.jpegQuality.toFloat(), 50f..95f) { v -> update { it.copy(jpegQuality = v.toInt()) } }
      }

      item { Section("Voice") }
      item { Toggle("Hands-free conversation", "Talk without touching the phone", settings.handsFree) { v -> update { it.copy(handsFree = v) } } }
      if (settings.handsFree) {
        item {
          ChoiceRow("Start talking with", listOf(true to "\"Hey Claude\"", false to "Always listening"), settings.wakeWord) { value ->
            update { it.copy(wakeWord = value) }
          }
        }
        if (settings.wakeWord) {
          item {
            Text(
                "The phone waits for \"Hey Claude\" by itself, offline. Nothing is sent anywhere until it hears it. The first time, it downloads a 40 MB speech model.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          item {
            Toggle("Follow-up questions", "After an answer, listens for a few seconds so you can reply without \"Hey Claude\". Say \"thanks\" to finish.", settings.followUp) { v ->
              update { it.copy(followUp = v) }
            }
          }
          item {
            ChoiceRow(
                "\"Hey Claude\" sensitivity",
                listOf(WakeSensitivity.LOW to "Low", WakeSensitivity.NORMAL to "Normal", WakeSensitivity.HIGH to "High"),
                settings.wakeSensitivity,
            ) { value -> update { it.copy(wakeSensitivity = value) } }
          }
        } else {
          item {
            ChoiceRow(
                "Keep listening through silence for",
                HandsFreePolicy.IDLE_CHOICES.map { it to HandsFreePolicy.describe(it) },
                settings.handsFreeIdleMinutes,
            ) { value -> update { it.copy(handsFreeIdleMinutes = value) } }
          }
        }
        item {
          Toggle("Quiet re-listening", "No beep when hands-free turns the mic back on by itself", settings.quietRelisten) { v ->
            update { it.copy(quietRelisten = v) }
          }
        }
      }
      item { Toggle("Speak replies", null, settings.speakReplies) { v -> update { it.copy(speakReplies = v) } } }
      item {
        val voiceLabel by controller.speechOut.voiceLabel.collectAsStateWithLifecycle()
        Column {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { controller.testVoice() }) { Text("Test voice") }
            OutlinedButton(onClick = { controller.tryNextVoice() }) { Text("Try another voice") }
          }
          if (voiceLabel.isNotBlank()) Text(voiceLabel, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      item {
        Toggle("Use the computer's ElevenLabs voice", "Falls back to the phone voice when not set up on the dashboard", settings.useServerVoice) { v ->
          update { it.copy(useServerVoice = v) }
        }
      }
      item {
        Toggle("Approve Claude's actions by voice", "Say \"yes\" or \"no\" when Claude asks permission", settings.voiceApprovals) { v ->
          update { it.copy(voiceApprovals = v) }
        }
      }
      item {
        Toggle("Use Bluetooth / glasses microphone", "Routes the mic through a connected headset while listening", settings.useBluetoothMic) { v ->
          if (v) onRequestBluetooth { update { it.copy(useBluetoothMic = true) } } else update { it.copy(useBluetoothMic = false) }
        }
      }
      item {
        OutlinedTextField(
            settings.speechLanguage, { v -> update { it.copy(speechLanguage = v.trim()) } },
            label = { Text("Speech language (blank = phone default, e.g. en-US, es-ES)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
      }
      item {
        LabeledSlider("Speaking rate ${"%.1f".format(settings.speechRate)}×", settings.speechRate, 0.6f..1.6f) { v -> update { it.copy(speechRate = v) } }
      }
      item { Toggle("Keep screen on while connected", null, settings.keepScreenOn) { v -> update { it.copy(keepScreenOn = v) } } }

      item { Section("Meta Ray-Ban glasses") }
      if (!controller.glasses.isSupported) {
        item {
          Text(
              "This is the standard build (phone camera only). For glasses, install the \"glasses\" APK. It needs Android 12+, the Meta AI app, and Developer Mode on the glasses.",
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              fontSize = 13.sp,
          )
        }
      } else {
        item {
          Column {
            Text("Registration: ${glassesState.registration}", fontSize = 13.sp)
            Text("Glasses: ${if (glassesState.deviceConnected) "connected" else "not found"} · stream: ${glassesState.stream}", fontSize = 13.sp)
            glassesState.message?.let { Text(it, fontSize = 13.sp, color = Warn) }
          }
        }
        item {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val activity = context.findActivity()
            if (glassesState.registration == "registered") {
              OutlinedButton(onClick = { activity?.let { controller.glasses.unregister(it) } }) { Text("Disconnect from Meta AI") }
            } else {
              Button(
                  onClick = {
                    onRequestBluetooth {
                      controller.glasses.initialize()
                      activity?.let { controller.glasses.register(it) }
                    }
                  },
                  colors = ButtonDefaults.buttonColors(containerColor = Accent),
              ) {
                Text("Connect glasses via Meta AI")
              }
            }
            OutlinedButton(onClick = { onRequestBluetooth { controller.setFrameSource(FrameSourceKind.GLASSES) } }) { Text("Use glasses camera") }
          }
        }
        item {
          ChoiceRow("Glasses video quality", listOf(GlassesQuality.LOW to "Low", GlassesQuality.MEDIUM to "Medium", GlassesQuality.HIGH to "High"), settings.glassesQuality) { q ->
            update { it.copy(glassesQuality = q) }
            if (settings.frameSource == FrameSourceKind.GLASSES) {
              controller.glasses.stop()
              controller.glasses.start(q)
            }
          }
        }
        item {
          Toggle("Keep glasses camera on", "Live view all the time. Off: the camera comes on only when a photo is needed, which saves the glasses' battery.", settings.glassesLive) { v ->
            update { it.copy(glassesLive = v) }
            controller.glasses.keepOn = v
            if (settings.frameSource == FrameSourceKind.GLASSES) {
              controller.glasses.stop()
              controller.startGlasses()
            }
          }
        }
        item {
          Toggle("Take still photos", "Sharper pictures from the glasses, but a second or two slower", settings.glassesPhotos) { v ->
            update { it.copy(glassesPhotos = v) }
          }
        }
      }

      item { Section("Modes") }
      for (mode in modes) {
        item(key = "mode-${mode.id}") {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mode.name, modifier = Modifier.weight(1f))
            if (mode.builtIn) {
              Switch(
                  checked = mode.id !in settings.hiddenModeIds,
                  onCheckedChange = { show ->
                    update { s -> s.copy(hiddenModeIds = if (show) s.hiddenModeIds - mode.id else s.hiddenModeIds + mode.id) }
                  },
                  enabled = mode.id != "general",
              )
            } else {
              IconButton(onClick = { controller.modes.deleteCustom(mode.id) }) { Icon(Icons.Filled.Delete, contentDescription = "Delete ${mode.name}") }
            }
          }
        }
      }
      item { OutlinedButton(onClick = { addingMode = true }) { Text("Add a custom mode") } }

      item { Section("About") }
      item {
        Text(
            "Clairvoyant ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}). Open source under the MIT license; " +
                "an Android and Windows/Linux port of VisionClaude by MR Dula Solutions. Not affiliated with Anthropic, Meta or ElevenLabs.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      item {
        TextButton(
            onClick = {
              controller.disconnect()
              update { it.copy(host = "", token = "", serverName = "") }
              host = ""
              token = ""
            },
        ) {
          Text("Forget this computer", color = Bad)
        }
      }
      item { Spacer(Modifier.height(40.dp)) }
    }
  }

  if (addingMode) {
    AddModeDialog(
        onDismiss = { addingMode = false },
        onSave = { name, prompt, actions ->
          val mode = controller.modes.addCustom(name, prompt, actions, 0xFFE8793A)
          controller.selectMode(mode.id)
          addingMode = false
        },
    )
  }
}

@Composable
private fun Section(title: String) {
  Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
    Text(title.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
    HorizontalDivider(Modifier.padding(top = 4.dp), color = Color(0xFF26262A))
  }
}

@Composable
private fun Toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(title)
      if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.width(8.dp))
    Switch(checked = checked, onCheckedChange = onChange)
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
  Column {
    Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      for ((value, label) in options) {
        FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
      }
    }
  }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
  Column {
    Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
  }
}

@Composable
private fun AddModeDialog(onDismiss: () -> Unit, onSave: (String, String, List<String>) -> Unit) {
  var name by remember { mutableStateOf("") }
  var prompt by remember { mutableStateOf("") }
  var actions by remember { mutableStateOf("") }
  AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text("New mode") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(name, { name = it }, label = { Text("Name (e.g. Chef, Gardener)") }, singleLine = true)
          OutlinedTextField(prompt, { prompt = it }, label = { Text("Instructions for Claude") }, minLines = 3, maxLines = 6)
          OutlinedTextField(actions, { actions = it }, label = { Text("Quick questions, comma-separated") })
          Text(
              "Example: \"Act as a master gardener. Identify plants and pests, and give care steps for this climate.\"",
              fontSize = 11.sp,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Panel).padding(6.dp),
          )
        }
      },
      confirmButton = {
        TextButton(onClick = { onSave(name, prompt, actions.split(',')) }, enabled = name.isNotBlank() && prompt.isNotBlank()) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
