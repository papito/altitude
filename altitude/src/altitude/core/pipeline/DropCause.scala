package altitude.core.pipeline

import java.sql.SQLException
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException

import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.ImageException
import altitude.core.ImportDestinationException
import altitude.core.ImportDestinationException.Why
import altitude.core.ImporterUnavailableException
import altitude.core.QueryTimeoutException
import altitude.core.QueueRefusedException
import altitude.core.SamePersonDetectedTwiceException
import altitude.core.SceneEmbedderClosedException
import altitude.core.SceneModelsException
import altitude.core.StorageException
import altitude.core.UnreadableFileException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VideoException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.service.ImportService

/**
 * What the failure of an import or a refresh means for its file. `kind` is what each asker maps to a state of its own, and
 * `reason` is what the Import history shows: a fixed text of ours, never a message that can hold a path or SQL. An expected cause
 * is logged in one line, any other with its stack trace. Neither follows from the kind.
 */
final case class DropCause private (failure: Throwable, kind: DropCause.Kind, reason: String, isExpected: Boolean)

object DropCause:
  enum Kind:
    /** The Library has the file's content */
    case Duplicate

    /** The importer does not support this media type */
    case Unsupported

    /** The importer supports the type but cannot decode the file */
    case Undecodable

    /** Its folder would have the name of an External folder */
    case ExternalInTheWay

    /**
     * Says nothing of the file: a stop, the app's own store or database, the importer, the External folder, a destination in the
     * Trash, a file that changed while it was read
     */
    case NoFaultOfFile

    /** Held against the file: any other cause, one with no row too */
    case FaultOfFile

  // Reasons as the Import history shows them, beside those that are an exception's own fixed text
  val DUPLICATE = "Duplicate asset"
  val UNSUPPORTED = "Unsupported media type"
  val UNDECODABLE_IMAGE = "Cannot decode image"
  val UNDECODABLE_VIDEO = "Cannot decode video"
  val SCENE_MODELS = "Cannot load the image models"
  val STORAGE = "Storage error"
  val QUEUE_UNAVAILABLE = "Import queue unavailable"

  /** The one table of causes. A cause with no row is the file's fault and an unknown error, logged with its stack trace */
  def of(failure: Throwable): DropCause =
    def expected(kind: Kind, reason: String) = DropCause(failure, kind, reason, isExpected = true)
    def unexpected(kind: Kind, reason: String) = DropCause(failure, kind, reason, isExpected = false)
    // Only for a message that is a fixed text of ours, or one around the folder rule's, which names a length at most
    def inItsWords(kind: Kind) = expected(kind, failure.getMessage)

    failure match
      case _: DuplicateException => expected(Kind.Duplicate, DUPLICATE)
      case _: UnsupportedMediaTypeException => expected(Kind.Unsupported, UNSUPPORTED)
      case _: ImageException => expected(Kind.Undecodable, UNDECODABLE_IMAGE)
      case _: VideoException => expected(Kind.Undecodable, UNDECODABLE_VIDEO)
      case _: SamePersonDetectedTwiceException => expected(Kind.FaultOfFile, Const.Msg.Err.SAME_PERSON_DETECTED_TWICE)
      case _: ImporterUnavailableException | _: ExternalFolderClosedException | _: FileChangedException =>
        inItsWords(Kind.NoFaultOfFile)
      case destination: ImportDestinationException =>
        // No default: a new `Why` that is not named here fails the build
        val kind = destination.why match
          case Why.InTrash => Kind.NoFaultOfFile
          case Why.ExternalInTheWay => Kind.ExternalInTheWay
          case Why.Uncreatable => Kind.FaultOfFile
        inItsWords(kind)
      // The server stopped under the file: it reads as the files that the stop left pending do after the next start
      case _: SceneEmbedderClosedException => expected(Kind.NoFaultOfFile, ImportService.INTERRUPTED)
      // A model file that is broken, or too little memory: the server's to put right, so the log has its stack trace
      case _: SceneModelsException => unexpected(Kind.NoFaultOfFile, SCENE_MODELS)
      // The queue has logged its refusal
      case _: QueueRefusedException => expected(Kind.NoFaultOfFile, QUEUE_UNAVAILABLE)
      // A disk or a share may give the file again a moment later, so it is tried again
      case _: UnreadableFileException => unexpected(Kind.FaultOfFile, failure.getMessage)
      case _: StorageException => unexpected(Kind.NoFaultOfFile, STORAGE)
      case _: QueryTimeoutException => unexpected(Kind.NoFaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)
      // What the database refuses of the file, it would refuse again on every scan. Any other failure is the database's own
      case refused: SQLException if isRefusal(refused) => unexpected(Kind.FaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)
      case _: SQLException => unexpected(Kind.NoFaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)
      // Its class and message say nothing that a person can act on, and may name the database or a path
      case _ => unexpected(Kind.FaultOfFile, Const.Msg.Err.UNKNOWN_FAILURE)

  // SQLite's primary result codes, and the classes of PostgreSQL's SQLStates, of a statement refused for what it says: a value too
  // long, malformed or of a wrong type, a constraint, a trigger, or a statement the schema has no sense for
  private val SqliteRefusals = Set(
    SQLiteErrorCode.SQLITE_ERROR,
    SQLiteErrorCode.SQLITE_TOOBIG,
    SQLiteErrorCode.SQLITE_CONSTRAINT,
    SQLiteErrorCode.SQLITE_MISMATCH).map(_.code)
  private val PostgresRefusals = Set("21", "22", "23", "42", "P0")

  /**
   * Whether the database refused the statement for what it says, and so would again. Any other failure is the database's own: it
   * cannot be reached, is full, stopping or too busy, or ended the statement in favor of another.
   */
  private def isRefusal(e: SQLException): Boolean =
    BaseDao.driverException(e) match
      // The primary code is the low byte of an extended one
      case Some(sqlite: SQLiteException) => SqliteRefusals.contains(sqlite.getResultCode.code & 0xff)
      case other => Option(other.getOrElse(e).getSQLState).exists(state => PostgresRefusals.contains(state.take(2)))
