package altitude.core.models

import altitude.core.util.JsonCodec

object PerceptualHash:
  val BITS: Int = java.lang.Long.SIZE

  // upickle writes a Long above 2^53 as a string and a smaller one as a number, so a plain Long would change type by its value
  given JsonCodec.ReadWriter[PerceptualHash] = JsonCodec
    .readwriter[String]
    .bimap(hash => f"${hash.bits}%016x", hex => PerceptualHash(java.lang.Long.parseUnsignedLong(hex, 16)))

case class PerceptualHash(bits: Long) extends AnyVal:
  def distance(other: PerceptualHash): Int = java.lang.Long.bitCount(bits ^ other.bits)
