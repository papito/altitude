package altitude.core

import java.io.IOException

import scala.collection.mutable
import scala.util.control.ControlThrowable

import altitude.core.models.Asset
import altitude.core.models.EditState
import altitude.core.models.Feature
import altitude.core.util.Util

case class ValidationException(message: String = "") extends Exception:
  final def isEmpty: Boolean = message.isEmpty && errors.isEmpty
  final def nonEmpty: Boolean = !isEmpty

  val errors: mutable.Map[String, String] = mutable.Map()

  def trigger(): Unit =
    if nonEmpty then throw this

case class DuplicateException(message: Option[String] = None) extends Exception

/**
 * An add of several folders of which one name or more was refused, so it added none (`FolderService.addAll`). Each refused name
 * is given by its place among those of the add, as two can be spelled alike, with what an add of it alone is refused with, or for
 * a name an earlier one has a duplicate that says so.
 */
case class FolderNamesRefusedException(refusals: Map[Int, ValidationException | DuplicateException])
  extends Exception(s"Refused folder names, by place: ${refusals.mkString(", ")}")

case class ConstraintException(msg: String) extends Exception(msg)

case class UnsupportedMediaTypeException(asset: Asset)
  extends Exception(s"Unsupported media type \"${asset.assetType.mediaType}\"")

case class IllegalOperationException(msg: String) extends IllegalArgumentException(msg)

/**
 * An add of a folder refused for its parent, which is in the Trash or is of an External folder (`FolderService.parentOfAdd`). A
 * form shows it at the parent's field. No case class, as a case class cannot extend another.
 */
class ParentFolderRefusedException(msg: String) extends IllegalOperationException(msg)

/**
 * An asset cannot come back among the live ones (`LiveAssets.rejoin`): an import of its content committed while it was on its
 * way. The whole operation is refused, as one to try again. Not a case class: a case class cannot extend another.
 */
class ContentImportedMeanwhileException extends IllegalOperationException(Const.Msg.Err.CONTENT_IMPORTED_MEANWHILE)

/**
 * The Undo is unknown, used, pushed out or expired, or another account's or Library's (`UndoService`); its message does not say
 * which. Not a case class: a case class cannot extend another.
 */
class UndoGoneException extends IllegalOperationException(Const.Msg.Err.UNDO_GONE)

/**
 * A change of a Custom field that reaches all its values, or all those of one Preset, was refused: the assets that have one are
 * not those that the caller confirmed, or have changed while it waited for them. `assetCount` is how many have one now
 * (`CustomFieldService.countAssets`). Not a case class: a case class cannot extend another.
 */
class FieldAssetsChangedException(val assetCount: Int)
  extends IllegalOperationException(Const.Msg.Err.FIELD_ASSETS_CHANGED.format(Util.count(assetCount)))

/**
 * Presets of a Custom field were not turned off: `unusedCount`, the number of its Presets that no asset has now, is not the one
 * that the caller confirmed (`CustomFieldService.countUnusedPresets`). Not a case class: a case class cannot extend another.
 */
class UnusedPresetsChangedException(val unusedCount: Int)
  extends IllegalOperationException(Const.Msg.Err.UNUSED_PRESETS_CHANGED.format(Util.count(unusedCount)))

/**
 * A save of a Custom field's form was refused: it would lose something for good that the user has not confirmed, or not with the
 * numbers there are now. `assetCounts` has, for each deleted Preset by its place in the form, how many assets have it, and
 * `unusedPresets` how many Presets go unused with Presets turned off (`CustomFieldService.saveForm`).
 */
class FieldLossException(val assetCounts: Map[Int, Int], val unusedPresets: Int)
  extends Exception(s"Unconfirmed loss: assets by Preset ${assetCounts.values.mkString(", ")}; unused Presets $unusedPresets")

/** Setup of an instance that a Setup has already set up (`SystemService.initializeSystem`) */
case class AlreadyInitializedException() extends Exception(Const.Msg.Err.ALREADY_INITIALIZED)

/** A read statement ran past the engine's time limit for reads and was cancelled */
case class QueryTimeoutException(msg: String) extends Exception(msg)

