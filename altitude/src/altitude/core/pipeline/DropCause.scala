package altitude.core.pipeline

import java.sql.SQLException
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException

import altitude.core.AnimatedWebpException
import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.ImageException
import altitude.core.ImportDestinationException
import altitude.core.ImportDestinationException.Why
import altitude.core.ImporterUnavailableException
import altitude.core.NoCameraPictureException
import altitude.core.QueryTimeoutException
import altitude.core.QueueRefusedException
import altitude.core.SamePersonDetectedTwiceException
import altitude.core.SceneEmbedderClosedException
import altitude.core.StorageException
import altitude.core.UnreadableFileException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VersionRefusedException
import altitude.core.VideoException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.service.ImportService

final case class DropCause private (failure: Throwable, kind: DropCause.Kind, reason: String, isExpected: Boolean)

object DropCause:
  enum Kind:
    case Duplicate

    case Unsupported

    case Undecodable

    case ExternalInTheWay

    case NoFaultOfFile

    case FaultOfFile

  val DUPLICATE = "Duplicate asset"
  val UNSUPPORTED = "Unsupported media type"
  val UNDECODABLE_IMAGE = "Cannot decode image"
  val ANIMATED_WEBP = "Animated WebP is not supported"
  val NO_CAMERA_PICTURE = "No usable picture in the raw file"
  val UNDECODABLE_VIDEO = "Cannot decode video"
  val STORAGE = "Storage error"
  val QUEUE_UNAVAILABLE = "Import queue unavailable"

  def of(failure: Throwable): DropCause =
    def expected(kind: Kind, reason: String) = DropCause(failure, kind, reason, isExpected = true)
    def unexpected(kind: Kind, reason: String) = DropCause(failure, kind, reason, isExpected = false)
    def inItsWords(kind: Kind) = expected(kind, failure.getMessage)

    failure match
      case _: DuplicateException => expected(Kind.Duplicate, DUPLICATE)
      case _: UnsupportedMediaTypeException => expected(Kind.Unsupported, UNSUPPORTED)
      case _: ImageException => expected(Kind.Undecodable, UNDECODABLE_IMAGE)
      case _: AnimatedWebpException => expected(Kind.Undecodable, ANIMATED_WEBP)
      case _: NoCameraPictureException => expected(Kind.Undecodable, NO_CAMERA_PICTURE)
      case _: VideoException => expected(Kind.Undecodable, UNDECODABLE_VIDEO)
      case _: SamePersonDetectedTwiceException => expected(Kind.FaultOfFile, Const.Msg.Err.SAME_PERSON_DETECTED_TWICE)
      case _: ImporterUnavailableException | _: ExternalFolderClosedException | _: FileChangedException |
          _: VersionRefusedException =>
        inItsWords(Kind.NoFaultOfFile)
      case destination: ImportDestinationException =>
        val kind = destination.why match
          case Why.InTrash => Kind.NoFaultOfFile
          case Why.ExternalInTheWay => Kind.ExternalInTheWay
          case Why.Uncreatable => Kind.FaultOfFile
        inItsWords(kind)
      case _: SceneEmbedderClosedException => expected(Kind.NoFaultOfFile, ImportService.INTERRUPTED)
      case _: QueueRefusedException => expected(Kind.NoFaultOfFile, QUEUE_UNAVAILABLE)
      case _: UnreadableFileException => unexpected(Kind.FaultOfFile, failure.getMessage)
      case _: StorageException => unexpected(Kind.NoFaultOfFile, STORAGE)
      case _: QueryTimeoutException => unexpected(Kind.NoFaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)
      case refused: SQLException if isRefusal(refused) => unexpected(Kind.FaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)
      case _: SQLException => unexpected(Kind.NoFaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)
      case _ => unexpected(Kind.FaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)

  private val SqliteRefusals = Set(
    SQLiteErrorCode.SQLITE_ERROR,
    SQLiteErrorCode.SQLITE_TOOBIG,
    SQLiteErrorCode.SQLITE_CONSTRAINT,
    SQLiteErrorCode.SQLITE_MISMATCH).map(_.code)
  private val PostgresRefusals = Set("21", "22", "23", "42", "P0")

  private def isRefusal(e: SQLException): Boolean =
    BaseDao.driverException(e) match
      // SQLite can report an extended code, whose low byte is the primary one
      case Some(sqlite: SQLiteException) => SqliteRefusals.contains(sqlite.getResultCode.code & 0xff)
      case other => Option(other.getOrElse(e).getSQLState).exists(state => PostgresRefusals.contains(state.take(2)))
