package altitude.core.routes

import cask.model.Response
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets.UTF_8
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Using

import altitude.core.Const
import altitude.core.service.filestore.OpenOriginal
import altitude.core.util.Util

/**
 * Streams a window of an original, so a Video is never read into the heap and a player can seek. Only a single `bytes=a-b` range
 * is honored; anything else the `Range` header carries (several ranges, other units) is ignored, as the standard allows, and the
 * whole original is sent. It comes open and is closed once the response is written.
 *
 * A player drops the connection whenever it has what it wants (a Video's metadata, an asset the user stepped away from), so a
 * client leaving mid-stream is not an error.
 */
object RangeStreaming:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val ACCEPT_RANGES: (String, String) = "Accept-Ranges" -> "bytes"

  private val SingleRange = """^bytes=(\d*)-(\d*)$""".r

  /** The RFC 5987 attr-chars, kept unencoded; all ASCII, so never a byte of a wider character */
  private val AttrChars: Set[Char] = (('A' to 'Z') ++ ('a' to 'z') ++ ('0' to '9')).toSet ++ "!#$&+-.^_`|~"

  /**
   * An inline `Content-Disposition` with both RFC 6266 forms: `filename`, printable ASCII with `_` for anything else and for the
   * `"` and `\` that would end or escape it, and `filename*`, which a browser prefers, as percent-encoded UTF-8. Neither carries
   * a control character, so no file name can end the header.
   */
  def contentDisposition(fileName: String): String =
    val ascii = fileName.codePoints.toArray.map {
      case c if c < 0x20 || c > 0x7e || c == '"' || c == '\\' => '_'
      case c => c.toChar
    }
    val encoded = fileName.getBytes(UTF_8).map(b => if AttrChars(b.toChar) then b.toChar.toString else f"%%${b & 0xff}%02X")
    s"""inline; filename="${ascii.mkString}"; filename*=UTF-8''${encoded.mkString}"""

  /** A range position; a run of digits too long for a Long is past the end of any file */
  private def position(digits: String): Long = digits.toLongOption.getOrElse(Long.MaxValue)

  /** A failed write, told apart from a failed read of the original: the client closed the connection */
  private class ClientDisconnectedException(cause: IOException) extends IOException(cause)

  /** The response's stream, where any failure to write is the client's going away */
  private class ClientStream(out: OutputStream) extends OutputStream:
    var written = 0L

    override def write(b: Int): Unit = write(Array(b.toByte), 0, 1)

    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
      try out.write(bytes, offset, length)
      catch case e: IOException => throw ClientDisconnectedException(e)
      written += length

  /**
   * A `geny.Writable` over `length` bytes of an open original from `start`. It closes the original once they are written, so it
   * is written once. `name` is the file's, for the log.
   */
  class OriginalWindow(original: OpenOriginal, name: String, start: Long, length: Long, mime: String) extends geny.Writable:
    override def contentLength: Option[Long] = Some(length)
    override def httpContentType: Option[String] = Some(mime)

    override def writeBytesTo(out: OutputStream): Unit =
      val client = ClientStream(out)
      try Using.resource(original)(open => Using.resource(open.stream(start, length))(_.transferTo(client))): Unit
      catch
        case e: ClientDisconnectedException =>
          logger.debug(
            s"The client went away while ${printed(name)} was streamed, around byte ${start + client.written} of " +
              s"$start-${start + length - 1}: ${e.getCause}")

  // A file's name may hold a line break
  private def printed(name: String): String = Util.printable(name, Const.ScannedDirectory.MAX_PATH_BYTES)

  /** The response with the original, or with what the `Range` header asks of it; it closes the original */
  def respond(original: OpenOriginal, mime: String, fileName: String, rangeHeader: Option[String]): Response.Raw =
    val size = original.size
    val disposition = "Content-Disposition" -> contentDisposition(fileName)

    def window(start: Long, length: Long) = Response.Data.WritableData(OriginalWindow(original, fileName, start, length, mime))
    def whole = Response(window(0, size), 200, Seq(ACCEPT_RANGES, disposition))

    rangeHeader.map(_.trim) match
      case Some(SingleRange(first, last)) if first.nonEmpty || last.nonEmpty =>
        // `bytes=a-b`, `bytes=a-` to the end, or `bytes=-n` for the last n bytes
        val (from, to) =
          if first.isEmpty then (Math.max(0L, size - position(last)), size - 1)
          else (position(first), if last.isEmpty then size - 1 else Math.min(position(last), size - 1))

        if from >= size || from > to then
          original.close()
          Response(Response.Data.WritableData(""), 416, Seq(ACCEPT_RANGES, "Content-Range" -> s"bytes */$size"))
        else
          Response(window(from, to - from + 1), 206, Seq(ACCEPT_RANGES, "Content-Range" -> s"bytes $from-$to/$size", disposition))
      case _ => whole
