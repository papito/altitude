package altitude.core.util

import com.drew.imaging.FileType
import com.drew.imaging.FileTypeDetector
import com.drew.imaging.jpeg.JpegSegmentReader
import com.drew.imaging.jpeg.JpegSegmentType
import com.drew.imaging.png.PngChunkReader
import com.drew.imaging.png.PngChunkType
import com.drew.lang.SequentialByteArrayReader
import com.drew.metadata.exif.ExifDirectoryBase._
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifThumbnailDirectory.TAG_THUMBNAIL_LENGTH
import com.drew.metadata.exif.ExifThumbnailDirectory.TAG_THUMBNAIL_OFFSET
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.Arrays
import java.util.Objects
import java.util.zip.CRC32

import scala.jdk.CollectionConverters._
import scala.util.Try

import altitude.core.ImageException

/**
 * Copies the EXIF of an original into the edited photo made from it. An EXIF block is a TIFF structure: a header and directories
 * (IFDs) of entries, which point to their values by offset. A camera's MakerNote holds offsets that only its maker knows, so the
 * block is changed in place and nothing in it moves.
 */
object ExifCopy:

  // What comes before the block in a segment of a JPEG
  private val PREAMBLE = "Exif\u0000\u0000".getBytes(US_ASCII)
  // The length of a segment is two bytes, which count themselves
  private val MAX_SEGMENT_PAYLOAD = 0xffff - 2
  // The signature and the IHDR chunk, which every PNG starts with
  private val PNG_START = 33

  private val ENTRY_SIZE = 12
  private val SHORT = 3
  private val LONG = 4
  private val SRGB = 1

  /**
   * `edited`, an sRGB JPEG or PNG of the given size with no EXIF, with that of `original`: upright, as sRGB, with the new size,
   * and without the pictures in it, which show what the Edit may have cropped out. An original with no EXIF, or of a format whose
   * EXIF is not read, gives `edited` as it is.
   *
   * A failure where the EXIF cannot be carried over: it cannot be read safely, it is too large for a JPEG, or the original is a
   * TIFF, whose metadata is spread over the whole file.
   */
  def withExif(edited: Array[Byte], original: Array[Byte], width: Int, height: Int): Try[Array[Byte]] = Try {
    exifOf(original).fold(edited) {
      exif =>
        correct(opened(exif), width, height)
        if typeOf(edited) == FileType.Png then intoPng(edited, exif) else intoJpeg(edited, exif)
    }
  }

  private def typeOf(file: Array[Byte]): FileType = FileTypeDetector.detectFileType(new ByteArrayInputStream(file))

  /** A copy of the file's EXIF block, from its TIFF header on */
  private def exifOf(file: Array[Byte]): Option[Array[Byte]] =
    val reader = new SequentialByteArrayReader(file)
    typeOf(file) match
      case FileType.Jpeg =>
        val segments = JpegSegmentReader.readSegments(reader, List(JpegSegmentType.APP1).asJava)
        segments.getSegments(JpegSegmentType.APP1).asScala.find(_.startsWith(PREAMBLE)).map(_.drop(PREAMBLE.length))
      case FileType.Png => new PngChunkReader().extract(reader, Set(PngChunkType.eXIf).asJava).asScala.headOption.map(_.getBytes)
      case FileType.Tiff => throw ImageException("The metadata of a TIFF cannot be copied")
      case _ => None

  /** The block in its own byte order. The buffer throws at a read or a write outside it, a negative offset included. */
  private def opened(exif: Array[Byte]): ByteBuffer =
    val block = ByteBuffer.wrap(exif)
    block.getShort(0) match
      case 0x4949 => block.order(ByteOrder.LITTLE_ENDIAN)
      case 0x4d4d => block.order(ByteOrder.BIG_ENDIAN)
      case _ => throw ImageException("The EXIF has no byte order")
    if block.getShort(2) != 42 then throw ImageException("The EXIF has no TIFF header")
    block

  extension (block: ByteBuffer)
    private def unsignedShort(at: Int): Int = block.getShort(at) & 0xffff

    /** Where the offset of the directory after `ifd` stands */
    private def nextIfdAt(ifd: Int): Int =
      val size = 2 + block.unsignedShort(ifd) * ENTRY_SIZE
      Objects.checkFromIndexSize(ifd, size, block.limit) + size

    /** Where the entries of a tag stand: one at most, unless the file is malformed */
    private def entries(ifd: Int, tag: Int): Seq[Int] =
      (ifd + 2 until block.nextIfdAt(ifd) by ENTRY_SIZE).filter(block.unsignedShort(_) == tag)

    /** The numbers that a tag holds, none where it is absent */
    private def numbers(ifd: Int, tag: Int): Seq[Long] =
      block.entries(ifd, tag).headOption.toSeq.flatMap {
        entry =>
          val count = block.getInt(entry + 4)
          val (size, read) = block.unsignedShort(entry + 2) match
            case SHORT => (2, (at: Int) => block.unsignedShort(at).toLong)
            case LONG => (4, (at: Int) => block.getInt(at) & 0xffffffffL)
            case other => throw ImageException(s"The EXIF has an offset or a length of type $other")
          val start = if count.toLong * size <= 4 then entry + 8 else block.getInt(entry + 8)
          (0 until count).map(index => read(start + index * size))
      }

    private def set(ifd: Int, tag: Int, value: Int): Unit =
      for entry <- block.entries(ifd, tag) do
        (block.unsignedShort(entry + 2), block.getInt(entry + 4)) match
          case (SHORT, 1) => block.putShort(entry + 8, value.toShort): Unit
          case (LONG, 1) => block.putInt(entry + 8, value): Unit
          case (other, count) => throw ImageException(s"The EXIF has $count values of type $other for tag $tag")

  private def correct(block: ByteBuffer, width: Int, height: Int): Unit =
    val first = block.getInt(4)
    val nextAt = block.nextIfdAt(first)
    val thumbnailIfd = block.getInt(nextAt)
    val exifIfd = block.entries(first, ExifIFD0Directory.TAG_EXIF_SUB_IFD_OFFSET).headOption.map(entry => block.getInt(entry + 8))
    val ifds = List(first, thumbnailIfd) ++ exifIfd
    if ifds.distinct != ifds then throw ImageException("The EXIF directories form a loop")

    if thumbnailIfd != 0 then blankThumbnail(block, thumbnailIfd)
    // Every one, as a MakerNote can hold a larger preview that nothing outside it points to
    blankJpegs(block.array)

    block.set(first, TAG_ORIENTATION, 1)
    block.set(first, TAG_IMAGE_WIDTH, width)
    block.set(first, TAG_IMAGE_HEIGHT, height)
    for ifd <- exifIfd do
      block.set(ifd, TAG_COLOR_SPACE, SRGB)
      block.set(ifd, TAG_EXIF_IMAGE_WIDTH, width)
      block.set(ifd, TAG_EXIF_IMAGE_HEIGHT, height)
    // Cuts off the directory of the thumbnail
    block.putInt(nextAt, 0): Unit

  private def blankThumbnail(block: ByteBuffer, ifd: Int): Unit =
    for (offsets, lengths) <- List((TAG_THUMBNAIL_OFFSET, TAG_THUMBNAIL_LENGTH), (TAG_STRIP_OFFSETS, TAG_STRIP_BYTE_COUNTS)) do
      val pieces = block.numbers(ifd, offsets).zip(block.numbers(ifd, lengths))
      if pieces.nonEmpty then blank(block.array, pieces.map(_._1).min, pieces.map(_ + _).max)

  /** Blanks what the block holds of a range, which may reach past its end where the file was cut */
  private def blank(exif: Array[Byte], from: Long, until: Long): Unit =
    Arrays.fill(exif, from.min(exif.length).toInt, until.min(exif.length).toInt, 0.toByte)

  /** From each start of an image to its end, or to that of the block. A JPEG can hold one of its own, so they are counted. */
  private def blankJpegs(exif: Array[Byte]): Unit =
    var (start, depth) = (0, 0)
    for at <- 0 until exif.length - 1 if exif(at) == 0xff.toByte do
      exif(at + 1) & 0xff match
        // The next marker follows at once, unlike where the two bytes are only data
        case 0xd8 if exif.lift(at + 2).contains(0xff.toByte) =>
          if depth == 0 then start = at
          depth += 1
        case 0xd9 if depth > 0 =>
          depth -= 1
          if depth == 0 then blank(exif, start, at + 2)
        case _ => ()
    if depth > 0 then blank(exif, start, exif.length)

  private def intoJpeg(jpeg: Array[Byte], exif: Array[Byte]): Array[Byte] =
    val payload = PREAMBLE.length + exif.length
    if payload > MAX_SEGMENT_PAYLOAD then throw ImageException(s"The EXIF is too large for a JPEG, ${exif.length} bytes")
    ByteBuffer
      .allocate(jpeg.length + 4 + payload)
      .put(jpeg, 0, 2)
      .putShort(0xffe1.toShort)
      .putShort((payload + 2).toShort)
      .put(PREAMBLE)
      .put(exif)
      .put(jpeg, 2, jpeg.length - 2)
      .array

  private def intoPng(png: Array[Byte], exif: Array[Byte]): Array[Byte] =
    val typed = "eXIf".getBytes(US_ASCII) ++ exif
    val crc = new CRC32
    crc.update(typed)
    ByteBuffer
      .allocate(png.length + 8 + typed.length)
      .put(png, 0, PNG_START)
      .putInt(exif.length)
      .put(typed)
      .putInt(crc.getValue.toInt)
      .put(png, PNG_START, png.length - PNG_START)
      .array
