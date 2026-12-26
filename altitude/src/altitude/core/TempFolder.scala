package altitude.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.apache.commons.io.FileUtils
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters._
import scala.util.Using
import scala.util.control.NonFatal

object TempFolder:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  val OWN = "altitude.tmpdir.own"

  private val TMPDIR = "java.io.tmpdir"

  def prepare(): Unit = ownFolder.foreach(prepare)

  def ownFolder: Option[Path] =
    if !sys.props.get(OWN).exists(_.equalsIgnoreCase("true")) then None
    else sys.props.get(TMPDIR).filter(_.nonEmpty).map(Path.of(_).toAbsolutePath)

  def prepare(dir: Path): Int =
    if dir.getParent == null then
      throw IllegalStateException(s"$OWN says the temp folder $dir is this server's own, to be emptied: a root never is")
    else
      Files.createDirectories(dir)
      val leftovers = Using.resource(Files.list(dir))(_.iterator().asScala.toList)
      val removed = leftovers.count {
        leftover =>
          try
            FileUtils.forceDelete(leftover.toFile)
            true
          catch
            case NonFatal(e) =>
              logger.warn(s"Could not remove $leftover from the temp folder: $e")
              false
      }
      // A container's temp volume keeps its owner: with stricter permissions, a later run as another user could not use it.
      try Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxrwxrwx"))
      catch
        case _: UnsupportedOperationException => ()
        case NonFatal(e) => logger.warn(s"Could not make the temp folder $dir writable by any user: $e")
      if removed > 0 then logger.info(s"Emptied the temp folder $dir of $removed leftovers of an earlier run")
      else logger.debug(s"The temp folder $dir is empty")
      removed
