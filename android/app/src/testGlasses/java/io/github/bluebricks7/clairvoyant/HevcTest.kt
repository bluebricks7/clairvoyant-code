package io.github.bluebricks7.clairvoyant

import io.github.bluebricks7.clairvoyant.glasses.Hevc
import io.github.bluebricks7.clairvoyant.glasses.HevcParameterSets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcTest {
  private fun nal(type: Int, payload: Int = 3, fourByte: Boolean = true): ByteArray {
    val sc = if (fourByte) byteArrayOf(0, 0, 0, 1) else byteArrayOf(0, 0, 1)
    val header = byteArrayOf(((type shl 1) and 0x7E).toByte(), 1)
    return sc + header + ByteArray(payload) { 0x55 }
  }

  @Test
  fun findsNalUnitsAndKeyframes() {
    val frame = nal(32) + nal(33, fourByte = false) + nal(34) + nal(19, 20)
    val units = Hevc.nalUnits(frame)
    assertEquals(listOf(32, 33, 34, 19), units.map { it.type })
    assertEquals(frame.size, units.last().end)
    assertTrue(Hevc.isKeyFrame(frame))
    assertFalse(Hevc.isKeyFrame(nal(1, 30)))
  }

  @Test
  fun skipsEmptyNalFromDoubleStartCode() {
    val frame = byteArrayOf(0, 0, 0, 1) + nal(32) + nal(1)
    assertEquals(listOf(32, 1), Hevc.nalUnits(frame).map { it.type })
  }

  @Test
  fun collectsParameterSets() {
    val sets = HevcParameterSets()
    assertNull(sets.complete())
    sets.offer(nal(32) + nal(33))
    assertNull(sets.complete())
    sets.offer(nal(34) + nal(19))
    assertArrayEquals(nal(32) + nal(33) + nal(34), sets.complete())
  }
}
