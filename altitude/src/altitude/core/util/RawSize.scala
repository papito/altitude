package altitude.core.util

import com.drew.metadata.Directory
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifDirectoryBase.TAG_IMAGE_HEIGHT
import com.drew.metadata.exif.ExifDirectoryBase.TAG_IMAGE_WIDTH
import com.drew.metadata.exif.PanasonicRawIFD0Directory
import com.drew.metadata.exif.PanasonicRawIFD0Directory._
import com.drew.metadata.exif.makernotes.CanonMakernoteDirectory
import com.drew.metadata.exif.makernotes.CanonMakernoteDirectory.TAG_SENSOR_INFO_ARRAY
import com.drew.metadata.exif.makernotes.OlympusImageProcessingMakernoteDirectory
import com.drew.metadata.exif.makernotes.OlympusImageProcessingMakernoteDirectory.TagCropHeight
import com.drew.metadata.exif.makernotes.OlympusImageProcessingMakernoteDirectory.TagCropWidth
import java.io.EOFException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Path

import scala.jdk.CollectionConverters._
import scala.util.Using

import altitude.core.models.RawFormat

object RawSize:
  private val TAG_DEFAULT_CROP_SIZE = 0xc620

  private val RAF_DIRECTORY_POINTER = 92
  private val RAF_CROPPED_SIZE = 0x111
  private val RAF_MAX_ENTRIES = 256

  def of(format: RawFormat, file: Path, metadata: Metadata): Option[(Int, Int)] =
    def first[D <: Directory](kind: Class[D]): Option[D] = Option(metadata.getFirstDirectoryOfType(kind))

    val size = format match
      case RawFormat.Nef | RawFormat.Arw | RawFormat.Dng =>
        metadata
          .getDirectoriesOfType(classOf[ExifDirectoryBase])
          .asScala
          .filter(RawFile.hasSensorData)
          .flatMap(sensorDataSize)
          .maxByOption((width, height) => width.toLong * height)
      case RawFormat.Cr2 | RawFormat.Cr3 =>
        first(classOf[CanonMakernoteDirectory]).flatMap(numbers(_, TAG_SENSOR_INFO_ARRAY)).collect {
          case Seq(_, _, _, _, _, left, top, right, bottom, _*) => (right - left + 1, bottom - top + 1)
        }
      case RawFormat.Raf => rafSize(file)
      case RawFormat.Orf => first(classOf[OlympusImageProcessingMakernoteDirectory]).flatMap(pair(_, TagCropWidth, TagCropHeight))
      case RawFormat.Rw2 =>
        for
          sensor <- first(classOf[PanasonicRawIFD0Directory])
          (left, top) <- pair(sensor, TagSensorLeftBorder, TagSensorTopBorder)
          (right, bottom) <- pair(sensor, TagSensorRightBorder, TagSensorBottomBorder)
        yield (right - left, bottom - top)
    size.filter((width, height) => width > 0 && height > 0)

  private def sensorDataSize(directory: Directory): Option[(Int, Int)] =
    numbers(directory, TAG_DEFAULT_CROP_SIZE)
      .collect { case Seq(width, height) => (width, height) }
      .orElse(pair(directory, TAG_IMAGE_WIDTH, TAG_IMAGE_HEIGHT))

  private def numbers(directory: Directory, tag: Int): Option[Seq[Int]] =
    directory.getObject(tag) match
      // getIntArray returns null for an array of unsigned 32-bit values, which metadata-extractor keeps as longs
      case longs: Array[Long] => Some(longs.map(_.toInt).toSeq)
      case _ => Option(directory.getIntArray(tag)).map(_.toSeq)

  private def pair(directory: Directory, first: Int, second: Int): Option[(Int, Int)] =
    for
      one <- Option(directory.getInteger(first))
      other <- Option(directory.getInteger(second))
    yield (one, other)

  private def rafSize(file: Path): Option[(Int, Int)] =
    Using.resource(RandomAccessFile(file.toFile, "r")) {
      raf =>
        try
          raf.seek(RAF_DIRECTORY_POINTER)
          raf.seek(raf.readInt() & 0xffffffffL)
          Iterator
            .fill(raf.readInt().min(RAF_MAX_ENTRIES)) {
              val tag = raf.readUnsignedShort()
              val value = new Array[Byte](raf.readUnsignedShort())
              raf.readFully(value)
              (tag, value)
            }
            .collectFirst {
              case (RAF_CROPPED_SIZE, value) if value.length == 4 =>
                val size = ByteBuffer.wrap(value)
                (size.getShort(2) & 0xffff, size.getShort(0) & 0xffff)
            }
        catch case _: EOFException => None
    }
