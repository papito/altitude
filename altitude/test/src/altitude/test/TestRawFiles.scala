package altitude.test

import com.drew.metadata.exif.ExifDirectoryBase.TAG_DATETIME_ORIGINAL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_EXPOSURE_TIME
import com.drew.metadata.exif.ExifDirectoryBase.TAG_FNUMBER
import com.drew.metadata.exif.ExifDirectoryBase.TAG_FOCAL_LENGTH
import com.drew.metadata.exif.ExifDirectoryBase.TAG_ISO_EQUIVALENT
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MAKE
import com.drew.metadata.exif.ExifDirectoryBase.TAG_MODEL
import com.drew.metadata.exif.ExifDirectoryBase.TAG_ORIENTATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_PHOTOMETRIC_INTERPRETATION
import com.drew.metadata.exif.ExifDirectoryBase.TAG_SUB_IFD_OFFSET
import com.drew.metadata.exif.ExifDirectoryBase.TAG_SUBSECOND_TIME_ORIGINAL
import com.drew.metadata.exif.ExifIFD0Directory.TAG_EXIF_SUB_IFD_OFFSET
import com.drew.metadata.exif.ExifIFD0Directory.TAG_GPS_INFO_OFFSET
import com.drew.metadata.exif.GpsDirectory.TAG_LATITUDE
import com.drew.metadata.exif.GpsDirectory.TAG_LATITUDE_REF
import com.drew.metadata.exif.GpsDirectory.TAG_LONGITUDE
import com.drew.metadata.exif.GpsDirectory.TAG_LONGITUDE_REF
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import javax.imageio.ImageIO

import altitude.core.models.PublicMetadata
import altitude.core.models.RawFormat

/**
 * Raw files made at test time, so no binaries live in git: the header and the tags by which a format is recognized, then the
 * JPEGs that the camera put inside. There is no sensor data behind the tags.
 */
object TestRawFiles {
  val COLOR_FILTER_ARRAY = 32803

  private val LINEAR_RAW = 34892
  private val TAG_DNG_VERSION = 0xc612

  /** What a tag holds: a SHORT, an ASCII text, BYTEs, LONGs, RATIONALs, or the directories that it points to */
  type Value = Int | String | Array[Byte] | Longs | Rationals | List[Directory]

  case class Longs(numbers: Int*)

  /** Fractions, each a numerator and a denominator */
  case class Rationals(fractions: (Int, Int)*)

  /** A TIFF directory (IFD), with its entries sorted by tag */
  case class Directory(entries: (Int, Value)*)

  /** The header of an RW2, whose first directory is at offset 24 */
  val RW2_HEADER: String = "IIU\u0000\u0018".padTo(24, '\u0000')

  private val RGB = Directory(TAG_PHOTOMETRIC_INTERPRETATION -> 2)
  private val SENSOR = Directory(TAG_PHOTOMETRIC_INTERPRETATION -> COLOR_FILTER_ARRAY)

  /** The metadata of a photo: a camera with its exposure, a quarter turn, a capture date and a position in the southwest */
  val DETAILS: Directory = Directory(
    TAG_MAKE -> "NIKON CORPORATION",
    TAG_MODEL -> "NIKON Df",
    TAG_ORIENTATION -> 6,
    TAG_EXIF_SUB_IFD_OFFSET -> List(
      Directory(
        TAG_EXPOSURE_TIME -> Rationals((1, 250)),
        TAG_FNUMBER -> Rationals((28, 10)),
        TAG_ISO_EQUIVALENT -> 400,
        TAG_DATETIME_ORIGINAL -> "2017:05:07 14:31:00",
        TAG_FOCAL_LENGTH -> Rationals((850, 10)),
        TAG_SUBSECOND_TIME_ORIGINAL -> "50"
      )),
    TAG_GPS_INFO_OFFSET -> List(
      Directory(
        TAG_LATITUDE_REF -> "S",
        TAG_LATITUDE -> Rationals((34, 1), (60, 2), (0, 1)),
        TAG_LONGITUDE_REF -> "W",
        TAG_LONGITUDE -> Rationals((58, 1), (30, 1), (0, 1))
      ))
  )

  /** The details that the app shows of a photo with this metadata */
  val SHOWN_DETAILS: PublicMetadata = PublicMetadata(
    deviceModel = Some("NIKON Df"),
    fNumber = Some("f/2.8"),
    focalLength = Some("85 mm"),
    iso = Some("400"),
    exposureTime = Some("1/250 sec"),
    dateTimeOriginal = Some("2017:05:07 14:31:00")
  )

  /** Runs `read` on a temporary file with this content */
  def fromFile[A](content: Array[Byte])(read: Path => A): A = {
    val file = Files.createTempFile("raw", "")
    try read(Files.write(file, content))
    finally Files.delete(file)
  }

  /** A black JPEG that decodes */
  def jpeg(width: Int, height: Int): Array[Byte] = {
    val bytes = new ByteArrayOutputStream
    ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", bytes): Unit
    bytes.toByteArray
  }

