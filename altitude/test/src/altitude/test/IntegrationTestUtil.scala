package altitude.test

import io.undertow.Undertow
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.TimeZone
import java.util.zip.CRC32
import javax.imageio.ImageIO
import org.apache.commons.io.FileUtils
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs
import org.scalatest.Assertions

import scala.annotation.tailrec
import scala.util.Failure
import scala.util.Try

import altitude.core.Altitude
import altitude.core.Const as C
import altitude.core.models.ImportAsset

object IntegrationTestUtil {

  /** Runs `f` with the JVM default time zone set to `zoneId`, restoring the original zone afterwards */
  def withJvmTimeZone[T](zoneId: String)(f: => T): T = {
    val original = TimeZone.getDefault
    TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
    try f
    finally TimeZone.setDefault(original)
  }

  /** Runs `f` with these system properties set, and then puts back what each was, as the test run itself may have one */
  def withSystemProperties[T](properties: (String, String)*)(f: => T): T = {
    val before = properties.map((name, value) => name -> Option(System.setProperty(name, value)))
    try f
    finally before.foreach((name, value) => value.fold(System.clearProperty(name))(System.setProperty(name, _)))
  }

  def createFileStoreDir(testApp: Altitude): Unit = {
    val dataDir = new File(testApp.config.getString(C.Conf.FS_DATA_DIR))

    if (dataDir.exists()) emptyDirectory(dataDir) else FileUtils.forceMkdir(dataDir)
  }

  /**
   * Deletes what is in the directory. A purge that the test before only queued may still be deleting files of it, and one that
   * goes while the directory is read fails the read, so it starts over with what is left, a moment later: on Windows a file that
   * a reader still has open cannot be deleted until it is closed. Not for ever: a file that cannot be deleted in about a second
   * fails the test.
   */
  @tailrec def emptyDirectory(directory: File, attempts: Int = 20): Unit =
    Try(FileUtils.cleanDirectory(directory)) match {
      case Failure(_: IOException) if attempts > 1 =>
        Thread.sleep(50)
        emptyDirectory(directory, attempts - 1)
      case emptied => emptied.get
    }

  /**
   * A symbolic link at `link` to `target`, or the test is cancelled where the system makes none: on Windows without the privilege
   * or Developer Mode, or on a file system that has no links. A link that is there already, or no folder for it, fails the test
   * as any other mistake of its own.
   */
  def symbolicLink(link: Path, target: Path): Path =
    try Files.createSymbolicLink(link, target)
    catch {
      case e @ (_: FileAlreadyExistsException | _: NoSuchFileException) => throw e
      case e @ (_: UnsupportedOperationException | _: FileSystemException) =>
        Assertions.cancel(s"No symbolic link can be made here: $e")
    }

  /** The base URL of a started server that listens on localhost, at the port the system picked for it */
  def addressOf(server: Undertow): String =
    s"http://localhost:${server.getListenerInfo.get(0).getAddress.asInstanceOf[InetSocketAddress].getPort}"

  /** A file system resource as an import asset; the pipeline stages a copy, so the resource is never touched */
  def fileToImportAsset(file: File): ImportAsset =
    new ImportAsset(fileName = file.getName, path = file.toPath)

  def getImportAsset(relPath: String): ImportAsset = {
    val file = TestResources.importFile(relPath).toFile

    val fileImportAsset = fileToImportAsset(file)
    fileImportAsset
  }

  /**
   * SHA-256 in lowercase hex computed with the JDK directly, deliberately bypassing `Sha256`, so a test checks a stored checksum
   * independently of the code under test
   */
  def jdkSha256Hex(bytes: Array[Byte]): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  /** A Preview's bytes decoded as stored, its alpha channel included; the app under test has loaded the OpenCV natives */
  def decodePreview(bytes: Array[Byte]): Mat = Imgcodecs.imdecode(new MatOfByte(bytes*), Imgcodecs.IMREAD_UNCHANGED)

  def generateRandomImagBytesBgr(dimensions: Int = 50): Array[Byte] = {
    val w = dimensions
    val h = dimensions
    val bufferedImage = new BufferedImage(w, h, BufferedImage.TYPE_4BYTE_ABGR)

    var y = 0
    while (y < h) {
      var x = 0
      while (x < w) {
        val a = (Math.random * 256).toInt
        val r = (Math.random * 256).toInt
        val g = (Math.random * 256).toInt
        val b = (Math.random * 256).toInt
        val p = (a << 24) | (r << 16) | (g << 8) | b
        bufferedImage.setRGB(x, y, p)
        x += 1
      }
      y += 1
    }

    val byteArrayOutputStream = new ByteArrayOutputStream()
    ImageIO.write(bufferedImage, "png", byteArrayOutputStream)
    byteArrayOutputStream.toByteArray
  }

  /** Insert a valid PNG text chunk just before IEND; repeated calls preserve earlier chunks and their order. */
  def pngWithTextChunk(bytes: Array[Byte], key: String, value: String): Array[Byte] = {
    val payload = (key + "\u0000" + value).getBytes(StandardCharsets.ISO_8859_1)
    pngWithChunk(bytes, "tEXt", payload)
  }

  /** Uncompressed international text includes compression, language and translated-key fields before the UTF-8 value. */
  def pngWithInternationalTextChunk(bytes: Array[Byte], key: String, value: String): Array[Byte] =
    pngWithChunk(bytes, "iTXt", (key + "\u0000\u0000\u0000\u0000\u0000" + value).getBytes(StandardCharsets.UTF_8))

  private def pngWithChunk(bytes: Array[Byte], kind: String, payload: Array[Byte]): Array[Byte] = {
    val chunkType = kind.getBytes(StandardCharsets.US_ASCII)
    val crc = new CRC32()
    crc.update(chunkType)
    crc.update(payload)
    val output = new ByteArrayOutputStream()
    val data = new DataOutputStream(output)
    data.write(bytes, 0, bytes.length - 12)
    data.writeInt(payload.length)
    data.write(chunkType)
    data.write(payload)
    data.writeInt(crc.getValue.toInt)
    data.write(bytes, bytes.length - 12, 12)
    output.toByteArray
  }

  /** The WebP, a lossy one without alpha, in the extended format with this EXIF chunk after the image */
  def webpWithExif(webp: Array[Byte], width: Int, height: Int, exif: Array[Byte]): Array[Byte] = {
    def littleEndian(number: Int, bytes: Int) = Array.tabulate(bytes)(index => (number >> 8 * index).toByte)
    def chunk(kind: String, content: Array[Byte]) =
      kind.getBytes(StandardCharsets.US_ASCII) ++ littleEndian(content.length, bytes = 4) ++ content.padTo(
        content.length + content.length % 2,
        0.toByte)

    val hasExif = 8
    val header = littleEndian(hasExif, bytes = 4) ++ littleEndian(width - 1, bytes = 3) ++ littleEndian(height - 1, bytes = 3)
    chunk("RIFF", "WEBP".getBytes(StandardCharsets.US_ASCII) ++ chunk("VP8X", header) ++ webp.drop(12) ++ chunk("EXIF", exif))
  }
}
