package altitude.core.util

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.US_ASCII

import scala.annotation.tailrec
import scala.collection.mutable

class EmbeddedJpeg private (file: Array[Byte], start: Int, val width: Int, val height: Int):
  import EmbeddedJpeg.*

  def withoutExif: Option[Array[Byte]] =
    val jpeg = ByteArrayOutputStream()
    jpeg.write(file, start, 2)
    val (header, scans) = segmentsOf(file, start).span(_.marker != SCAN)
    for segment <- header if isPartOfPicture(segment) do jpeg.write(file, segment.at, segment.until - segment.at)
    for
      first <- scans.nextOption()
      end <- scans.find(_.marker == END)
    yield
      jpeg.write(file, first.at, end.until - first.at)
      jpeg.toByteArray

  private def isPartOfPicture(segment: Segment): Boolean =
    segment.marker match
      case EXIF_OR_XMP => false
      case PROFILE_OR_INDEX => file.startsWith(PROFILE_PREAMBLE, segment.at + 4)
      case _ => true

object EmbeddedJpeg:
  private val START = 0xd8
  private val END = 0xd9
  private val SCAN = 0xda
  private val FILL = 0xff
  private val EXIF_OR_XMP = 0xe1
  private val PROFILE_OR_INDEX = 0xe2
  private val BASELINE = 0xc0
  private val PROGRESSIVE = 0xc2
  private val SIZED = Set(BASELINE, PROGRESSIVE, SCAN, 0xc4, 0xdb, 0xdd, 0xfe) ++ (0xe0 to 0xef)

  private val FRAME_SIZES = Set(1, 3).map(components => 10 + components * 3)

  private val PROFILE_PREAMBLE = "ICC_PROFILE\u0000".getBytes(US_ASCII)

  private case class Segment(marker: Int, at: Int, until: Int)

  def largestIn(file: Array[Byte]): Option[EmbeddedJpeg] =
    // Sensor data can contain start markers by chance, and in a damaged file each of them could walk the same segments again
    val walked = mutable.BitSet()
    Iterator
      .iterate(nextMarker(file, 0, _ == START))(start => nextMarker(file, start + 2, _ == START))
      .takeWhile(_ < file.length)
      .flatMap {
        start =>
          segmentsOf(file, start)
            .takeWhile(segment => segment.marker != SCAN && walked.add(segment.at))
            .find(segment => segment.marker == BASELINE || segment.marker == PROGRESSIVE)
            .flatMap(framed(file, start, _))
      }
      .maxByOption(jpeg => jpeg.width.toLong * jpeg.height)

  private def framed(file: Array[Byte], start: Int, frame: Segment): Option[EmbeddedJpeg] =
    Option.when(FRAME_SIZES(frame.until - frame.at)) {
      EmbeddedJpeg(file, start, width = unsignedShort(file, frame.at + 7), height = unsignedShort(file, frame.at + 5))
    }

  private def segmentsOf(file: Array[Byte], start: Int): Iterator[Segment] =
    Iterator
      .iterate(segmentAt(file, start + 2)) {
        _.filter(_.marker != END).flatMap {
          segment =>
            val next = if segment.marker == SCAN then nextMarker(file, segment.until, !isPartOfScan(_)) else segment.until
            segmentAt(file, next)
        }
      }
      .takeWhile(_.isDefined)
      .flatten

  private def segmentAt(file: Array[Byte], at: Int): Option[Segment] =
    if at + 1 >= file.length || file(at) != -1 then None
    else
      val marker = file(at + 1) & 0xff
      val size = marker match
        case FILL => 1
        case END => 2
        case _ if SIZED(marker) && at + 4 <= file.length => 2 + unsignedShort(file, at + 2)
        case _ => 0
      Option.when(size > 0 && size <= file.length - at)(Segment(marker, at, at + size))

  private def unsignedShort(file: Array[Byte], at: Int): Int = (file(at) & 0xff) << 8 | file(at + 1) & 0xff

  private def isPartOfScan(marker: Int): Boolean = marker == 0 || marker == FILL || (marker >= 0xd0 && marker <= 0xd7)

  @tailrec
  private def nextMarker(file: Array[Byte], from: Int, isSought: Int => Boolean): Int =
    if from + 1 >= file.length then file.length
    else if file(from) == -1 && isSought(file(from + 1) & 0xff) then from
    else nextMarker(file, from + 1, isSought)
