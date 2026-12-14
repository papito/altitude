package altitude.core.service

import com.drew.imaging.ImageMetadataReader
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
import java.nio.file.Files
import java.nio.file.Path
import org.apache.tika.detect.DefaultDetector
import org.apache.tika.detect.Detector
import org.apache.tika.io.TikaInputStream
import org.apache.tika.metadata.{ Metadata => TikaMetadata }
import org.apache.tika.mime.{ MediaType => TikaMediaType }
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._

import altitude.core.UnreadableFileException
import altitude.core.models.AssetType
import altitude.core.models.ExtractedMetadata

object MetadataExtractionService:
  /** A file of `size` bytes being read, which keeps the first failure to read it, whatever the reader makes of that */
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
  import MetadataExtractionService.Reading

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  /** The file to extract the metadata of, opened */
  protected def open(path: Path): InputStream = FileInputStream(path.toFile)

  /**
   * The metadata the file carries, none for a format the reader does not know and a file it cannot parse. A file that cannot be
   * read is an `UnreadableFileException`: nothing extracts an asset's metadata again, so one read that fails for a moment would
   * import it without any, for good.
   *
   * The reader's own exceptions do not tell the two apart. It ends in an `IOException` (`EOFException`) at a file that is cut
   * off, and goes on without a word past a read that fails in a GIF's blocks or a video's boxes. So the stream keeps whether a
   * read of it failed ([[Reading]]).
   */
  def extract(path: Path): ExtractedMetadata =
    def unreadable(failure: IOException) = throw UnreadableFileException(failure)

    val reading =
      try Reading(open(path), Files.size(path))
      catch case failure: IOException => unreadable(failure)
    try
      val extracted = extractFrom(path, reading)
      reading.failure.foreach(unreadable)
      extracted
    finally reading.close()

  private def extractFrom(path: Path, reading: Reading): ExtractedMetadata =
    val extractedMetadata = ExtractedMetadata()

    try
      // As the reader itself reads a file: its metadata, then the directory of its name, size and modified time
      val rawMetadata: com.drew.metadata.Metadata = ImageMetadataReader.readMetadata(reading, reading.size)
      reading.noting(FileSystemMetadataReader().read(path.toFile, rawMetadata))

      for (directory: Directory <- rawMetadata.getDirectories.asScala) {
        for (tag <- directory.getTags.asScala) {
          // Each PNG text chunk is a separate directory of the same name: keep its keys instead of overwriting Textual Data
          if directory.isInstanceOf[PngDirectory] && tag.getTagType == PngDirectory.TAG_TEXTUAL_DATA then
            directory.getObject(PngDirectory.TAG_TEXTUAL_DATA).asInstanceOf[java.util.List[KeyValuePair]].asScala.foreach {
              pair => addValue(extractedMetadata, directory.getName, pair.getKey, pair.getValue.toString)
            }
          else addValue(extractedMetadata, directory.getName, tag.getTagName, tag.getDescription)
        }
        // XMP's ordinary tags hold only the property count; the property paths live in a separate map
        directory match
          case xmp: XmpDirectory =>
            xmp.getXmpProperties.asScala.foreach {
              case (key, value) => addValue(extractedMetadata, directory.getName, key, value)
            }
          case _ => ()
      }

      logger.trace(
        s"Extracted ${extractedMetadata.data.values.map(_.size).sum} values " +
          s"in ${extractedMetadata.data.size} directories from $path")
      extractedMetadata
    catch
      // The caller throws it, as it does where the reader went past it
      case _ if reading.failure.isDefined => ExtractedMetadata()
      // A format the reader does not know, or a file it cannot parse: the asset goes on without metadata, and the decoder that
      // reads its dimensions decides whether the file is usable
      case e: ImageProcessingException =>
        logger.debug(s"No metadata extracted from $path: ${e.getMessage}")
        ExtractedMetadata()
      case e: Exception =>
        logger.error("Error extracting metadata", e)
        ExtractedMetadata()

  /**
   * Skips a tag with no description (a GPS coordinate without its ref tag describes as null, which the JSON column cannot hold),
   * and strips null characters, which Postgres rejects inside a string
   */
  private def addValue(extractedMetadata: ExtractedMetadata, directoryName: String, key: String, value: String): Unit =
    Option(value).foreach(v => extractedMetadata.addValue(directoryName, key, v.replace("\u0000", "")))

  /**
   * The media type of a file by its content alone, so that it is the same for a staged file, whose name says nothing, and for one
   * under its own name in an External folder: a file that only claims to be an image is none in either
   */
  def detectAssetType(path: Path): AssetType =
    var inputStream: Option[InputStream] = None

    try
      inputStream = Some(TikaInputStream.get(path))

      val detector: Detector = new DefaultDetector
      // With nothing in the metadata, where the stream's own would give the detector the file's name
      val tikaMediaType: TikaMediaType = detector.detect(inputStream.get, new TikaMetadata)

      val assetType = AssetType(
        mediaType = tikaMediaType.getType,
        mediaSubtype = tikaMediaType.getSubtype,
        mime = tikaMediaType.getBaseType.toString)
      logger.trace(s"Detected $path as ${assetType.mime}")
      assetType

    finally if inputStream.isDefined then inputStream.get.close()
