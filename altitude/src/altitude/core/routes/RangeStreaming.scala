package altitude.core.routes

import cask.model.Response
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets.UTF_8
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Const
import altitude.core.ObjectStoreException
import altitude.core.service.filestore.OpenOriginal
import altitude.core.util.Util

object RangeStreaming:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val ACCEPT_RANGES: (String, String) = "Accept-Ranges" -> "bytes"

  private val SingleRange = """^bytes=(\d*)-(\d*)$""".r

  private val AttrChars: Set[Char] = (('A' to 'Z') ++ ('a' to 'z') ++ ('0' to '9')).toSet ++ "!#$&+-.^_`|~"

  def contentDisposition(fileName: String, asAttachment: Boolean = false): String =
    val ascii = fileName.codePoints.toArray.map {
      case c if c < 0x20 || c > 0x7e || c == '"' || c == '\\' => '_'
      case c => c.toChar
    }
    val encoded = fileName.getBytes(UTF_8).map(b => if AttrChars(b.toChar) then b.toChar.toString else f"%%${b & 0xff}%02X")
    s"""${if asAttachment then "attachment" else "inline"}; filename="${ascii.mkString}"; filename*=UTF-8''${encoded.mkString}"""

  private def position(digits: String): Long = digits.toLongOption.getOrElse(Long.MaxValue)

  private[routes] class ClientDisconnectedException(cause: IOException) extends IOException(cause)

  private[routes] class ClientStream(out: OutputStream) extends OutputStream:
    var written = 0L

    override def write(b: Int): Unit = write(Array(b.toByte), 0, 1)

    override def write(bytes: Array[Byte], offset: Int, length: Int): Unit =
      sending(out.write(bytes, offset, length))
      written += length

    override def flush(): Unit = sending(out.flush())

    private def sending(write: => Unit): Unit =
      try write
      catch case e: IOException => throw ClientDisconnectedException(e)

  class OriginalWindow(original: OpenOriginal, name: String, start: Long, length: Long, mime: String) extends geny.Writable:
    override def contentLength: Option[Long] = Some(length)
    override def httpContentType: Option[String] = Some(mime)

    override def writeBytesTo(out: OutputStream): Unit =
      val client = ClientStream(out)
      def at = s"around byte ${start + client.written} of $start-${start + length - 1}"
      try Using.resource(original)(open => Using.resource(open.stream(start, length))(_.transferTo(client))): Unit
      catch
        case e: ClientDisconnectedException =>
          logger.debug(s"The client went away while ${printed(name)} was streamed, $at: ${e.getCause}")
        case NonFatal(e) =>
          e match
            case _: ObjectStoreException => logger.debug(s"${printed(name)} was cut off, $at: ${e.getMessage}")
            case _ => logger.error(s"${printed(name)} was cut off, $at", e)
          // Sends the headers now: Undertow would otherwise state the length of what was written, as if the file were whole
          try out.flush()
          catch case gone: IOException => logger.debug(s"The client of ${printed(name)} has gone away too: $gone")

  private def printed(name: String): String = Util.printable(name, Const.ScannedDirectory.MAX_PATH_BYTES)

  def respond(
      original: OpenOriginal,
      mime: String,
      fileName: String,
      rangeHeader: Option[String],
      asAttachment: Boolean = false): Response.Raw =
    val size = original.size
    val disposition = "Content-Disposition" -> contentDisposition(fileName, asAttachment)

    def window(start: Long, length: Long) = Response.Data.WritableData(OriginalWindow(original, fileName, start, length, mime))
    def whole = Response(window(0, size), 200, Option.unless(asAttachment)(ACCEPT_RANGES).toList :+ disposition)

    rangeHeader.map(_.trim) match
      case Some(SingleRange(first, last)) if first.nonEmpty || last.nonEmpty =>
        val (from, to) =
          if first.isEmpty then (Math.max(0L, size - position(last)), size - 1)
          else (position(first), if last.isEmpty then size - 1 else Math.min(position(last), size - 1))

        if from >= size || from > to then
          original.close()
          Response(Response.Data.WritableData(""), 416, Seq(ACCEPT_RANGES, "Content-Range" -> s"bytes */$size"))
        else
          Response(window(from, to - from + 1), 206, Seq(ACCEPT_RANGES, "Content-Range" -> s"bytes $from-$to/$size", disposition))
      case _ => whole
