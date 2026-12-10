package io.github.bluebricks7.clairvoyant.glasses

/** Minimal H.265/HEVC Annex-B parsing: enough to find parameter sets and keyframes. */
object Hevc {
  const val VPS = 32
  const val SPS = 33
  const val PPS = 34

  /** A NAL unit inside a buffer: [start] is the start code offset, [end] is exclusive. */
  data class Nal(val start: Int, val type: Int, val end: Int)

  private fun startCodeLength(data: ByteArray, i: Int): Int {
    if (i + 2 >= data.size || data[i] != 0.toByte() || data[i + 1] != 0.toByte()) return 0
    if (data[i + 2] == 1.toByte()) return 3
    if (i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) return 4
    return 0
  }

  fun nalUnits(data: ByteArray): List<Nal> {
    val starts = mutableListOf<Pair<Int, Int>>() // offset, type
    var i = 0
    while (i < data.size - 3) {
      val len = startCodeLength(data, i)
      if (len == 0) {
        i++
        continue
      }
      val header = i + len
      // A start code straight after a start code is an empty NAL; skip to the next one.
      if (header < data.size && startCodeLength(data, header) == 0) {
        starts += i to ((data[header].toInt() and 0x7E) shr 1)
      }
      i = header
    }
    return starts.mapIndexed { idx, (offset, type) ->
      Nal(offset, type, if (idx + 1 < starts.size) starts[idx + 1].first else data.size)
    }
  }

  /** IRAP pictures (BLA, IDR, CRA: types 16–21) can start decoding. */
  fun isKeyFrame(data: ByteArray): Boolean = nalUnits(data).any { it.type in 16..21 }
}

/** Remembers the latest VPS, SPS and PPS seen in the stream. */
class HevcParameterSets {
  private val sets = HashMap<Int, ByteArray>()

  @Synchronized
  fun offer(data: ByteArray) {
    for (nal in Hevc.nalUnits(data)) {
      if (nal.type == Hevc.VPS || nal.type == Hevc.SPS || nal.type == Hevc.PPS) {
        sets[nal.type] = data.copyOfRange(nal.start, nal.end)
      }
    }
  }

  /** VPS+SPS+PPS in decode order, or null until all three have arrived. */
  @Synchronized
  fun complete(): ByteArray? {
    val vps = sets[Hevc.VPS] ?: return null
    val sps = sets[Hevc.SPS] ?: return null
    val pps = sets[Hevc.PPS] ?: return null
    return vps + sps + pps
  }

  @Synchronized
  fun clear() = sets.clear()
}
