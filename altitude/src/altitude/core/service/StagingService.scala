package altitude.core.service

import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import org.apache.commons.io.FileUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.StorageException

object StagingService:
  private val BUFFER_BYTES = 64 * 1024

/**
 * The staging directory, `data/staging`, where a file to import waits until the file store has it or the pipeline drops the
 * asset. It shares the filesystem of the store on the server's disk, which renames the file into place at once. Staged files are
 * named by a fresh UUID, never by their upload name. A backup keeps its temporary files here too.
 */
class StagingService(app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  val dir: Path = Path.of(app.dataPath, Const.DataStore.STAGING)

  def stageCopy(source: Path): Path =
    logStaged(source.toString, Files.copy(source, freshPath(), StandardCopyOption.REPLACE_EXISTING))

  def stage(bytes: Array[Byte]): Path =
    logStaged(s"${bytes.length} bytes", Files.write(freshPath(), bytes))

  /**
   * Writes a stream into staging, to its end; a stream that fails leaves nothing staged. A failure to write is a
   * `StorageException`, which tells it from one to read the stream.
   */
  def stage(in: InputStream): Path =
    def writing[T](write: => T): T =
      try write
      catch case failure: IOException => throw StorageException(s"Error writing a file into staging: $failure")

    val staged = writing(freshPath())
    try
      val out = writing(Files.newOutputStream(staged, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE))
      try
        val buffer = new Array[Byte](StagingService.BUFFER_BYTES)
        Iterator.continually(in.read(buffer)).takeWhile(_ >= 0).foreach(count => writing(out.write(buffer, 0, count)))
      finally writing(out.close())
      logStaged("a stream", staged)
    catch
      case NonFatal(failure) =>
        Files.deleteIfExists(staged)
        throw failure

  /**
   * Whether the path is of a file in staging, which is the app's own to move and to delete. Staged files are in the directory
   * itself, so a path that leads out of it, or into another one through it, is none.
   */
  def holds(path: Path): Boolean = path.toAbsolutePath.normalize.getParent == dir.toAbsolutePath.normalize

  /** A `StorageException` for any other file, as a store takes away the file that it is given */
  def requireStaged(path: Path): Unit =
    if !holds(path) then throw StorageException(s"Not a staged file, so not moved into the store: $path")

  /** Deletes a staged file; a path outside staging, such as a file already renamed into the store, is left alone */
  def discard(path: Path): Unit =
    if holds(path) then
      logger.debug(s"Discarding staged file $path")
      Files.deleteIfExists(path)

  /** Empties staging: whatever is there was left by a run that did not finish */
  def clear(): Unit =
    FileUtils.forceMkdir(dir.toFile)
    FileUtils.cleanDirectory(dir.toFile)
    logger.debug(s"Cleared staging directory: $dir")

  private def logStaged(source: String, staged: Path): Path =
    logger.trace(s"Staged $source as $staged")
    staged

  /** A path in staging where nothing is yet, for a file that the caller writes and then discards */
  def freshPath(): Path =
    Files.createDirectories(dir)
    dir.resolve(UUID.randomUUID().toString)
