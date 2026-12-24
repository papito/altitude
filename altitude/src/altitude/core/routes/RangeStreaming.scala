package altitude.core.routes

import cask.model.Response
import java.io.IOException
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.util.Util

/**
 * Streams a window of a file, so a Video is never read into the heap and a player can seek. Only a single `bytes=a-b` range is
 * honored; anything else the `Range` header carries (several ranges, other units) is ignored, as the standard allows, and the
 * whole file is sent. The file comes open, and its size is the open file's: what is streamed is one file, whatever is at its path
 * by then. It is closed once the response is written.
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
   * A `Content-Disposition`, inline or for a file to save (`asAttachment`), with both RFC 6266 forms: `filename`, printable ASCII
   * with `_` for anything else and for the `"` and `\` that would end or escape it, and `filename*`, which a browser prefers, as
   * percent-encoded UTF-8. Neither carries a control character, so no file name can end the header.
   */
  def contentDisposition(fileName: String, asAttachment: Boolean = false): String =
    val ascii = fileName.codePoints.toArray.map {
      case c if c < 0x20 || c > 0x7e || c == '"' || c == '\\' => '_'
      case c => c.toChar
    }
    val encoded = fileName.getBytes(UTF_8).map(b => if AttrChars(b.toChar) then b.toChar.toString else f"%%${b & 0xff}%02X")
    s"""${if asAttachment then "attachment" else "inline"}; filename="${ascii.mkString}"; filename*=UTF-8''${encoded.mkString}"""

  /** A range position; a run of digits too long for a Long is past the end of any file */
  private def position(digits: String): Long = digits.toLongOption.getOrElse(Long.MaxValue)

  /** A failed write, told apart from a failed read of the file: the client closed the connection */
  private[routes] class ClientDisconnectedException(cause: IOException) extends IOException(cause)

  /** The response's body, where any failure to write is the client's going away. Closing it leaves the body open. */
  private[routes] class ClientStream(out: OutputStream) extends OutputStream:
    override def write(b: Int): Unit = sending(out.write(b))
    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit = sending(out.write(bytes, offset, length))
    override def flush(): Unit = sending(out.flush())

    private def sending(write: => Unit): Unit =
      try write
      catch case e: IOException => throw ClientDisconnectedException(e)

  /**
   * A `geny.Writable` over `length` bytes of an open file from `start`, copied channel to channel as it is written, which closes
   * the file: so it is written once. `name` is the file's, for the log.
   */
  class FileWindow(channel: FileChannel, name: String, start: Long, length: Long, mime: String) extends geny.Writable:
    override def contentLength: Option[Long] = Some(length)
    override def httpContentType: Option[String] = Some(mime)

    override def writeBytesTo(out: OutputStream): Unit =
      var position = start
      try
        val target = Channels.newChannel(ClientStream(out))
        var remaining = length
        while remaining > 0 do
          val transferred = channel.transferTo(position, remaining, target)
          if transferred <= 0 then throw IOException(s"Could not stream ${printed(name)} at $position")
          position += transferred
          remaining -= transferred
      catch
        case e: ClientDisconnectedException =>
          logger.debug(
            s"The client went away while ${printed(name)} was streamed, around byte $position of " +
              s"$start-${start + length - 1}: ${e.getCause}")
      finally channel.close()

  // A file's name may hold a line break
  private def printed(name: String): String = Util.printable(name, Const.ScannedDirectory.MAX_PATH_BYTES)

  /**
   * The response with the file open at `channel`, or with what the `Range` header asks of it; it closes the file. `asAttachment`
   * is [[contentDisposition]]'s; an attachment offers no byte ranges.
   */
  def respond(
      channel: FileChannel,
      mime: String,
      fileName: String,
      rangeHeader: Option[String],
      asAttachment: Boolean = false): Response.Raw =
    val size =
      try channel.size()
      catch
        case unreadable: IOException =>
          channel.close()
          throw unreadable
    val disposition = "Content-Disposition" -> contentDisposition(fileName, asAttachment)

    def window(start: Long, length: Long) = Response.Data.WritableData(FileWindow(channel, fileName, start, length, mime))
    def whole = Response(window(0, size), 200, Option.unless(asAttachment)(ACCEPT_RANGES).toList :+ disposition)

    rangeHeader.map(_.trim) match
      case Some(SingleRange(first, last)) if first.nonEmpty || last.nonEmpty =>
        // `bytes=a-b`, `bytes=a-` to the end, or `bytes=-n` for the last n bytes
        val (from, to) =
          if first.isEmpty then (Math.max(0L, size - position(last)), size - 1)
          else (position(first), if last.isEmpty then size - 1 else Math.min(position(last), size - 1))

        if from >= size || from > to then
          channel.close()
          Response(Response.Data.WritableData(""), 416, Seq(ACCEPT_RANGES, "Content-Range" -> s"bytes */$size"))
        else
          Response(window(from, to - from + 1), 206, Seq(ACCEPT_RANGES, "Content-Range" -> s"bytes $from-$to/$size", disposition))
      case _ => whole
