package altitude.core.util

import com.drew.metadata.Directory
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifDirectoryBase.TAG_DATETIME_ORIGINAL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MAKE
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MODEL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_ORIENTATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_SUBSECOND_TIME_ORIGINAL
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifIFD0Directory.TAG_EXIF_SUB_IFD_OFFSET
import com.drew.metadata.exif.ExifIFD0Directory.TAG_GPS_INFO_OFFSET
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.GpsDirectory
import com.drew.metadata.exif.GpsDirectory.TAG_LATITUDE
import com.drew.metadata.exif.GpsDirectory.TAG_LATITUDE_REF
import com.drew.metadata.exif.GpsDirectory.TAG_LONGITUDE
import com.drew.metadata.exif.GpsDirectory.TAG_LONGITUDE_REF
import com.drew.metadata.exif.PanasonicRawIFD0Directory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.US_ASCII

import scala.jdk.CollectionConverters._

object ExifBlock:
  private val ASCII = 2
  private val SHORT = 3
  private val LONG = 4
  private val RATIONAL = 5

  private val HEADER_SIZE = 8
  private val ENTRY_SIZE = 12
  private val MAX_TEXT = 255

  private case class Entry(tag: Int, kind: Int, count: Int, value: Array[Byte])

  def of(metadata: Metadata): Array[Byte] =
    val main = tagsOf(metadata, classOf[ExifIFD0Directory], classOf[PanasonicRawIFD0Directory])
    val exif = tagsOf(metadata, classOf[ExifSubIFDDirectory])
    val gps = tagsOf(metadata, classOf[GpsDirectory])

    val date = List(TAG_DATETIME_ORIGINAL, TAG_SUBSECOND_TIME_ORIGINAL).flatMap(text(exif, _))
    val place =
      List(text(gps, TAG_LATITUDE_REF), angle(gps, TAG_LATITUDE), text(gps, TAG_LONGITUDE_REF), angle(gps, TAG_LONGITUDE)).flatten

    val exifAt = HEADER_SIZE
    val exifIfd = ifd(exifAt, date)
    val gpsAt = exifAt + exifIfd.length
    val gpsIfd = ifd(gpsAt, place)
    val mainAt = gpsAt + gpsIfd.length
    val mainIfd = ifd(
      mainAt,
      List(TAG_MAKE, TAG_MODEL).flatMap(text(main, _)) ++
        List(Entry(TAG_ORIENTATION, SHORT, 1, bytes(2)(_.putShort(orientation(main).toShort)))) ++
        Option.when(date.nonEmpty)(Entry(TAG_EXIF_SUB_IFD_OFFSET, LONG, 1, bytes(4)(_.putInt(exifAt)))) ++
        Option.when(place.nonEmpty)(Entry(TAG_GPS_INFO_OFFSET, LONG, 1, bytes(4)(_.putInt(gpsAt))))
    )
    bytes(HEADER_SIZE)(_.put("MM\u0000*".getBytes(US_ASCII)).putInt(mainAt)) ++ exifIfd ++ gpsIfd ++ mainIfd

  private def tagsOf(metadata: Metadata, kinds: Class[? <: Directory]*)(tag: Int): Option[Directory] =
    metadata.getDirectories.asScala.find(directory => directory.containsTag(tag) && kinds.exists(_.isInstance(directory)))

  private def orientation(tags: Int => Option[Directory]): Int =
    tags(TAG_ORIENTATION)
      .flatMap(directory => Option(directory.getInteger(TAG_ORIENTATION)))
      .filter(value => value >= 1 && value <= 8)
      .fold(1)(_.intValue)

  private def text(tags: Int => Option[Directory], tag: Int): Option[Entry] =
    tags(tag).flatMap(directory => Option(directory.getStringValue(tag))).map {
      value =>
        val terminated = value.getBytes.take(MAX_TEXT) :+ 0.toByte
        Entry(tag, ASCII, terminated.length, terminated)
    }

  private def angle(tags: Int => Option[Directory], tag: Int): Option[Entry] =
    tags(tag).flatMap(directory => Option(directory.getRationalArray(tag))).filter(_.length == 3).map {
      parts =>
        val value = bytes(parts.length * 8) {
          buffer => parts.foreach(part => buffer.putInt(part.getNumerator.toInt).putInt(part.getDenominator.toInt))
        }
        Entry(tag, RATIONAL, parts.length, value)
    }

  private def ifd(at: Int, entries: List[Entry]): Array[Byte] =
    if entries.isEmpty then Array.emptyByteArray
    else
      val tableSize = 2 + entries.size * ENTRY_SIZE + 4
      val values = ByteArrayOutputStream()
      val table = bytes(tableSize) {
        buffer =>
          buffer.putShort(entries.size.toShort)
          for entry <- entries do
            buffer.putShort(entry.tag.toShort).putShort(entry.kind.toShort).putInt(entry.count)
            if entry.value.length <= 4 then buffer.put(entry.value.padTo(4, 0.toByte))
            else
              buffer.putInt(at + tableSize + values.size)
              values.write(entry.value)
              if entry.value.length % 2 == 1 then values.write(0)
      }
      table ++ values.toByteArray

  private def bytes(size: Int)(fill: ByteBuffer => Unit): Array[Byte] =
    val buffer = ByteBuffer.allocate(size)
    fill(buffer)
    buffer.array
