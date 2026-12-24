package altitude.core.routes

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PushbackInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.time.LocalDate
import java.util.zip.Deflater
import org.apache.commons.compress.archivers.ArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.UnixStat
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec
import scala.collection.mutable

import altitude.core.Altitude
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.models.ExportedAsset
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils
import altitude.core.service.ExportService.EditedFile
import altitude.core.service.filestore.OpenOriginal
import altitude.core.util.ExportLayout
import altitude.core.util.ExportNames
import altitude.core.util.Util

/** The archives that an Export is downloaded as. The name a request gives one is its file's extension too. */
enum ArchiveFormat(val apiValue: String, val mime: String):
  case Zip extends ArchiveFormat("zip", "application/zip")
  case Tar extends ArchiveFormat("tar", "application/x-tar")

object ArchiveFormat:
  /** The dialog's choice beside the archives, for which no archive is requested: each file is a download of its own */
  val SEPARATE_FILES = "separate"

  def fromApiValue(value: String): Option[ArchiveFormat] = ArchiveFormat.values.find(_.apiValue == value)

object ExportStreaming:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val UNREADABLE = "The original is missing or could not be read."
  private val UNREADABLE_EXTERNAL = "The original could not be read. Its drive may have been disconnected."
  private val BROKEN = "An error occurred while reading the original."
  private val GONE = "The asset was removed from the Library during the export."

  /** An asset's file as it goes into the export, open to read */
  private case class Source(input: InputStream, size: Long, newExtension: Option[String] = None, isWithoutEdit: Boolean = false)

  /** An archive as it is written. Closing `out` writes the end of the archive, so a failed one is left open. */
  private trait Archive:
    def out: ArchiveOutputStream[?]

    /** Starts a file, whose bytes then go to `out` */
    def startFile(path: String, size: Long): Unit

    /** Ends the file. `missing` is how many bytes of its size were not written. */
    def endFile(missing: Long): Unit = out.closeArchiveEntry()

  private class ZipArchive(client: OutputStream) extends Archive:
    override val out: ZipArchiveOutputStream = ZipArchiveOutputStream(client)
    out.setLevel(Deflater.NO_COMPRESSION)

    override def startFile(path: String, size: Long): Unit =
      val entry = ZipArchiveEntry(path)
      // Has a file over 4 GB say so ahead of its bytes: macOS otherwise unpacks nothing after it
      entry.setSize(size)
      // Marks the archive as made on Unix, without which macOS' unzip misreads names that are not ASCII
      entry.setUnixMode(UnixStat.FILE_FLAG | UnixStat.DEFAULT_FILE_PERM)
      // Below 4 GiB, as Deflate makes the file slightly larger, while the writer checks only the file's own size
      out.setUseZip64(if size > 4_000_000_000L then Zip64Mode.Always else Zip64Mode.AsNeeded)
      out.putArchiveEntry(entry)

  private class TarArchive(client: OutputStream) extends Archive:
    override val out: TarArchiveOutputStream = TarArchiveOutputStream(client, UTF_8.name)
    out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
    out.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
    out.setAddPaxHeadersForNonAsciiNames(true)

    override def startFile(path: String, size: Long): Unit =
      val entry = TarArchiveEntry(path)
      entry.setSize(size)
      // Otherwise the name of the account that runs the server
      entry.setUserName("")
      out.putArchiveEntry(entry)

    // Unlike a zip, a tar is read by the size stated ahead of a file, so the file has to have it
    override def endFile(missing: Long): Unit =
      val zeros = Array.ofDim[Byte](8 * 1024)
      Iterator.iterate(missing)(_ - zeros.length).takeWhile(_ > 0).foreach {
        left => out.write(zeros, 0, Math.min(left, zeros.length).toInt)
      }
      super.endFile(missing)

