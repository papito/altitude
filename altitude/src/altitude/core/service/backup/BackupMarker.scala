package altitude.core.service.backup

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

import scala.util.control.NonFatal

import altitude.core.BackupException
import altitude.core.util.JsonCodec

/**
 * The file in a destination that names the server whose Backups go there. While a drive is not connected its directory may still
 * be there, on another disk, and has no marker.
 */
object BackupMarker:
  val FILE = "altitude-backups.json"

  final private case class Marker(serverId: String)

  private object Marker:
    given JsonCodec.ReadWriter[Marker] = JsonCodec.macroRW

  /** Fails with a [[BackupException]] unless the marker is there and names this server */
  def check(destination: Path, serverId: String): Unit =
    if !isOurs(destination, serverId) then
      throw BackupException(
        s"$FILE is not in $destination. The backup drive may not be connected. If this is the right directory, save the " +
          "Backup page again.")

  /**
   * Has the marker name this server, and answers whether there was none before. One that names another, or that cannot be read,
   * stays, and is a [[BackupException]].
   */
  def write(destination: Path, serverId: String): Boolean =
    val isNew = !isOurs(destination, serverId)
    if isNew then
      try Backup.placing(destination.resolve(FILE))(_.write(JsonCodec.write(Marker(serverId)).getBytes(UTF_8)))
      catch case e: IOException => throw Backup.failure(s"$FILE could not be written to $destination", e)
    isNew

  def delete(destination: Path): Unit = Files.deleteIfExists(destination.resolve(FILE)): Unit

  /** Whether the marker is there and names this server. One that names another, or cannot be read, is a [[BackupException]]. */
  def isOurs(destination: Path, serverId: String): Boolean =
    val found = serverIn(destination)
    if found.exists(_ != serverId) then
      throw BackupException(
        s"$destination holds the Backups of another Altitude server, which may be the one that this server was restored from. " +
          s"Choose another directory. If that server is no longer in use, delete $FILE there and save the Backup page again.")
    found.isDefined

  /** The ID in the marker; None if there is no marker */
  private def serverIn(destination: Path): Option[String] =
    try Some(JsonCodec.read[Marker](Files.readString(destination.resolve(FILE))).serverId)
    catch
      case _: NoSuchFileException => None
      case NonFatal(e) =>
        throw BackupException(
          s"$FILE in $destination could not be read. If the file is damaged and no other server uses the directory, delete it " +
            "and save the Backup page again.",
          Some(e)
        )
