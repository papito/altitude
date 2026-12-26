package altitude.core.service.backup

import java.nio.file.Files
import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.service.scan.DirectoryCalls
import altitude.core.service.scan.DirectoryWalk
import altitude.core.service.scan.OwnDirectories
import altitude.core.service.scan.PathRules
import altitude.core.service.scan.RealPaths

object DestinationCheck:
  final case class Checked(inUse: List[PathRules.InUse], error: Option[String])

  final case class Listed(backup: Backup, manifest: Option[Backup.Manifest])

  final case class Listing(backups: List[Listed] = Nil, isOnDataDevice: Boolean = false)

class DestinationCheck(app: Altitude, limit: FiniteDuration, realPaths: => RealPaths):
  import DestinationCheck.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val E = Const.Msg.Err

  private val checks = DirectoryCalls[Try[Checked]]("backup-destination-checks", limit)
  private val claims = DirectoryCalls[Try[Either[String, Boolean]]]("backup-destination-claims", limit)
  private val releases = DirectoryCalls[Unit]("backup-destination-releases", limit)
  private val lists = DirectoryCalls[Either[String, Listing]]("backup-destination-lists", limit)

  def check(destination: Path, serverId: String, inUse: List[PathRules.InUse]): Checked =
    checks
      .to(destination)(_ => Try(Checked(inUse, refusal(destination, serverId, inUse))))
      .result
      .fold(Checked(inUse, Some(E.BACKUP_PATH_NO_ANSWER)))(_.get)

  def claim(destination: Path, serverId: String): Either[String, Boolean] =
    claims
      .to(destination)(_ => Try(marking(BackupMarker.write(destination, serverId))))
      .result
      .fold(Left(E.BACKUP_PATH_NO_ANSWER))(_.get)

  def release(destination: Path): Unit =
    releases
      .to(destination) {
        _ =>
          try BackupMarker.delete(destination)
          catch case NonFatal(e) => logger.warn(s"The marker in $destination could not be deleted", e)
      }
      .result: Unit

  def backupsIn(destination: Path): Either[String, Listing] =
    lists
      .to(destination) {
        call =>
          try
            val backups = Backup.allIn(destination).map {
              backup =>
                val manifest = Try(Backup.read(backup.path)(_.manifest))
                manifest.failed.foreach(e => logger.warn(s"The manifest of the Backup ${backup.path} cannot be read", e))
                call.getOn()
                Listed(backup, manifest.toOption)
            }
            Right(Listing(backups, deviceOf(destination).exists(deviceOf(Path.of(app.dataPath)).contains)))
          catch
            case NonFatal(e) =>
              logger.warn(s"The Backups in $destination cannot be listed", e)
              Left(E.BACKUPS_UNREADABLE)
      }
      .result
      .getOrElse(Left(E.BACKUP_PATH_NO_ANSWER))

  private def deviceOf(directory: Path): Option[Long] = DirectoryWalk.deviceOf(directory.toRealPath())

  private def refusal(destination: Path, serverId: String, inUse: List[PathRules.InUse]): Option[String] =
    PathRules
      .unreadable(destination)
      .map(_.error)
      .orElse(Option.unless(Files.isWritable(destination))(E.BACKUP_PATH_UNWRITABLE))
      .orElse(PathRules.overlap(destination, OwnDirectories.withoutDestination(app), inUse, realPaths).map(_.error))
      .orElse(marking(BackupMarker.isOurs(destination, serverId)).left.toOption)

  private def marking(call: => Boolean): Either[String, Boolean] =
    try Right(call)
    catch
      case BackupException(message, cause) =>
        cause.foreach(logger.warn(message, _))
        Left(message)