/** A request for something of a Feature that the context Library has turned off */
class FeatureOffException(feature: Feature) extends IllegalOperationException(Const.Msg.Err.FEATURE_OFF.format(feature.label))

/** A grouped-search continuation cursor that is malformed or belongs to a different search */
case class SearchCursorException(msg: String) extends IllegalArgumentException(msg)

case class MetadataExtractorException(asset: Asset, ex: Throwable) extends Exception(ex)

/** `msg` is the log's, which may name a table, a column, an ID or a path; a person reads `displayMessage`, or a fixed text */
case class NotFoundException(msg: String, displayMessage: Option[String] = None) extends Exception(msg):
  def userMessage: String = displayMessage.getOrElse(Const.Msg.Err.NOT_FOUND)

object NotFoundException:
  /** The kinds of row a request names by ID, by the name the UI gives them */
  enum Row(val name: String):
    case Asset extends Row("Asset")
    case Person extends Row("Person")
    case Face extends Row("Face")
    case Import extends Row("Import")
    case Album extends Row("Album")
    case Location extends Row("Location")
    case Folder extends Row("Folder")
    case WatchFolder extends Row("Watch folder")
    case ExternalFolder extends Row("External folder")
    case CustomField extends Row("Custom field")
    case Library extends Row("Library")
    case Account extends Row("Account")

    /** What a person reads of one that is gone, or that the account may not see */
    def gone: String = s"$name no longer available."

  /** One whose message is written for people */
  def forUser(message: String): NotFoundException = NotFoundException(message, Some(message))

  /** One of a row of the kind: `msg` for the log, [[Row.gone]] for people */
  def ofRow(row: Row, msg: String): NotFoundException = NotFoundException(msg, Some(row.gone))

  def selectedAssets(ids: Set[String]): NotFoundException =
    val display =
      if ids.size == 1 then "1 selected asset is unavailable."
      else s"${Util.count(ids.size)} selected assets are unavailable."
    NotFoundException(s"Cannot find ${ids.size} of the assets in the repository, [${ids.head}] among them", Some(display))

/** The account may not do what it asked, by a rule a route's decorators cannot decide: a 403 (`BaseController.answering`) */
case class ForbiddenException(msg: String) extends Exception(msg)

case class StorageException(msg: String) extends Exception(msg)

/** An Object store did not do what it was asked, or a Library names none to ask */
class ObjectStoreException(val reason: ObjectStoreException.Reason, msg: String) extends StorageException(msg)

object ObjectStoreException:

  /**
   * @param cause
   *   Names no key, address or bucket: besides an Admin and the log, whoever creates a Library is told it, in Setup before there
   *   is any account
   * @param needsAdmin
   *   Whether it stays so until somebody changes something. The others may pass by themselves.
   */
  enum Reason(val cause: String, val needsAdmin: Boolean):
    /** The Library's Storage names no Object store of the config */
    case NotConfigured
      extends Reason("the config file has no Object store with the name that this Library was created with", true)

    /** The Object store refuses the keys, what they ask for, or the region that the requests are signed for */
    case Refused extends Reason("the Object store rejects the server’s keys, their rights or the region", true)

    case BucketMissing extends Reason("the bucket does not exist", true)

    /** The bucket has no marker of the Library (`ObjectStoreService.requireMarker`): it is not the one that has its files */
    case MarkerMissing extends Reason("the bucket is not the one with this Library’s files", true)

    /**
     * The marker names another server, which alone may use the Library's files until an Admin has this one take them over
     * (`FileStores.takeOver`). Expected after a Server restore, as the original server may still run.
     */
    case OtherServer extends Reason("another server uses this Library’s files", true)

    /** It answers, and asks for fewer requests */
    case Throttled extends Reason("the Object store is getting more requests than it accepts", false)

    /** It does not answer in time, or answers that it is out of order */
    case Unreachable extends Reason("the Object store does not answer, or is failing", false)

    /** Says nothing of the Object store: the thread was interrupted, or this one request was no good */
    case Other extends Reason("the Object store could not carry out a request", false)

/** The account an imported file is inserted for is gone or deactivated by then, so nobody can own the asset: the file fails */
case class ImporterUnavailableException(msg: String) extends Exception(msg)

