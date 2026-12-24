package altitude.core.unit

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.StorageException
import altitude.core.routes.RangeStreaming
import altitude.core.routes.RangeStreaming.OriginalWindow
import altitude.core.service.filestore.LocalOriginal

@DoNotDiscover class RangeStreamingTests extends AnyFunSuite {
  private val MIME = "video/mp4"

  private def withFile(bytes: Array[Byte])(test: Path => Unit): Unit =
    val path = Files.createTempFile("range-streaming", ".bin")
    try
      Files.write(path, bytes)
      test(path)
    finally Files.deleteIfExists(path)

  private def opened(path: Path): FileChannel = FileChannel.open(path, StandardOpenOption.READ)

  /** A client that takes `accepted` bytes and then goes away, failing every later write with `failure` */
  private class DepartingClient(accepted: Int, failure: => IOException) extends OutputStream:
    val received = ByteArrayOutputStream()

    override def write(b: Int): Unit = write(Array(b.toByte), 0, 1)

    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
      if received.size + length > accepted then throw failure
      received.write(bytes, offset, length)

  test("Streaming writes the complete requested file range") {

    /**
     * Setup:
     *
     * A 1,000-byte temporary file of counting bytes.
     *
     * Assertions:
     *
     * A 50-byte window from byte 100 writes exactly that slice of the file.
     */
    val bytes = Array.tabulate[Byte](1000)(_.toByte)

    withFile(bytes) {
      path =>
        val out = ByteArrayOutputStream()
        OriginalWindow(LocalOriginal(opened(path)), "a.bin", 100, 50, MIME).writeBytesTo(out)
        out.toByteArray shouldBe bytes.slice(100, 150)
    }
  }

  test("Streaming ends without error when a client disconnects") {

    /**
     * Setup:
     *
     * A 100,000-byte file written to clients that take the first 50,000 bytes and then refuse every write, with a
     * ClosedChannelException or a "Broken pipe" IOException.
     *
     * Assertions:
     *
     * Either way the window ends without an exception, the client holds an unbroken start of the file, and the file is closed: a
     * player drops the connection whenever it has what it wants.
     *
     * Edge cases:
     *
     * A client that refuses the very first write.
     */
    val bytes = Array.tabulate[Byte](100000)(_.toByte)

    withFile(bytes) {
      path =>
        for
          accepted <- Seq(0, 50000)
          failure <- Seq[() => IOException](() => ClosedChannelException(), () => IOException("Broken pipe"))
        do
          val client = DepartingClient(accepted, failure())
          val channel = opened(path)
          noException should be thrownBy
            OriginalWindow(LocalOriginal(channel), "a.bin", 0, bytes.length, MIME).writeBytesTo(client)
          channel.isOpen shouldBe false

          val received = client.received.toByteArray
          received.length should be <= accepted
          received shouldBe bytes.take(received.length)
          if accepted > 0 then received should not be empty
    }
  }

  test("A file that cannot be read on ends the body short of its stated length, and is logged once") {

    /**
     * Setup:
     *
     * A 20-byte window over a 10-byte file, as if it was cut short after it was opened.
     *
     * Assertions:
     *
     * The body states 20 bytes and ends after 10, at which the server cuts the connection. The failure is one ERROR line with its
     * cause, unlike a client going away.
     */
    withFile(Array.fill[Byte](10)(1)) {
      path =>
        val window = OriginalWindow(LocalOriginal(opened(path)), "a.bin", 0, 20, MIME)
        val out = ByteArrayOutputStream()
        val logged = LoggedLine.during(window.writeBytesTo(out))
        window.contentLength shouldBe Some(20)
        out.size shouldBe 10
        logged.map(line => (line.level, line.cause.map(_.getClassName))) shouldBe
          Seq((Level.ERROR, Some(classOf[StorageException].getName)))
    }
  }

