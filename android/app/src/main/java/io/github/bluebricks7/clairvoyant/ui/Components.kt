package io.github.bluebricks7.clairvoyant.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bluebricks7.clairvoyant.session.ChatItem
import io.github.bluebricks7.clairvoyant.session.PermissionPrompt
import io.github.bluebricks7.clairvoyant.session.VoiceCommands

fun modeIcon(key: String): ImageVector =
    when (key) {
      "eye" -> Icons.Filled.Visibility
      "build" -> Icons.Filled.Build
      "craft" -> Icons.Filled.Brush
      "thermostat" -> Icons.Filled.Thermostat
      "water" -> Icons.Filled.WaterDrop
      "bolt" -> Icons.Filled.Bolt
      "qr" -> Icons.Filled.QrCodeScanner
      "inventory" -> Icons.Filled.Inventory2
      "shield" -> Icons.Filled.HealthAndSafety
      "document" -> Icons.Filled.Description
      else -> Icons.Filled.Star
    }

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
  Box(modifier.size(8.dp).clip(CircleShape).background(color))
}

@Composable
fun ChatBubble(item: ChatItem) {
  when (item) {
    is ChatItem.User ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
          Column(
              Modifier.widthIn(max = 300.dp)
                  .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                  .background(Color(0xFF2A2018))
                  .padding(10.dp),
              horizontalAlignment = Alignment.End,
          ) {
            item.thumbnail?.let { bmp ->
              Image(
                  bitmap = bmp.asImageBitmap(),
                  contentDescription = "Photo sent with this message",
                  modifier = Modifier.size(width = 140.dp, height = 100.dp).clip(RoundedCornerShape(8.dp)),
                  contentScale = ContentScale.Crop,
              )
              Spacer(Modifier.size(6.dp))
            }
            Text(item.text, color = Color(0xFFF3E7DD))
            val status =
                when {
                  item.error != null -> "⚠ ${item.error}"
                  item.delivered == true -> "delivered"
                  else -> null
                }
            if (status != null) {
              Text(status, fontSize = 11.sp, color = if (item.error != null) Bad else Color(0xFF8C7C70))
            }
          }
        }
    is ChatItem.Assistant ->
        Row(Modifier.fillMaxWidth()) {
          Column(
              Modifier.widthIn(max = 320.dp)
                  .clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                  .background(Panel)
                  .border(1.dp, Color(0xFF26262A), RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                  .padding(10.dp),
          ) {
            Text("Claude", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(item.text, color = MaterialTheme.colorScheme.onSurface)
            for (file in item.files) {
              Text("📎 ${file.name}", color = AccentSoft, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
    is ChatItem.Notice ->
        Text(
            "💬 ${item.text}",
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            color = AccentSoft,
            fontSize = 13.sp,
        )
    is ChatItem.System ->
        Text(
            item.text,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            color = if (item.isError) Bad else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
        )
  }
}

@Composable
fun PermissionCard(prompt: PermissionPrompt, onAnswer: (Boolean) -> Unit) {
  Column(
      Modifier.fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 6.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(Color(0xFF221409))
          .border(1.dp, Accent, RoundedCornerShape(14.dp))
          .padding(12.dp),
  ) {
    Text("Claude wants to use ${VoiceCommands.toolLabel(prompt.toolName)}", color = AccentSoft, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      Button(onClick = { onAnswer(true) }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("Approve") }
      OutlinedButton(onClick = { onAnswer(false) }) { Text("Deny") }
      Text("or say \"yes\" / \"no\"", modifier = Modifier.align(Alignment.CenterVertically), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (prompt.description.isNotBlank()) Text(prompt.description, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (prompt.inputPreview.isNotBlank()) {
      Text(
          prompt.inputPreview,
          modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp).padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF0D0D0F)).padding(8.dp),
          fontFamily = FontFamily.Monospace,
          fontSize = 11.sp,
          color = Color(0xFFCFCFD4),
          maxLines = 8,
          overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
