package io.github.bluebricks7.clairvoyant.speech

// Adapted from "Claude Glasses" (https://github.com/martucc/rayban-claude), MIT License,
// Copyright (c) 2026 martucc and Claude Glasses contributors. See THIRD_PARTY.md.

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

/**
 * Listens for "Hey Claude" on the phone itself with Vosk. Until the phrase is heard, audio is
 * neither stored nor sent anywhere. The speech model (~40 MB) is downloaded once.
 */
class WakeWordDetector(private val context: Context) {
  private var model: Model? = null
  private val modelDir = File(context.filesDir, "vosk-model")

  val isModelReady: Boolean
    get() = File(modelDir, "$MODEL_NAME/.complete").isFile

  suspend fun ensureModel() =
      withContext(Dispatchers.IO) {
        if (isModelReady) return@withContext
        modelDir.deleteRecursively()
        modelDir.mkdirs()
        val tmp = File(context.cacheDir, "vosk.zip")
        OkHttpClient().newCall(Request.Builder().url(MODEL_URL).build()).execute().use { response ->
          if (!response.isSuccessful) error("download failed (HTTP ${response.code})")
          val body = response.body ?: error("download was empty")
          body.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        }
        // Only unpack the exact file that was checked, never whatever the server sent.
        if (sha256(tmp) != MODEL_SHA256) {
          tmp.delete()
          error("the download did not match the expected file")
        }
        val root = modelDir.canonicalPath + File.separator
        ZipInputStream(tmp.inputStream().buffered()).use { zip ->
          while (true) {
            val entry = zip.nextEntry ?: break
            val out = File(modelDir, entry.name)
            if (!out.canonicalPath.startsWith(root)) error("the download was not valid")
            if (entry.isDirectory) out.mkdirs()
            else {
              out.parentFile?.mkdirs()
              out.outputStream().use { zip.copyTo(it) }
            }
          }
        }
        tmp.delete()
        if (!File(modelDir, MODEL_NAME).isDirectory) error("the download was not valid")
        File(modelDir, "$MODEL_NAME/.complete").writeText("ok")
      }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(64 * 1024)
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun loadModel(): Model =
      model
          ?: run {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            Model(File(modelDir, MODEL_NAME).absolutePath).also { model = it }
          }

  /** Suspends until the phrase is heard. Cancelling releases the microphone. */
  @SuppressLint("MissingPermission")
  suspend fun awaitWakeWord(bluetooth: Boolean, minConfidence: Double) {
    withContext(Dispatchers.IO) {
      val recognizer = Recognizer(loadModel(), SAMPLE_RATE.toFloat(), WakePhrase.GRAMMAR)
      var audio: AudioRecord? = null
      try {
        recognizer.setWords(true)
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record =
            AudioRecord(
                if (bluetooth) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, SAMPLE_RATE),
            )
        audio = record
        if (record.state != AudioRecord.STATE_INITIALIZED) error("the microphone is not available")
        input(if (bluetooth) AudioDeviceInfo.TYPE_BLUETOOTH_SCO else AudioDeviceInfo.TYPE_BUILTIN_MIC)?.let { record.setPreferredDevice(it) }
        record.startRecording()
        val buffer = ByteArray(4096)
        while (currentCoroutineContext().isActive) {
          val n = record.read(buffer, 0, buffer.size)
          if (n < 0) error("the microphone stopped ($n)")
          if (n > 0 && recognizer.acceptWaveForm(buffer, n) && WakePhrase.isCall(words(recognizer.result), minConfidence)) {
            return@withContext
          }
        }
        currentCoroutineContext().ensureActive()
      } finally {
        runCatching { audio?.stop() }
        audio?.release()
        recognizer.close()
      }
    }
  }

  private fun words(json: String): List<Pair<String, Double>> {
    val result = runCatching { JSONObject(json).optJSONArray("result") }.getOrNull() ?: return emptyList()
    return (0 until result.length()).map { i -> result.getJSONObject(i).let { it.optString("word") to it.optDouble("conf", 0.0) } }
  }

  private fun input(type: Int): AudioDeviceInfo? =
      context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull { it.type == type }

  companion object {
    private const val SAMPLE_RATE = 16_000
    private const val MODEL_NAME = "vosk-model-small-en-us-0.15"
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
    /** SHA-256 of that zip (41,205,931 bytes), checked on 2026-12-26. */
    private const val MODEL_SHA256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
  }
}

/** Decides whether recognized words are someone calling Claude. Plain Kotlin, so it can be tested. */
object WakePhrase {
  private val PHRASES = setOf("hey claude", "okay claude")

  /** Similar-sounding words are listed so they are not forced into "claude". */
  const val GRAMMAR =
      "[\"hey claude\", \"okay claude\", \"hey\", \"claude\", \"okay\", \"hello\", \"clay\", \"code\", \"play\", \"day\", \"they\", \"say\", \"[unk]\"]"

  /** True when the phrase was said on its own (not inside a sentence) and heard clearly enough. */
  fun isCall(words: List<Pair<String, Double>>, minConfidence: Double): Boolean {
    val known = words.filter { it.first != "[unk]" }
    return known.joinToString(" ") { it.first } in PHRASES &&
        words.size - known.size <= 1 &&
        known.all { it.second >= minConfidence }
  }
}
