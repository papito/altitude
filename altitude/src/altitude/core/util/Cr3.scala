package altitude.core.util

import com.drew.imaging.tiff.TiffReader
import com.drew.lang.ByteArrayReader
import com.drew.metadata.Directory
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.exif.ExifTiffHandler
import com.drew.metadata.exif.GpsDirectory
import com.drew.metadata.exif.makernotes.CanonMakernoteDirectory
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.Path
import java.util.HexFormat

import scala.util.Try
import scala.util.Using

object Cr3:
  private val METADATA_WITHIN = 1 << 20
  private val BOX_HEADER_SIZE = 8

  private val CANON_ID = HexFormat.of.parseHex("85c0b687820f11e08111f4ce462b6a48")
  private val MOVIE_VERSION = "CanonCRM".getBytes(ISO_8859_1)
  private val DIRECTORIES: Map[String, Class[? <: Directory]] = Map(
    "CMT1" -> classOf[ExifIFD0Directory],
    "CMT2" -> classOf[ExifSubIFDDirectory],
    "CMT3" -> classOf[CanonMakernoteDirectory],
    "CMT4" -> classOf[GpsDirectory]
  )

  private class BlockHandler(metadata: Metadata, directory: Class[? <: Directory]) extends ExifTiffHandler(metadata, null, 0):
    override def setTiffMarker(marker: Int): Unit = pushDirectory(directory)

  def isMovie(file: Path): Boolean =
    Using.resource(FileInputStream(file.toFile))(canonBoxes).exists {
      (kind, content) => kind == "CNCV" && content.startsWith(MOVIE_VERSION)
    }

  def metadataOf(stream: InputStream): Metadata =
    val metadata = Metadata()
    for
      (kind, block) <- canonBoxes(stream)
      directory <- DIRECTORIES.get(kind)
    do Try(TiffReader().processTiff(ByteArrayReader(block), BlockHandler(metadata, directory), 0)): Unit
    metadata

  private def canonBoxes(stream: InputStream): List[(String, Array[Byte])] =
    for
      case ("moov", moov) <- boxesIn(stream.readNBytes(METADATA_WITHIN))
      case ("uuid", content) <- boxesIn(moov) if content.startsWith(CANON_ID)
      box <- boxesIn(content.drop(CANON_ID.length))
    yield box

  private def boxesIn(content: Array[Byte]): List[(String, Array[Byte])] =
    List.unfold(0) {
      start =>
        val left = content.length - start
        Option
          .when(left >= BOX_HEADER_SIZE)(ByteBuffer.wrap(content).getInt(start).min(left))
          .filter(_ >= BOX_HEADER_SIZE)
          .map {
            size =>
              val end = start + size
              ((String(content, start + 4, 4, ISO_8859_1), content.slice(start + BOX_HEADER_SIZE, end)), end)
          }
    }
