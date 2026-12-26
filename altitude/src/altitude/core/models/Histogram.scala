package altitude.core.models

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import java.util.Base64

import altitude.core.util.JsonCodec

object Histogram:
  val BINS: Int = 64

  private val CHANNELS: Int = 4

  given JsonCodec.ReadWriter[Histogram] =
    JsonCodec
      .readwriter[String]
      .bimap(histogram => Base64.getEncoder.encodeToString(histogram.toBytes), text => fromBytes(Base64.getDecoder.decode(text)))

  def fromBytes(bytes: Array[Byte]): Histogram =
    require(
      bytes.length == CHANNELS * BINS * java.lang.Float.BYTES,
      s"A Histogram is $CHANNELS channels of $BINS float32 bins, not ${bytes.length} bytes")
    val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer
    def channel(): IArray[Float] =
      val bins = new Array[Float](BINS)
      floats.get(bins)
      IArray.unsafeFromArray(bins)
    Histogram(luminance = channel(), red = channel(), green = channel(), blue = channel())

case class Histogram(luminance: IArray[Float], red: IArray[Float], green: IArray[Float], blue: IArray[Float]):

  private def channels: List[Array[Float]] = List(luminance, red, green, blue).map(_.asInstanceOf[Array[Float]])

  channels.foreach(
    channel => require(channel.length == Histogram.BINS, s"A channel has ${Histogram.BINS} bins, not ${channel.length}"))

  override def equals(other: Any): Boolean = other match
    case that: Histogram => channels.zip(that.channels).forall(Arrays.equals(_, _))
    case _ => false

  override def hashCode: Int = channels.map(Arrays.hashCode).hashCode

  override def toString: String = s"Histogram(${channels.size} channels of ${Histogram.BINS} bins)"

  def toBytes: Array[Byte] =
    val buffer = ByteBuffer.allocate(channels.size * Histogram.BINS * java.lang.Float.BYTES).order(ByteOrder.LITTLE_ENDIAN)
    val floats = buffer.asFloatBuffer
    channels.foreach(floats.put)
    buffer.array

  def peak: Float = channels.map(_.max).max

  def relativeBytes: Array[Byte] =
    val tallest = peak
    channels.flatMap(_.map(bin => if tallest > 0 then Math.round(255 * bin / tallest).toByte else 0.toByte)).toArray
