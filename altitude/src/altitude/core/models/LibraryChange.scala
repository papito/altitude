package altitude.core.models

import java.time.LocalDateTime

import altitude.core.util.BatchOp

object LibraryChange:

  case class Origin(folderId: String, isRecycled: Boolean, recycledAt: Option[LocalDateTime])

  case class AddedFolder(id: String, parentId: String, name: String, nameInTrash: Option[String])

  case class HeldValue(value: FieldValue, presetId: Option[String]):
    def identity: String = presetId.orElse(value.key).getOrElse(value.plain)

  case class FieldValuesChange(fieldId: String, before: Set[HeldValue], after: Set[HeldValue], assetIds: Set[String])

enum LibraryChange(val kind: String, val anyOf: Seq[Permission], val feature: Option[Feature], val numOfAssets: Int):

  def this(op: BatchOp, numOfAssets: Int) = this(op.apiValue, op.anyOf, op.feature, numOfAssets)

  case Recycle(assetIds: Set[String], recycledAt: Option[LocalDateTime]) extends LibraryChange(BatchOp.Recycle, assetIds.size)

  case Move(
      destinationId: String,
      from: Map[LibraryChange.Origin, Set[String]],
      primaryOf: Map[String, String],
      intoBrowse: Set[String],
      added: Option[LibraryChange.AddedFolder] = None) extends LibraryChange(BatchOp.Move, from.values.map(_.size).sum)

  case Sort(
      from: Map[String, Set[String]],
      sequenceOf: Map[String, String],
      primaryOf: Map[String, String],
      foldersIntoBrowse: Set[String],
      locationsIntoBrowse: Set[String]) extends LibraryChange(BatchOp.Sort, from.values.map(_.size).sum)

  case ShiftDate(minutes: Long, from: Map[Option[CaptureDateSource], Map[String, LocalDateTime]])
    extends LibraryChange(BatchOp.ShiftDate, from.values.map(_.size).sum)

  case EditFields(fields: List[LibraryChange.FieldValuesChange])
    extends LibraryChange(BatchOp.EditFields, fields.flatMap(_.assetIds).toSet.size)

  case AddToAlbum(album: Album, assetIds: Set[String], isNew: Boolean = false)
    extends LibraryChange(BatchOp.AddToAlbum, assetIds.size)

  case RemoveFromAlbum(album: Album, assetIds: Set[String]) extends LibraryChange(BatchOp.RemoveFromAlbum, assetIds.size)

  case SetLocation(
      location: Location,
      assetIds: Set[String],
      from: Map[Location, Set[String]],
      intoBrowse: Set[String],
      isNew: Boolean = false) extends LibraryChange(BatchOp.SetLocation, assetIds.size)

  case ClearLocation(from: Map[Location, Set[String]]) extends LibraryChange(BatchOp.SetLocation, from.values.map(_.size).sum)

  case RemoveFromLocation(location: Location, assetIds: Set[String])
    extends LibraryChange(BatchOp.RemoveFromLocation, assetIds.size)

  case RemoveFromStack(assetId: String, primaryId: String, wasPrimary: Boolean)
    extends LibraryChange(
      "removeFromStack",
      Seq(Permission.Organize, Permission.CurateOwn, Permission.CurateAll),
      feature = None,
      numOfAssets = 1)

  case DeleteAlbum(album: Album, assetIds: Set[String])
    extends LibraryChange("deleteAlbum", Seq(Permission.Organize), Some(Feature.Albums), assetIds.size)

  case DeleteLocation(location: Location, assetIds: Set[String])
    extends LibraryChange("deleteLocation", Seq(Permission.Organize), Some(Feature.Locations), assetIds.size)

  case DeleteCategory(category: Location, locationIds: Set[String])
    extends LibraryChange("deleteCategory", Seq(Permission.Organize), Some(Feature.Locations), numOfAssets = 0)

  case MoveFolder(folder: Folder, destinationId: String, intoBrowse: Set[String])
    extends LibraryChange("moveFolder", Seq(Permission.Organize), Some(Feature.Folders), numOfAssets = 0)

  case DeleteFolder(folderIds: Set[String], recycle: LibraryChange.Recycle)
    extends LibraryChange("deleteFolder", Seq(Permission.Organize), Some(Feature.Folders), recycle.numOfAssets)

  def isNothing: Boolean = numOfAssets == 0 && !changesMore

  private def changesMore: Boolean = this match
    case move: Move => move.added.isDefined || move.intoBrowse.nonEmpty
    case add: AddToAlbum => add.isNew
    case set: SetLocation => set.isNew || set.intoBrowse.nonEmpty
    case move: MoveFolder => move.folder.parentId != move.destinationId
    case delete: DeleteFolder => delete.folderIds.nonEmpty
    case _: (DeleteAlbum | DeleteLocation | DeleteCategory) => true
    case _ => false

case class Undone(kind: String, isUndone: Boolean, back: Int, left: Int)
