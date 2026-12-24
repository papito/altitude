package altitude.core.service.backup

import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path

import scala.util.Using

import altitude.core.Altitude

object StagedFile:
  private val BUFFER_BYTES = 64 * 1024

  /** Lends `f` a new file in staging, which is deleted afterwards */
  def lend[A](app: Altitude)(f: StagedFile => A): A =
    val file = StagedFile(attempting(app.service.staging.freshPath()))
    try f(file)
    finally app.service.staging.discard(file.path)

  private def attempting[A](work: => A): A =
    try work
    catch
      case e: IOException =>
        throw Backup.failure("The backup's temporary files could not be written to the Data directory, or read there", e)

/**
 * A temporary file of a backup, in staging. A failure of its streams is a `BackupException` that names the Data directory, so
 * that it is not taken for one of the destination that the file is copied to.
 */
class StagedFile(val path: Path):
  import StagedFile.*

  def newOutputStream(): OutputStream =
    new FilterOutputStream(attempting(Files.newOutputStream(path))):
      override def write(byte: Int): Unit = attempting(out.write(byte))
      override def write(bytes: Array[Byte], offset: Int, length: Int): Unit = attempting(out.write(bytes, offset, length))
      override def close(): Unit = attempting(out.close())

  def copyTo(to: OutputStream): Unit =
    Using.resource(attempting(Files.newInputStream(path))) {
      in =>
        val buffer = new Array[Byte](BUFFER_BYTES)
        Iterator.continually(attempting(in.read(buffer))).takeWhile(_ >= 0).foreach(to.write(buffer, 0, _))
    }
