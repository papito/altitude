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
    serverIn(destination) match
      case None =>
        throw BackupException(
          s"$FILE is not in $destination. The backup drive may not be connected. If this is the right directory, save the " +
            "Backup page again.")
      case Some(found) => requireSame(destination, found, serverId)

  /** Has the marker name this server. One that names another, or that cannot be read, stays, and is a [[BackupException]]. */
  def write(destination: Path, serverId: String): Unit =
    serverIn(destination) match
      case Some(found) => requireSame(destination, found, serverId)
      case None =>
        try Backup.placing(destination.resolve(FILE))(_.write(JsonCodec.write(Marker(serverId)).getBytes(UTF_8)))
        catch case e: IOException => throw Backup.failure(s"$FILE could not be written to $destination", e)

  private def requireSame(destination: Path, found: String, serverId: String): Unit =
    if found != serverId then
      throw BackupException(
        s"$destination holds the Backups of another Altitude server. Choose another directory. If that server is gone, delete " +
          s"$FILE there and save the Backup page again.")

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