  test("The inline filename header includes quoted ASCII and RFC 5987 UTF-8 without raw control characters") {

    /**
     * Setup:
     *
     * File names with characters that each form of the Content-Disposition file name treats differently.
     *
     * Assertions:
     *
     * The ASCII form keeps printable ASCII but the double quote and backslash, replacing each other character with one
     * underscore. The UTF-8 form keeps the RFC 5987 attr-chars and percent-encodes every other byte in upper case, so neither
     * form can end the header or the parameter early.
     *
     * Edge cases:
     *
     * Characters `encodeURIComponent` or `URLEncoder` would leave alone (`*`, `'`, parentheses) or turn into a plus (a space) are
     * encoded; a CR LF, a tab and a DEL cannot start a new header; a character outside the BMP is one underscore and four bytes;
     * a lone surrogate is one underscore and the `?` UTF-8 encoding substitutes for it.
     */
    def disposition(ascii: String, encoded: String) = s"""inline; filename="$ascii"; filename*=UTF-8''$encoded"""

    RangeStreaming.contentDisposition("IMG_0001.JPG") shouldBe disposition("IMG_0001.JPG", "IMG_0001.JPG")
    RangeStreaming.contentDisposition("!#$&+-.^_`|~") shouldBe disposition("!#$&+-.^_`|~", "!#$&+-.^_`|~")
    RangeStreaming.contentDisposition("a b*c'd%e(f).txt") shouldBe disposition("a b*c'd%e(f).txt", "a%20b%2Ac%27d%25e%28f%29.txt")
    RangeStreaming.contentDisposition("say \"hi\" \\ ü.jpg") shouldBe
      disposition("say _hi_ _ _.jpg", "say%20%22hi%22%20%5C%20%C3%BC.jpg")
    RangeStreaming.contentDisposition("evil\r\nSet-Cookie: x=1\t.jpg") shouldBe
      disposition("evil__Set-Cookie: x=1_.jpg", "evil%0D%0ASet-Cookie%3A%20x%3D1%09.jpg")
    RangeStreaming.contentDisposition("\uD83D\uDE00.png") shouldBe disposition("_.png", "%F0%9F%98%80.png")
    RangeStreaming.contentDisposition("a\u007fb") shouldBe disposition("a_b", "a%7Fb")
    RangeStreaming.contentDisposition("a\uD83Db") shouldBe disposition("a_b", "a%3Fb")
  }

  test("Streaming reads the originally opened file after path replacement and closes it afterward") {

    /**
     * Setup:
     *
     * A 1,000-byte file, opened, and then replaced at its path by a longer one, as a symbolic link to another file might replace
     * it. A response with the whole of it, one with a range of it and one with a range past its end. Where the file system
     * replaces no file that is open, as on Windows, the test is cancelled.
     *
     * Assertions:
     *
     * The size each response states, and the bytes it streams, are those of the file that was opened. The file is closed once the
     * response is written, and the one past its end, which streams nothing, closes it at once.
     */
    val bytes = Array.tabulate[Byte](1000)(_.toByte)

    for ((range, expected) <- List(None -> bytes, Some("bytes=-10") -> bytes.takeRight(10), Some("bytes=1000-") -> Array[Byte]()))
      withClue(s"$range: ") {
        withFile(bytes) {
          path =>
            val channel = opened(path)
            val other = Files.createTempFile("range-streaming-other", ".bin")
            try Files.move(Files.write(other, Array.fill[Byte](5000)(9)), path, StandardCopyOption.REPLACE_EXISTING)
            catch
              case _: IOException =>
                channel.close()
                Files.deleteIfExists(other)
                cancel("This system replaces no open file")

            val response = RangeStreaming.respond(LocalOriginal(channel), MIME, "a.bin", range)
            val out = ByteArrayOutputStream()
            response.data.write(out)
            out.toByteArray shouldBe expected
            if expected.nonEmpty then response.data.headers should contain("Content-Length" -> expected.length.toString)
            else response.headers should contain("Content-Range" -> "bytes */1000")
            channel.isOpen shouldBe false
        }
      }
  }
}
