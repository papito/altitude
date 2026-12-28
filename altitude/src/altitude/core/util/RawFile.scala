package altitude.core.util

import com.drew.imaging.FileType
import com.drew.imaging.FileTypeDetector
import com.drew.imaging.ImageMetadataReader
import com.drew.imaging.tiff.TiffMetadataReader
import com.drew.imaging.tiff.TiffProcessingException
import com.drew.lang.BufferBoundsException
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MAKE
import com.drew.metadata.exif.ExifDirectoryBase.TAG_PHOTOMETRIC_INTERPRETATION
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.nio.file.Path

import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.Using

import altitude.core.NoCameraPictureException
import altitude.core.models.RawFormat
import altitude.core.util.ImageMeasurement.MEASUREMENT_BOX_SIZE

object RawFile:
  enum Detected:
    case Covered(format: RawFormat)
    case NotCovered, NotRaw

  private val COLOR_FILTER_ARRAY = 32803
  private val LINEAR_RAW = 34892
  private val SENSOR_DATA = Set(COLOR_FILTER_ARRAY, LINEAR_RAW)
  private val TAG_DNG_VERSION = 0xc612

  def detect(file: Path): Detected =
    val signature = Using.resource(BufferedInputStream(FileInputStream(file.toFile)))(FileTypeDetector.detectFileType(_))
    signature match
      case FileType.Crw | FileType.Crx => Detected.NotCovered
      // FileTypeDetector reports any little-endian TIFF whose first directory is at offset 8 as an ARW
      case FileType.Tiff | FileType.Arw => detectTiff(file)
      case _ => RawFormat.values.find(_.signature.contains(signature)).fold(Detected.NotRaw)(Detected.Covered(_))

  private def detectTiff(file: Path): Detected =
    val directories = tiffMetadataOf(file).getDirectoriesOfType(classOf[ExifDirectoryBase]).asScala
    if !directories.exists(hasSensorData) then Detected.NotRaw
    else if directories.head.containsTag(TAG_DNG_VERSION) then Detected.Covered(RawFormat.Dng)
    else
      val make = Option(directories.head.getString(TAG_MAKE)).getOrElse("")
      RawFormat.values.find(_.make.exists(make.startsWith)).fold(Detected.NotCovered)(Detected.Covered(_))

  def hasSensorData(directory: ExifDirectoryBase): Boolean =
    Option(directory.getInteger(TAG_PHOTOMETRIC_INTERPRETATION)).exists(SENSOR_DATA(_))

  private def tiffMetadataOf(file: Path): Metadata =
    try TiffMetadataReader.readMetadata(file.toFile)
    catch case _: BufferBoundsException | _: TiffProcessingException | _: RuntimeException => Metadata()

  def cameraPicture(raw: Array[Byte]): Array[Byte] =
    EmbeddedJpeg
      .largestIn(raw)
      .filter(jpeg => jpeg.width.max(jpeg.height) >= MEASUREMENT_BOX_SIZE)
      .flatMap(_.withoutExif)
      .map(ExifCopy.intoJpeg(_, ExifBlock.of(metadataOf(raw))))
      .getOrElse(throw NoCameraPictureException(s"The largest JPEG is missing, cut off or under $MEASUREMENT_BOX_SIZE pixels"))

  private def metadataOf(raw: Array[Byte]): Metadata =
    Try(ImageMetadataReader.readMetadata(ByteArrayInputStream(raw))).getOrElse(Metadata())