/**
 * A file of an Import cannot be sorted into its folder, and `why` says which it is: the Import's destination is in the Trash, an
 * External folder has the name of the file's top folder, or a folder of the file's path cannot be created, as its name is one the
 * folder rule refuses or another folder holds. The file fails with this, and the message says the same to people.
 */
case class ImportDestinationException(why: ImportDestinationException.Why, msg: String) extends Exception(msg)

object ImportDestinationException:
  enum Why:
    case InTrash, ExternalInTheWay, Uncreatable

/**
 * An External folder takes no more files, or not this one: it was paused, removed or led to another directory since the file was
 * read, or since its scan began. The fault is no file's, and the message says which it was.
 */
case class ExternalFolderClosedException(msg: String) extends Exception(msg)

/**
 * A file of an External folder is not as it was when its import began: it changed, or is gone. What was read of it may be of two
 * contents, so nothing of it is kept.
 */
case class FileChangedException() extends Exception(Const.Msg.Err.FILE_CHANGED)

/**
 * A file that an import is of cannot be read, or reads as other bytes than it was described by: the fault may be the disk's or
 * the network's and be over the next time, so it says nothing of what the file is.
 */
case class UnreadableFileException(cause: IOException) extends IOException(Const.ScannedDirectory.UNREADABLE_FILE, cause)

/** The external geocoder could not be reached or did not answer with a list of places */
case class GeocoderException(msg: String) extends Exception(msg)

case class SamePersonDetectedTwiceException(msg: String) extends Exception(msg)

/** A video FFmpeg cannot open, that has no video stream, or of which no frame decodes */
case class VideoException(msg: String) extends Exception(msg)

/** An image no image reader can decode */
case class ImageException(msg: String) extends Exception(msg)

/**
 * The Scene embedder is closed: the server is stopping, and an import still under way once its drain ran out asked for a pass. It
 * is no failed pass. The image is not one the models could not embed, so nothing of it may be kept as if it were: the file fails,
 * as the files the stop left pending do at the next start.
 */
case class SceneEmbedderClosedException() extends Exception("The Scene embedder is closed")

/**
 * The model files could not be put in place: too little free space, a failed download, or a size or SHA-256 off its pin. The
 * message names the missing files, their URLs and the directory to put them in by hand; the cause is the download's I/O error.
 */
case class ModelFilesException(msg: String, cause: Option[Throwable] = None) extends Exception(msg, cause.orNull)

/**
 * A backup that failed or was stopped, so it left no new Backup, or a Server restore that failed or was refused. The message is
 * for an Admin; the cause, for the log, may name a path.
 */
case class BackupException(msg: String, cause: Option[Throwable] = None) extends Exception(msg, cause.orNull)

/** The database could not be copied before a Migration, which therefore changed nothing */
case class SnapshotException(msg: String, cause: Throwable) extends Exception(msg, cause)

/** The Migration that a start ran has failed, and `MigrationService.migrate` has logged the cause */
case class MigrationException(msg: String) extends Exception(msg)

/** The server's stop has ended the Migration under way. A `ControlThrowable`, so that `NonFatal` does not take it for a failure. */
case object MigrationStopped extends ControlThrowable("The server's stop ended the Migration of the database")

/**
 * A write bounded in time (`TransactionManager.withTransactionWithin`) ran out of its limit, waiting for a connection, on a lock
 * or before its commit, and gave up, rolled back: nothing of it was saved. A 409, to be tried again (`BaseController.answering`,
 * `answeringJson`); not the 503 of a stop, nor `BusyException`'s.
 */
case class LibraryBusyException(msg: String) extends Exception(msg)

/** Work bounded to a few at once has no free slot: a 503, to be asked again */
case class BusyException(msg: String) extends Exception(msg)

/** A queue did not take an element: it was full, closed, or its stream had stopped */
case class QueueRefusedException(msg: String) extends Exception(msg)

/** A save built on an edit version the Edit has moved on from: carries the current state, answered with a 409 to adopt */
case class EditConflictException(state: EditState)
  extends Exception(s"The Edit's edit version is ${state.editVersion}, not the one the save was built on")
