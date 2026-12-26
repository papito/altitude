package altitude.core.service.migration

import com.typesafe.config.Config
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.SnapshotException
import altitude.core.service.backup.Backup
import altitude.core.service.backup.DatabaseCopy
import altitude.core.transactions.TransactionManager
import altitude.core.util.Util

object DatabaseSnapshot:
  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd-HHmm").withZone(ZoneOffset.UTC)
  private val NAME = """altitude-v(\d+)-\d{4}-\d{2}-\d{2}-\d{4}\.db""".r

  private[core] def nameAt(version: Int, time: Instant): String = s"altitude-v$version-${TIME.format(time)}.db"

  def take(config: Config, txManager: TransactionManager, version: Int, carryOn: () => Unit): Path =
    val database = Altitude.sqliteFileOf(config)
    val snapshot = database.resolveSibling(nameAt(version, Instant.now))
    val partial = database.resolveSibling(s"${database.getFileName}${Backup.PARTIAL}")
    logger.info(s"Copying the database to $snapshot")
    try
      // SQLite refuses to copy into a file that has content, which a crash may have left
      Files.deleteIfExists(partial)
      txManager.withSnapshot {
        conn =>
          carryOn()
          DatabaseCopy.writeSqlite(conn, partial, "The copy of the database")
      }
      // `VACUUM INTO` does not flush the file it writes
      Using.resource(FileChannel.open(partial, StandardOpenOption.WRITE))(_.force(true))
      val size = Files.size(partial)
      Files.move(partial, snapshot, StandardCopyOption.ATOMIC_MOVE)
      Backup.flushDirectory(snapshot.getParent)
      logger.info(s"Copied the database to $snapshot: ${Util.humanReadableByteCount(size)}")
      snapshot
    catch
      case NonFatal(e) =>
        try Files.deleteIfExists(partial)
        catch
          case NonFatal(left) =>
            logger.warn(s"Cannot delete the unfinished copy $partial. The next Migration will try again", left)
        throw SnapshotException(s"The database could not be copied, so nothing was changed. ${e.getMessage}", e)

  def latest(config: Config, version: Int): Option[Path] =
    val directory = Altitude.sqliteFileOf(config).getParent
    val copies = Backup.namesIn(directory).collect { case name @ NAME(of) if of == version.toString => name }
    copies.maxOption.map(directory.resolve(_))
