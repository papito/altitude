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

case class FolderNamesRefusedException(refusals: Map[Int, ValidationException | DuplicateException])
  extends Exception(s"Refused folder names, by place: ${refusals.mkString(", ")}")

case class ConstraintException(msg: String) extends Exception(msg)

case class UnsupportedMediaTypeException(asset: Asset)
  extends Exception(s"Unsupported media type \"${asset.assetType.mediaType}\"")

case class IllegalOperationException(msg: String) extends IllegalArgumentException(msg)

class ParentFolderRefusedException(msg: String) extends IllegalOperationException(msg)

class ContentImportedMeanwhileException extends IllegalOperationException(Const.Msg.Err.CONTENT_IMPORTED_MEANWHILE)

class VersionRefusedException(msg: String) extends IllegalOperationException(msg)

class VersionUnderWayException extends VersionRefusedException(Const.Msg.Err.VERSION_UNDER_WAY)

class VersionConflictException(val latest: Asset) extends VersionRefusedException(Const.Msg.Err.VERSION_CONFLICT)

class ContentOfAnotherAssetException(val assetId: String) extends VersionRefusedException(Const.Msg.Err.VERSION_OF_ANOTHER_ASSET)

class UndoGoneException extends IllegalOperationException(Const.Msg.Err.UNDO_GONE)

class FieldAssetsChangedException(val assetCount: Int)
  extends IllegalOperationException(Const.Msg.Err.FIELD_ASSETS_CHANGED.format(Util.count(assetCount)))

class FieldLossException(val assetCounts: Map[Int, Int], val unusedPresets: Int)
  extends Exception(s"Unconfirmed loss: assets by Preset ${assetCounts.values.mkString(", ")}; unused Presets $unusedPresets")

case class AlreadyInitializedException() extends Exception(Const.Msg.Err.ALREADY_INITIALIZED)

case class QueryTimeoutException(msg: String) extends Exception(msg)

class FeatureOffException(feature: Feature) extends IllegalOperationException(Const.Msg.Err.FEATURE_OFF.format(feature.label))

case class SearchCursorException(msg: String) extends IllegalArgumentException(msg)

case class MetadataExtractorException(asset: Asset, ex: Throwable) extends Exception(ex)

case class NotFoundException(msg: String, displayMessage: Option[String] = None) extends Exception(msg):
  def userMessage: String = displayMessage.getOrElse(Const.Msg.Err.NOT_FOUND)

object NotFoundException:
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
    case Version extends Row("Version")

    def gone: String = s"$name no longer available."

  def forUser(message: String): NotFoundException = NotFoundException(message, Some(message))

  def ofRow(row: Row, msg: String): NotFoundException = NotFoundException(msg, Some(row.gone))

  def selectedAssets(ids: Set[String]): NotFoundException =
    val display =
      if ids.size == 1 then "1 selected asset is unavailable."
      else s"${Util.count(ids.size)} selected assets are unavailable."
    NotFoundException(s"Cannot find ${ids.size} of the assets in the repository, [${ids.head}] among them", Some(display))

case class ForbiddenException(msg: String) extends Exception(msg)

case class StorageException(msg: String) extends Exception(msg)

class ObjectStoreException(val reason: ObjectStoreException.Reason, msg: String) extends StorageException(msg)

object ObjectStoreException:

  enum Reason(val cause: String, val needsAdmin: Boolean):
    case NotConfigured
      extends Reason("the config file has no Object store with the name that this Library was created with", true)

    case Refused extends Reason("the Object store rejects the server’s keys, their rights or the region", true)

    case BucketMissing extends Reason("the bucket does not exist", true)

    case MarkerMissing extends Reason("the bucket is not the one with this Library’s files", true)

    case OtherServer extends Reason("another server uses this Library’s files", true)

    case Throttled extends Reason("the Object store is getting more requests than it accepts", false)

    case Unreachable extends Reason("the Object store does not answer, or is failing", false)

    case Other extends Reason("the Object store could not carry out a request", false)

case class ImporterUnavailableException(msg: String) extends Exception(msg)

case class ImportDestinationException(why: ImportDestinationException.Why, msg: String) extends Exception(msg)

object ImportDestinationException:
  enum Why:
    case InTrash, ExternalInTheWay, Uncreatable

case class ExternalFolderClosedException(msg: String) extends Exception(msg)

case class FileChangedException() extends Exception(Const.Msg.Err.FILE_CHANGED)

case class UnreadableFileException(cause: IOException) extends IOException(Const.ScannedDirectory.UNREADABLE_FILE, cause)

case class GeocoderException(msg: String) extends Exception(msg)

case class SamePersonDetectedTwiceException(msg: String) extends Exception(msg)

case class VideoException(msg: String) extends Exception(msg)

case class ImageException(msg: String) extends Exception(msg)

case class AnimatedWebpException(msg: String) extends Exception(msg)

case class NoCameraPictureException(msg: String) extends Exception(msg)

case class SceneEmbedderClosedException() extends Exception("The Scene embedder is closed")

case class ModelFilesException(msg: String, cause: Option[Throwable] = None) extends Exception(msg, cause.orNull)

case class BackupException(msg: String, cause: Option[Throwable] = None) extends Exception(msg, cause.orNull)

case class SnapshotException(msg: String, cause: Throwable) extends Exception(msg, cause)

case class MigrationException(msg: String) extends Exception(msg)

case object MigrationStopped extends ControlThrowable("The server's stop ended the Migration of the database")

case class LibraryBusyException(msg: String) extends Exception(msg)

case class QueueRefusedException(msg: String) extends Exception(msg)

case class EditConflictException(state: EditState)
  extends Exception(s"The Edit's edit version is ${state.editVersion}, not the one the save was built on")
