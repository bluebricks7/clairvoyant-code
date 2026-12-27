package io.github.bluebricks7.clairvoyant

import io.github.bluebricks7.clairvoyant.camera.ImageUtils
import io.github.bluebricks7.clairvoyant.data.AttachPolicy
import io.github.bluebricks7.clairvoyant.data.PairingParser
import io.github.bluebricks7.clairvoyant.data.migrateAttachPolicy
import io.github.bluebricks7.clairvoyant.session.HandsFreePolicy
import io.github.bluebricks7.clairvoyant.session.VoiceCommands
import io.github.bluebricks7.clairvoyant.speech.WakePhrase
import io.github.bluebricks7.clairvoyant.session.VoiceCommands.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
  @Test
  fun parsesPairingLink() {
    val p = PairingParser.parse("clairvoyant://pair?h=192.168.1.20&p=18790&t=0123456789abcdef0123456789abcdef&n=DESKTOP-1")!!
    assertEquals("192.168.1.20", p.host)
    assertEquals(18790, p.port)
    assertEquals("0123456789abcdef0123456789abcdef", p.token)
    assertEquals("DESKTOP-1", p.name)
  }

  @Test
  fun parsesCopiedDashboardSettings() {
    val text = "Host: 10.0.0.7\nPort: 18800\nToken: abcdefabcdefabcdefabcdefabcdefab\n"
    val p = PairingParser.parse(text)!!
    assertEquals("10.0.0.7", p.host)
    assertEquals(18800, p.port)
    val withLink = "Host: x\nPairing link: clairvoyant://pair?h=10.0.0.9&p=1234&t=abcdefabcdefabcdefabcdefabcdefab&n=pc"
    assertEquals("10.0.0.9", PairingParser.parse(withLink)!!.host)
  }

  @Test
  fun rejectsBadPairing() {
    assertNull(PairingParser.parse("https://example.com"))
    assertNull(PairingParser.parse("clairvoyant://pair?h=1.2.3.4&t=short"))
    assertNull(PairingParser.parse("clairvoyant://pair?h=1.2.3.4&p=99999&t=abcdefabcdefabcdefabcdefabcdefab"))
    assertNull(PairingParser.parse("clairvoyant://other?h=1.2.3.4&t=abcdefabcdefabcdefabcdefabcdefab"))
    assertNull(PairingParser.parse(""))
  }

  @Test
  fun understandsSpokenApprovals() {
    assertEquals(Verdict.ALLOW, VoiceCommands.parseVerdict("Yes"))
    assertEquals(Verdict.ALLOW, VoiceCommands.parseVerdict("yeah go ahead"))
    assertEquals(Verdict.ALLOW, VoiceCommands.parseVerdict("Okay, do it."))
    assertEquals(Verdict.DENY, VoiceCommands.parseVerdict("No"))
    assertEquals(Verdict.DENY, VoiceCommands.parseVerdict("no, don't do it"))
    assertEquals(Verdict.DENY, VoiceCommands.parseVerdict("Don’t"))
    assertEquals(Verdict.UNKNOWN, VoiceCommands.parseVerdict("what does it do"))
    assertEquals(Verdict.UNKNOWN, VoiceCommands.parseVerdict(""))
  }

  @Test
  fun detectsVisualQuestions() {
    assertTrue(VoiceCommands.probablyVisual("What am I looking at?"))
    assertTrue(VoiceCommands.probablyVisual("read this label"))
    assertTrue(VoiceCommands.probablyVisual("What's the model number"))
    assertFalse(VoiceCommands.probablyVisual("send an email to Sam about lunch"))
  }

  @Test
  fun detectsStopListening() {
    assertTrue(VoiceCommands.isStopListening("Stop listening."))
    assertFalse(VoiceCommands.isStopListening("stop the timer at five"))
  }

  @Test
  fun handsFreeStopsAfterTheChosenQuietTime() {
    assertTrue(HandsFreePolicy.keepListening(0, 59_000, 1))
    assertFalse(HandsFreePolicy.keepListening(0, 60_000, 1))
    assertTrue(HandsFreePolicy.keepListening(1_000, 300_999, 5))
    assertFalse(HandsFreePolicy.keepListening(1_000, 301_000, 5))
    assertTrue(HandsFreePolicy.keepListening(0, 24 * 3_600_000L, 0))
    assertEquals("Until I say stop", HandsFreePolicy.describe(0))
    assertEquals("1 minute", HandsFreePolicy.describe(1))
  }

  @Test
  fun handsFreeRetriesTransientRecognizerErrors() {
    // busy, client, audio and server-disconnected clear up on their own
    for (code in listOf(3, 5, 8, 11, -2)) assertTrue("code $code", HandsFreePolicy.isRetryableError(code))
    // missing permission (9), language unavailable (12, 13) and no recognizer (-1) do not
    for (code in listOf(9, 12, 13, -1)) assertFalse("code $code", HandsFreePolicy.isRetryableError(code))
    assertEquals(500L, HandsFreePolicy.retryDelayMs(0))
    assertEquals(1_000L, HandsFreePolicy.retryDelayMs(1))
    assertEquals(8_000L, HandsFreePolicy.retryDelayMs(4))
    assertEquals(8_000L, HandsFreePolicy.retryDelayMs(40))
  }

  @Test
  fun detectsBlackFrames() {
    val black = IntArray(256) { 0xFF000000.toInt() }
    assertTrue(ImageUtils.isBlank(black))
    val nearlyBlack = IntArray(256) { 0xFF060504.toInt() }
    assertTrue(ImageUtils.isBlank(nearlyBlack))
    val darkRoom = black.copyOf().also { it[100] = 0xFF302820.toInt() }
    assertFalse(ImageUtils.isBlank(darkRoom))
  }

  @Test
  fun joinsUtteranceSplitOnAPause() {
    assertEquals("we need to make sure it is fast", HandsFreePolicy.join("we need to make sure ", " it is fast"))
    assertEquals("hello", HandsFreePolicy.join("", "hello"))
    assertEquals("hello", HandsFreePolicy.join("hello", " "))
  }

  @Test
  fun updatingKeepsAChoiceNotToSendPhotos() {
    assertEquals(AttachPolicy.NEVER, migrateAttachPolicy(AttachPolicy.NEVER, alreadyMigrated = false))
    assertEquals(AttachPolicy.AUTO, migrateAttachPolicy(AttachPolicy.ALWAYS, alreadyMigrated = false))
    assertEquals(AttachPolicy.ALWAYS, migrateAttachPolicy(AttachPolicy.ALWAYS, alreadyMigrated = true))
  }

  @Test
  fun namesToolsPlainly() {
    assertEquals("Google Calendar (list events)", VoiceCommands.toolLabel("mcp__claude_ai_Google_Calendar__list_events"))
    assertEquals("clairvoyant (reply)", VoiceCommands.toolLabel("mcp__clairvoyant__reply"))
    assertEquals("WebFetch", VoiceCommands.toolLabel("WebFetch"))
  }

  @Test
  fun endsFollowUps() {
    for (s in listOf("Thanks", "Thank you, Claude.", "No thanks", "no, that's it", "That's all")) assertTrue(s, VoiceCommands.isDone(s))
    for (s in listOf("yes", "no, the other one", "thanks, and what about this one", "what is it")) assertFalse(s, VoiceCommands.isDone(s))
  }

  @Test
  fun wakesOnlyWhenCalled() {
    fun call(vararg words: Pair<String, Double>) = WakePhrase.isCall(words.toList(), 0.8)
    assertTrue(call("hey" to 0.95, "claude" to 0.9))
    assertTrue(call("[unk]" to 1.0, "okay" to 0.9, "claude" to 0.9))
    assertFalse(call("hey" to 0.95, "claude" to 0.5))
    assertFalse(call("claude" to 1.0))
    assertFalse(call("hey" to 1.0, "code" to 1.0))
    assertFalse(call("[unk]" to 1.0, "hey" to 1.0, "claude" to 1.0, "[unk]" to 1.0))
    assertFalse(call())
  }
}