  /** A file of the format with the JPEGs inside, in their order. The DNG is one converted from a Nikon NEF. */
  def raw(format: RawFormat, jpegs: Array[Byte]*): Array[Byte] = format match {
    case RawFormat.Cr2 =>
      tiff(Directory(TAG_MAKE -> "Canon"), jpegs, header = "II*\u0000\u0010\u0000\u0000\u0000CR\u0002".padTo(16, '\u0000'))
    case RawFormat.Cr3 => cr3(canonBoxes(Directory(TAG_MAKE -> "Canon")), jpegs*)
    case RawFormat.Nef => tiff(Directory(TAG_MAKE -> "NIKON CORPORATION", TAG_SUB_IFD_OFFSET -> List(RGB, SENSOR)), jpegs)
    case RawFormat.Arw => tiff(Directory(TAG_MAKE -> "SONY", TAG_SUB_IFD_OFFSET -> List(SENSOR)), jpegs)
    case RawFormat.Raf => "FUJIFILMCCD-RAW 0201".padTo(148, '\u0000').getBytes(ISO_8859_1) ++ jpegs.flatten
    case RawFormat.Orf => tiff(Directory(TAG_MAKE -> "OLYMPUS CORPORATION"), jpegs, header = "IIRO\b\u0000\u0000\u0000")
    case RawFormat.Rw2 => tiff(Directory(TAG_MAKE -> "Panasonic"), jpegs, header = RW2_HEADER)
    case RawFormat.Dng =>
      tiff(
        Directory(
          TAG_MAKE -> "NIKON CORPORATION",
          TAG_SUB_IFD_OFFSET -> List(Directory(TAG_PHOTOMETRIC_INTERPRETATION -> LINEAR_RAW)),
          TAG_DNG_VERSION -> Array[Byte](1, 4, 0, 0)),
        jpegs,
        header = "MM\u0000*\u0000\u0000\u0000\b"
      )
  }

  /** An NEF with a black Camera picture, 900 pixels high */
  def nef(width: Int): Array[Byte] = raw(RawFormat.Nef, jpeg(width, 900))

  /** An RW2 shot in portrait: its own tag says so, while the JPEGs inside carry no orientation */
  def portrait(jpegs: Array[Byte]*): Array[Byte] = tiff(Directory(TAG_ORIENTATION -> 6), jpegs, RW2_HEADER)

  /**
   * The boxes in which a CR3 keeps this metadata. The EXIF and GPS directories, which a tag points to in other formats, are each
   * a TIFF of their own.
   */
  def canonBoxes(details: Directory): Seq[Array[Byte]] = {
    def pointedTo(from: Int) = details.entries.collectFirst { case (`from`, List(directory: Directory)) => directory }
    val main = Directory(details.entries.filterNot { case (_, value) => value.isInstanceOf[List[?]] }*)

    box("CMT1", tiff(main)) +:
      List("CMT2" -> TAG_EXIF_SUB_IFD_OFFSET, "CMT4" -> TAG_GPS_INFO_OFFSET).flatMap {
        case (kind, tag) => pointedTo(tag).map(directory => box(kind, tiff(directory)))
      }
  }

  /** A CR3 with these boxes in the place where Canon keeps the metadata, followed by the JPEGs in the given order */
  def cr3(canonBoxes: Seq[Array[Byte]], jpegs: Array[Byte]*): Array[Byte] = {
    val canonId = HexFormat.of.parseHex("85c0b687820f11e08111f4ce462b6a48")
    box("ftyp", "crx \u0000\u0000\u0000\u0001crx isom".getBytes(ISO_8859_1)) ++
      box("moov", box("uuid", canonId +: canonBoxes*)) ++
      box("mdat", jpegs*)
  }

  /** A box of the ISO base media format: its size, its type and its content */
  def box(kind: String, content: Array[Byte]*): Array[Byte] = {
    val size = 8 + content.map(_.length).sum
    ByteBuffer.allocate(8).putInt(size).put(kind.getBytes(ISO_8859_1)).array ++ content.flatten
  }

  /**
   * A TIFF with this first directory, followed by the JPEGs. The directory comes right after the header, which has to give that
   * offset and the byte order.
   */
  def tiff(first: Directory, jpegs: Seq[Array[Byte]] = Nil, header: String = "II*\u0000\b\u0000\u0000\u0000"): Array[Byte] = {
    val order = if (header.startsWith("II")) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
    val file = ByteBuffer.allocate(4096).order(order).put(header.getBytes(ISO_8859_1))
    write(file, first): Unit
    file.array.take(file.position) ++ jpegs.flatten
  }

  /** Writes the directory at the buffer's position, then what its tags point to, and returns the offset of the directory */
  private def write(file: ByteBuffer, directory: Directory): Int = {
    val start = file.position
    val table = file.duplicate.order(file.order).putShort(directory.entries.size.toShort)
    file.position(start + 2 + directory.entries.size * 12 + 4)

    def bytes(size: Int)(fill: ByteBuffer => Unit): Array[Byte] = {
      val buffer = ByteBuffer.allocate(size).order(file.order)
      fill(buffer)
      buffer.array
    }

    def longs(numbers: Seq[Int]) = (4, numbers.size, bytes(4 * numbers.size)(buffer => numbers.foreach(buffer.putInt)))

    for ((tag, value) <- directory.entries) {
      val (kind, count, data) = value match {
        case bytes: Array[Byte] => (1, bytes.length, bytes)
        case text: String => (2, text.length + 1, (text + "\u0000").getBytes(ISO_8859_1))
        case number: Int => (3, 1, bytes(2)(_.putShort(number.toShort): Unit))
        case Rationals(fractions*) =>
          (
            5,
            fractions.size,
            bytes(8 * fractions.size)(buffer => fractions.foreach { case (n, d) => buffer.putInt(n).putInt(d) }))
        case Longs(numbers*) => longs(numbers)
        case directories: List[Directory] => longs(directories.map(write(file, _)))
      }
      table.putShort(tag.toShort).putShort(kind.toShort).putInt(count)
      if (data.length <= 4) table.put(data.padTo(4, 0.toByte))
      else {
        table.putInt(file.position)
        file.put(data)
      }
    }
    start
  }
}
