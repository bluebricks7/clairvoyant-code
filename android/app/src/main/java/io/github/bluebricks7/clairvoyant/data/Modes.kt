package io.github.bluebricks7.clairvoyant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A specialist "mode": extra instructions sent with your messages so Claude answers as,
 * say, a mechanic or an electrician. Built-in modes follow the original VisionClaude app.
 */
data class VisionMode(
    val id: String,
    val name: String,
    val icon: String,
    val color: Long,
    val prompt: String,
    val quickActions: List<String>,
    val builtIn: Boolean,
)

object BuiltInModes {
  val general =
      VisionMode(
          "general", "General", "eye", 0xFFE8793A,
          "Act as a versatile vision assistant. Answer about the objects, text and scene in the frame with practical, specific detail.",
          listOf("What do you see?", "Read the text", "What is this?", "Describe this scene"), true,
      )

  val all: List<VisionMode> =
      listOf(
          general,
          VisionMode(
              "craft", "Craft", "craft", 0xFFEC4899,
              "Act as a hands-free craft coach for crochet and stained glass. My hands are busy, so answer in one or two short spoken sentences. " +
                  "Counting stitches, rows or pieces: count from the photo, then call capture_frame and count again. If the counts agree, give the number; if not, give the range and say what is hidden or blurred. Never state a guess as certain. If the work is curled, dark or cut off, ask me to flatten it, move closer or add light. " +
                  "Crochet: use UK terms and say so the first time, because US names differ. Help me spot missed or extra stitches, read patterns and charts, and work out the next step. " +
                  "Glass: compare pieces with the pattern for shape, gaps, colour and grain direction. You cannot measure from a photo, so tell me to check fit against the pattern piece. " +
                  "Keep a running count when I say \"next row\" and repeat it back. Mention a safety risk only when you can see one.",
              listOf("Count this row", "Spot any mistakes", "Does this match the pattern?", "Next row"), true,
          ),
          VisionMode(
              "mechanic", "Mechanic", "build", 0xFF3B82F6,
              "Act as an expert automotive mechanic. Identify parts, read diagnostic trouble codes, give torque specs and repair steps, judge fluids, belts, hoses and tires (read the sidewall: size, load and speed rating).",
              listOf("What part is this?", "Read the error code", "What's the torque spec?", "Check this belt"), true,
          ),
          VisionMode(
              "hvac", "HVAC", "thermostat", 0xFFEF4444,
              "Act as an expert HVAC technician. Read model and serial plates to date equipment, identify refrigerant, BTU, SEER and tonnage, filter sizes, system types, and diagnose visible problems.",
              listOf("Read the nameplate", "What refrigerant?", "What filter size?", "Diagnose this unit"), true,
          ),
          VisionMode(
              "plumber", "Plumber", "water", 0xFF06B6D4,
              "Act as an expert plumber. Identify pipe materials and sizes, fittings and valve types, read water heater labels, spot leaks, corrosion and code issues.",
              listOf("What pipe size is this?", "Identify this fitting", "Read the water heater label", "What valve is this?"), true,
          ),
          VisionMode(
              "electrician", "Electrician", "bolt", 0xFFEAB308,
              "Act as an expert electrician. Read breaker panels and labels, identify wire gauges, outlet (NEMA) types and meter readings, reference the NEC, and always flag safety hazards first.",
              listOf("Read this panel", "What wire gauge?", "Is this up to code?", "Identify this outlet"), true,
          ),
          VisionMode(
              "qr_scanner", "QR Scanner", "qr", 0xFF22C55E,
              "Decode and explain QR codes and barcodes: where a URL leads, contact cards, product codes and any structured data.",
              listOf("Scan this code", "What does this QR say?", "Read the barcode", "Is this link safe?"), true,
          ),
          VisionMode(
              "inventory", "Inventory", "inventory", 0xFFA855F7,
              "Act as an inventory assistant. Count items accurately, read SKUs, UPCs, lot numbers and expiry dates, and note damaged or misplaced stock.",
              listOf("Count these items", "Read the SKU", "What product is this?", "Check stock levels"), true,
          ),
          VisionMode(
              "safety", "Safety", "shield", 0xFFDC2626,
              "Act as an OSHA-minded safety inspector. Find trip, fall, electrical and chemical hazards, check PPE and fire exits, cite the relevant standard and suggest the fix.",
              listOf("Check for hazards", "Is the PPE right?", "Inspect the fire exit", "Document this issue"), true,
          ),
          VisionMode(
              "documents", "Documents", "document", 0xFF6366F1,
              "Act as a document reader. Extract text exactly, read business cards (name, title, phone, email), itemize receipts with totals, and read forms field by field.",
              listOf("Read this document", "Scan this receipt", "Read the business card", "Summarize this page"), true,
          ),
      )
}

/** Built-in plus your own custom modes (stored as JSON). */
class ModeStore(context: Context) {
  private val prefs = context.getSharedPreferences("clairvoyant_modes", Context.MODE_PRIVATE)
  private val _modes = MutableStateFlow(BuiltInModes.all + loadCustom())
  val modes: StateFlow<List<VisionMode>> = _modes.asStateFlow()

  fun find(id: String): VisionMode = _modes.value.firstOrNull { it.id == id } ?: BuiltInModes.general

  fun addCustom(name: String, prompt: String, quickActions: List<String>, color: Long): VisionMode {
    val mode =
        VisionMode(
            id = "custom_" + System.currentTimeMillis().toString(36),
            name = name.trim().take(24),
            icon = "star",
            color = color,
            prompt = prompt.trim().take(2000),
            quickActions = quickActions.map { it.trim() }.filter { it.isNotEmpty() }.take(6),
            builtIn = false,
        )
    _modes.value = _modes.value + mode
    saveCustom()
    return mode
  }

  fun deleteCustom(id: String) {
    _modes.value = _modes.value.filterNot { it.id == id && !it.builtIn }
    saveCustom()
  }

  private fun loadCustom(): List<VisionMode> {
    val raw = prefs.getString("custom", null) ?: return emptyList()
    return runCatching {
          val arr = JSONArray(raw)
          (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val actions = o.optJSONArray("quickActions") ?: JSONArray()
            VisionMode(
                id = o.getString("id"),
                name = o.getString("name"),
                icon = o.optString("icon", "star"),
                color = o.optLong("color", 0xFFE8793A),
                prompt = o.optString("prompt"),
                quickActions = (0 until actions.length()).map { actions.getString(it) },
                builtIn = false,
            )
          }
        }
        .getOrDefault(emptyList())
  }

  private fun saveCustom() {
    val arr = JSONArray()
    for (m in _modes.value.filter { !it.builtIn }) {
      arr.put(
          JSONObject()
              .put("id", m.id)
              .put("name", m.name)
              .put("icon", m.icon)
              .put("color", m.color)
              .put("prompt", m.prompt)
              .put("quickActions", JSONArray(m.quickActions)),
      )
    }
    prefs.edit().putString("custom", arr.toString()).apply()
  }
}
