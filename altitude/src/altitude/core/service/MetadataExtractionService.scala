package altitude.core.service

import com.drew.imaging.ImageProcessingException
import com.drew.lang.KeyValuePair
import com.drew.metadata.Directory
import com.drew.metadata.file.FileSystemMetadataReader
import com.drew.metadata.png.PngDirectory
import com.drew.metadata.xmp.XmpDirectory
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.Files
import java.nio.file.Path
import org.apache.tika.detect.DefaultDetector
import org.apache.tika.io.TikaInputStream
import org.apache.tika.metadata.{ Metadata => TikaMetadata }
import org.apache.tika.mime.{ MediaType => TikaMediaType }
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._
import scala.util.Using

import altitude.core.UnreadableFileException
import altitude.core.models.AssetType
import altitude.core.models.ExtractedMetadata
import altitude.core.models.RawFormat
import altitude.core.util.RawFile
import altitude.core.util.RawFile.Detected
import altitude.core.util.RawSize

object MetadataExtractionService:
  private val QUICKTIME = TikaMediaType.video("quicktime")
  private val MP4 = TikaMediaType.video("mp4")

  private class Reading(file: InputStream, val size: Long) extends FilterInputStream(file):
    var failure: Option[IOException] = None

    def noting[A](read: => A): A =
      try read
      catch
        case e: IOException =>
          if failure.isEmpty then failure = Some(e)
          throw e

    override def read(): Int = noting(super.read())
    override def read(bytes: Array[Byte], offset: Int, length: Int): Int = noting(super.read(bytes, offset, length))
    override def skip(count: Long): Long = noting(super.skip(count))
    override def available(): Int = noting(super.available())

class MetadataExtractionService:
  import MetadataExtractionService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  protected def open(path: Path): InputStream = FileInputStream(path.toFile)

  def extract(path: Path, rawFormat: Option[RawFormat] = None): ExtractedMetadata =
    def unreadable(failure: IOException) = throw UnreadableFileException(failure)

    val reading =
      try Reading(open(path), Files.size(path))
      catch case failure: IOException => unreadable(failure)
    try
      val extracted = extractFrom(path, reading, rawFormat)
      // metadata-extractor swallows a failed read inside GIF blocks and video boxes and returns what it has
      reading.failure.foreach(unreadable)
      extracted
    finally reading.close()

  private def extractFrom(path: Path, reading: Reading, rawFormat: Option[RawFormat]): ExtractedMetadata =
    val extractedMetadata = ExtractedMetadata()

    try
      val rawMetadata: com.drew.metadata.Metadata = RawFile.metadataOf(reading, reading.size)
      reading.noting(FileSystemMetadataReader().read(path.toFile, rawMetadata))

      for (directory: Directory <- rawMetadata.getDirectories.asScala) {
        for (tag <- directory.getTags.asScala) {
          // Every PNG text chunk has the same directory and tag name, so by those each would overwrite the last
          if directory.isInstanceOf[PngDirectory] && tag.getTagType == PngDirectory.TAG_TEXTUAL_DATA then
            directory.getObject(PngDirectory.TAG_TEXTUAL_DATA).asInstanceOf[java.util.List[KeyValuePair]].asScala.foreach {
              pair => addValue(extractedMetadata, directory.getName, pair.getKey, pair.getValue.toString)
            }
          else addValue(extractedMetadata, directory.getName, tag.getTagName, tag.getDescription)
        }
        // An XMP directory's tags hold only the number of properties
        directory match
          case xmp: XmpDirectory =>
            xmp.getXmpProperties.asScala.foreach {
              case (key, value) => addValue(extractedMetadata, directory.getName, key, value)
            }
          case _ => ()
      }
      for
        format <- rawFormat
        (width, height) <- reading.noting(RawSize.of(format, path, rawMetadata))
      do extractedMetadata.addRawSize(width, height)

      logger.trace(
        s"Extracted ${extractedMetadata.data.values.map(_.size).sum} values " +
          s"in ${extractedMetadata.data.size} directories from $path")
      extractedMetadata
    catch
      case _ if reading.failure.isDefined => ExtractedMetadata()
      case e: ImageProcessingException =>
        logger.debug(s"No metadata extracted from $path: ${e.getMessage}")
        ExtractedMetadata()
      case e: Exception =>
        logger.error("Error extracting metadata", e)
        ExtractedMetadata()

  private def addValue(extractedMetadata: ExtractedMetadata, directoryName: String, key: String, value: String): Unit =
    // PostgreSQL refuses a null character in jsonb
    Option(value).foreach(v => extractedMetadata.addValue(directoryName, key, v.replace("\u0000", "")))

  def detectAssetType(path: Path): AssetType =
    val assetType = RawFile.detect(path) match
      case Detected.Covered(format) => format.assetType
      case Detected.NotCovered => assetTypeOf(TikaMediaType.OCTET_STREAM)
      case Detected.NotRaw =>
        Using.resource(TikaInputStream.get(path))(file => assetTypeOf(detectWithTika(file)))
    logger.trace(s"Detected $path as ${assetType.mime}")
    assetType

  private def detectWithTika(file: TikaInputStream): TikaMediaType =
    val detected = DefaultDetector().detect(file, TikaMetadata())
    // Tika knows an MP4 only by the brands mp41 and mp42, and takes isom, avc1 and others for QuickTime
    if detected == QUICKTIME && isMp4(file.readNBytes(12)) then MP4 else detected

  private def isMp4(header: Array[Byte]): Boolean =
    val (box, brand) = String(header, ISO_8859_1).drop(4).splitAt(4)
    box == "ftyp" && brand.length == 4 && brand != "qt  "

  private def assetTypeOf(mediaType: TikaMediaType): AssetType =
    AssetType(mediaType = mediaType.getType, mediaSubtype = mediaType.getSubtype, mime = mediaType.getBaseType.toString)
