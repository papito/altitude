package altitude.core.service.backup

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.HexFormat
import org.apache.commons.io.FileUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.immutable.ArraySeq
import scala.collection.mutable
import scala.util.control.NonFatal
import scala.util.control.NoStackTrace

import altitude.core.models.BackupFormat

object BackupRetention:
  final private val logger: Logger = LoggerFactory.getLogger(getClass)

  private val SHARED_DIRECTORY = "[0-9a-f]{2}".r
  private val SHA256 = "[0-9a-f]{64}".r

  // In bytes, as the hashes of all the lists are held in memory
  private type Hash = ArraySeq[Byte]

  private object Stopped extends Exception with NoStackTrace

  /**
   * Deletes the oldest Backups of `destination` until `keep` are left, the latest of them `made`, the one just made. Beyond
   * `keep` stays one that lacks fewer originals ([[moreComplete]]). Then deletes the shared files that none of those lists. No
   * backup may write there meanwhile.
   *
   * A failure is logged as a warning and not thrown, as `made` is complete whatever happens here. After a failure or a stop, the
   * next run deletes the rest. `isStopped` is asked before each deletion.
   */
  def run(destination: Path, made: Backup, keep: Int, isStopped: () => Boolean): Unit =
    try deleteOld(destination, made, keep, () => if isStopped() then throw Stopped)
    catch
      case Stopped => logger.info("Stopped while deleting old Backups. The next backup deletes the rest")
      case NonFatal(e) => logger.warn("Cannot delete the old Backups and their files. The next backup tries again", e)

  private def deleteOld(destination: Path, made: Backup, keep: Int, failIfStopped: () => Unit): Unit =
    val backups = Backup.allIn(destination)
    if !backups.headOption.contains(made) then
      throw IOException(s"The Backup just made is not the latest in $destination: ${made.name}")
    val past = backups.drop(keep)
    val spared = if past.isEmpty then None else moreComplete(backups, made)
    spared
      .filter(past.contains)
      .foreach(backup => logger.info(s"Keeping the Backup ${backup.name} too, as it lacks fewer originals than ${made.name}"))
    val old = past.filterNot(spared.contains).filter(isOurs)

    // Read before any deletion, so that nothing goes if one cannot be read
    val listed = mutable.HashSet[Hash]()
    backups.diff(old).filter(_.format == BackupFormat.Incremental).foreach {
      backup =>
        Backup.read(backup.path)(_.files(_.foreach {
          file =>
            failIfStopped()
            listed += hashOf(file.sha256)
        }))
    }

    old.foreach {
      backup =>
        failIfStopped()
        delete(backup)
        logger.info(s"Deleted the Backup ${backup.name}, as $keep are kept")
    }
    deleteUnlisted(destination.resolve(Backup.SHARED), listed, failIfStopped)

  /** The newest of the Backups that lack the fewest originals, if `made` lacks more */
  private def moreComplete(backups: List[Backup], made: Backup): Option[Backup] =
    def lackedBy(backup: Backup) = Backup.read(backup.path)(_.manifest.lackedOriginals)
    val lacked = lackedBy(made)
    if lacked == 0 then None
    else
      val (fewest, best) = backups.map(backup => (lackedBy(backup), backup)).minBy(_._1)
      Option.when(fewest < lacked)(best)

  /** Whether the disk has what the name says. A symbolic link was made by someone else, so it stays. */
  private def isOurs(backup: Backup): Boolean = backup.format match
    case BackupFormat.Incremental => Files.isDirectory(backup.path, NOFOLLOW_LINKS)
    case BackupFormat.Archive => Files.isRegularFile(backup.path, NOFOLLOW_LINKS)

  private def delete(backup: Backup): Unit = backup.format match
    case BackupFormat.Incremental =>
      // First, so that what a crash leaves is an unfinished Backup, which the next run deletes
      Files.delete(backup.path.resolve(Backup.MANIFEST))
      Backup.flushDirectory(backup.path)
      FileUtils.deleteDirectory(backup.path.toFile)
    case BackupFormat.Archive => Files.delete(backup.path)

  private def deleteUnlisted(shared: Path, listed: collection.Set[Hash], failIfStopped: () => Unit): Unit =
    var deleted = 0
    if Files.isDirectory(shared, NOFOLLOW_LINKS) then
      for
        case start @ SHARED_DIRECTORY() <- Backup.namesIn(shared)
        directory = shared.resolve(start)
        if Files.isDirectory(directory, NOFOLLOW_LINKS)
        case name @ SHA256() <- Backup.namesIn(directory)
        if name.startsWith(start) && !listed.contains(hashOf(name))
        file = directory.resolve(name)
        if Files.isRegularFile(file, NOFOLLOW_LINKS)
      do
        failIfStopped()
        Files.delete(file)
        deleted += 1
    if deleted > 0 then logger.info(s"Deleted $deleted shared files that no Backup lists")

  private def hashOf(sha256: String): Hash = ArraySeq.unsafeWrapArray(HexFormat.of().parseHex(sha256))