/**
 * An Export as one archive, made as it is written: none of it is stored, and only an edited photo is ever held in memory whole.
 * It is made on the request's thread, and written in the context it was made in, as the request's is cleared by then.
 *
 * An asset that cannot be exported as it should be does not end the export. The archive's last file names it
 * ([[ExportNames.NOT_EXPORTED]]). Any other failure ends it, as a client that goes away does, and so does an outage of the Object
 * store that has the originals: the archive would otherwise look finished and name all that follow as lost.
 *
 * `disconnect` closes the client's connection, and is called when the archive is not finished. Throwing is not enough: cask drops
 * what the writing of a body throws, and Undertow then ends the body as if it were whole.
 */
class ExportStreaming(
    app: Altitude,
    contents: Seq[ExportedAsset],
    layout: ExportLayout,
    format: ArchiveFormat,
    disconnect: () => Unit)
  extends geny.Writable:
  import ExportStreaming.*

  private val context =
    PipelineContext(RequestContext.getRepository, RequestContext.account.value, RequestContext.permissions.value)

  override def httpContentType: Option[String] = Some(format.mime)

  override def writeBytesTo(out: OutputStream): Unit = PipelineUtils.withContext(context)(Run(out).run())

  /** The asset's original as it is now, for the caller to close (`AssetService.requireOriginal`) */
  protected def openOriginal(assetId: String): OpenOriginal =
    app.service.asset.requireOriginal(app.service.asset.getById(assetId))

  /** Ends the export with an `ObjectStoreException` if an outage is behind a failed read */
  private def requireNoOutage(): Unit = app.service.fileStores.requireStillReachable(context.repository)

  /** The asset's file, for the caller to close, or why there is none to export */
  private def opened(asset: ExportedAsset): Either[String, Source] =
    try
      app.service.exports.editedFile(asset.assetId) match
        case EditedFile.Rendered(data, _, newExtension) =>
          Right(Source(ByteArrayInputStream(data), data.length, newExtension))
        case unedited => Right(sourceOf(openOriginal(asset.assetId), isWithoutEdit = unedited == EditedFile.Unrenderable))
    catch
      case _: NotFoundException => Left(GONE)
      case _: IllegalOperationException => Left(unreadable(asset))
      case broken: StorageException =>
        requireNoOutage()
        logger.warn(s"The original of asset [${asset.assetId}] cannot be exported: ${Util.printable(broken)}")
        Left(BROKEN)

  private def unreadable(asset: ExportedAsset): String = if asset.isExternal then UNREADABLE_EXTERNAL else UNREADABLE

  /** The source closes the original with its input */
  private def sourceOf(original: OpenOriginal, isWithoutEdit: Boolean): Source =
    var opened: AutoCloseable = original
    try
      val input = new PushbackInputStream(original.stream(0, original.size)):
        override def close(): Unit =
          try super.close()
          finally original.close()
      opened = input
      // So that a file that cannot be read at all is left out and not begun. Put back, as another stream would be a second
      // request to an Object store.
      val first = input.read()
      if first >= 0 then input.unread(first)
      Source(input, original.size, isWithoutEdit = isWithoutEdit)
    catch
      case failure: Throwable =>
        opened.close()
        throw failure

  /** One writing of the archive */
  private class Run(client: OutputStream):
    private val started = System.currentTimeMillis

    // Lazy, so that a failure to make one is caught in `run`, which then breaks the connection
    private lazy val names = ExportNames(contents, layout)
    private lazy val archive: Archive =
      val out = RangeStreaming.ClientStream(client)
      format match
        case ArchiveFormat.Zip => ZipArchive(out)
        case ArchiveFormat.Tar => TarArchive(out)
    private lazy val buffer = Array.ofDim[Byte](64 * 1024)

    private var bytes = 0L

    // The lines of the list, by its headings
    private val skipped = mutable.ListBuffer.empty[String]
    private val incomplete = mutable.ListBuffer.empty[String]
    private val withoutEdits = mutable.ListBuffer.empty[String]

    def run(): Unit =
      logger.info(s"Exporting ${contents.size} assets, layout $layout, format $format")
      try
        contents.foreach {
          asset =>
            add(asset)
            // An interrupt closes the file being read, which looks like a file that breaks off
            if Thread.currentThread.isInterrupted then throw InterruptedException("The export was interrupted")
        }
        note.foreach(addNote)
        archive.out.close()
        logger.info(
          s"Exported ${contents.size - skipped.size} assets, ${incomplete.size} of them incomplete and ${withoutEdits.size} " +
            s"without their edits, and skipped ${skipped.size}: $bytes bytes in ${seconds}s")
      catch
        case gone: RangeStreaming.ClientDisconnectedException if !Thread.currentThread.isInterrupted =>
          disconnect()
          logger.debug(s"The client went away during an export, after $bytes bytes in ${seconds}s: ${gone.getCause}")
        case outage: ObjectStoreException =>
          disconnect()
          logger.warn(s"An export of ${contents.size} assets was cut off after $bytes bytes in ${seconds}s. ${outage.msg}")
        case failure: Throwable =>
          disconnect()
          logger.error(s"An export of ${contents.size} assets failed after $bytes bytes in ${seconds}s", failure)
          throw failure

    private def seconds: Long = (System.currentTimeMillis - started) / 1000

    private def add(asset: ExportedAsset): Unit =
      // A name may hold a line break, which would start a line of the list
      val name = Util.printable((asset.folderPath :+ asset.fileName).mkString("/"), Int.MaxValue)
      opened(asset) match
        case Left(reason) =>
          logger.debug(s"Asset [${asset.assetId}] is not exported: $reason")
          skipped += s"$name: $reason"
        case Right(source) =>
          try
            val path = names.pathOf(asset, source.newExtension)
            archive.startFile(path, source.size)
            val missing = copied(source.input, source.size)
            archive.endFile(missing)

            val line = if path == name then name else s"$name (in this export: $path)"
            if missing > 0 then
              logger.warn(s"Asset [${asset.assetId}] is exported without the last $missing of its ${source.size} bytes")
              incomplete += line
            if source.isWithoutEdit then withoutEdits += line
          finally
            try source.input.close()
            catch case failure: IOException => logger.debug(s"A file could not be closed: ${Util.printable(failure)}")

    /** Copies the file up to the size it had when it was opened, and answers how much of that was not there to read */
    @tailrec
    private def copied(input: InputStream, remaining: Long): Long =
      val count =
        if remaining == 0 then -1
        else
          try input.read(buffer, 0, Math.min(buffer.length, remaining).toInt)
          catch
            case broken: StorageException =>
              requireNoOutage()
              logger.warn(s"A file broke off while it was exported: ${Util.printable(broken)}")
              -1
      if count < 0 then remaining
      else
        archive.out.write(buffer, 0, count)
        bytes += count
        copied(input, remaining - count)

    /** What a reader of the archive has to know about it, or none where every asset was exported as it should be */
    private def note: Option[String] =
      val parts = List(
        ("NOT EXPORTED", "These files are not in this export:", skipped),
        (
          "INCOMPLETE",
          "These files are incomplete because their originals could not be read to the end. They may not open:",
          incomplete),
        (
          "EXPORTED WITHOUT EDITS",
          "The Edits of these photos could not be applied, so their originals were exported instead:",
          withoutEdits)
      ).collect { case (heading, text, lines) if lines.nonEmpty => s"$heading\n$text\n\n${lines.mkString("\n")}\n" }

      Option.when(parts.nonEmpty) {
        val library = Util.printable(context.repository.name, Int.MaxValue)
        (s"Exported from the Library \"$library\" on ${LocalDate.now}.\n" +: parts).mkString("\n")
      }

    private def addNote(text: String): Unit =
      val data = text.getBytes(UTF_8)
      archive.startFile(ExportNames.NOT_EXPORTED, data.length)
      archive.out.write(data)
      archive.endFile(missing = 0)
