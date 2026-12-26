package altitude.core.models

import java.time.LocalDateTime

import altitude.core.util.BatchOp

object LibraryChange:

  /** Where assets were before a change: in a folder, or in none (the empty ID), and out of the Trash, or in it with their stamp */
  case class Origin(folderId: String, isRecycled: Boolean, recycledAt: Option[LocalDateTime])

  /** A folder that a change added, as the add left it, with its `nameInTrash` where the add brought it back from there */
  case class AddedFolder(id: String, parentId: String, name: String, nameInTrash: Option[String])

  /** A value that an asset had in a Custom field, with the ID of the Preset if it was one */
  case class HeldValue(value: FieldValue, presetId: Option[String]):
    /** What tells it from the other values of its field */
    def identity: String = presetId.orElse(value.key).getOrElse(value.plain)

  /** What a change did in one Custom field to the assets that had the same values there: those `before` it, and those `after` it */
  case class FieldValuesChange(fieldId: String, before: Set[HeldValue], after: Set[HeldValue], assetIds: Set[String])

/**
 * A change that an account made to a Library, with all that its Undo needs to take it back (`UndoService`). It is kept in memory
 * and can be of every asset of a Library, so a case holds no rows of its assets, only their IDs, grouped by what they have in
 * common, and what its Undo needs to know of each. `intoBrowse` has the IDs of the Triaged folders, or of the Triaged Location
 * and its Category, that the change took into Browse. A sort can take both kinds, each in a field of its own.
 *
 * @param kind
 *   Names the change in the answer of its Undo
 * @param anyOf
 *   The Permissions any one of which allowed the change, which its Undo takes too
 * @param feature
 *   The Feature that the change belongs to: a Library with it off offers neither the change nor its Undo
 * @param numOfAssets
 *   How many assets the change was of
 */
enum LibraryChange(val kind: String, val anyOf: Seq[Permission], val feature: Option[Feature], val numOfAssets: Int):

  /** A change made by a Batch op, or by the same operation on picked assets */
  def this(op: BatchOp, numOfAssets: Int) = this(op.apiValue, op.anyOf, op.feature, numOfAssets)

  /** The assets that one recycle put in the Trash, and when it ran, which is their stamp there */
  case Recycle(assetIds: Set[String], recycledAt: Option[LocalDateTime]) extends LibraryChange(BatchOp.Recycle, assetIds.size)

  /**
   * The assets that one move put into the folder `destinationId`, by where they were, without those that were in it already. For
   * each that it took out of a Stack, `primaryOf` has the primary. `added` is that folder where the move added it for them.
   */
  case Move(
      destinationId: String,
      from: Map[LibraryChange.Origin, Set[String]],
      primaryOf: Map[String, String],
      intoBrowse: Set[String],
      added: Option[LibraryChange.AddedFolder] = None) extends LibraryChange(BatchOp.Move, from.values.map(_.size).sum)

  /**
   * The assets that one sort took out of Triage, by the folder that each was in. Those from none (the empty ID) went to the root
   * folder. `sequenceOf` has the Sequence of each that was in one, and `primaryOf` the primary of each that the sort took out of
   * a Stack. `locationsIntoBrowse` has the Categories of the Triaged Locations too.
   */
  case Sort(
      from: Map[String, Set[String]],
      sequenceOf: Map[String, String],
      primaryOf: Map[String, String],
      foldersIntoBrowse: Set[String],
      locationsIntoBrowse: Set[String]) extends LibraryChange(BatchOp.Sort, from.values.map(_.size).sum)

  /**
   * The assets whose dates one shift moved by `minutes`: the former date of each, grouped by the source of that date. Assets with
   * no date are left out.
   */
  case ShiftDate(minutes: Long, from: Map[Option[CaptureDateSource], Map[String, LocalDateTime]])
    extends LibraryChange(BatchOp.ShiftDate, from.values.map(_.size).sum)

  /** The assets whose values one change replaced, added or took, field by field. A Preset that it added stays in an Undo. */
  case EditFields(fields: List[LibraryChange.FieldValuesChange])
    extends LibraryChange(BatchOp.EditFields, fields.flatMap(_.assetIds).toSet.size)

  /** The assets that one add put into the album, without those that were in it already. `isNew` where the add made the album. */
  case AddToAlbum(album: Album, assetIds: Set[String], isNew: Boolean = false)
    extends LibraryChange(BatchOp.AddToAlbum, assetIds.size)

  /** The assets that one removal took out of the album, and the album as it was, in case it is deleted before the Undo */
  case RemoveFromAlbum(album: Album, assetIds: Set[String]) extends LibraryChange(BatchOp.RemoveFromAlbum, assetIds.size)

  /** The assets that one add put into the Location, without those that were in it already */
  case AddToLocation(location: Location, assetIds: Set[String], intoBrowse: Set[String])
    extends LibraryChange(BatchOp.AddToLocation, assetIds.size)

  /** As [[RemoveFromAlbum]], of a Location */
  case RemoveFromLocation(location: Location, assetIds: Set[String])
    extends LibraryChange(BatchOp.RemoveFromLocation, assetIds.size)

  /**
   * The delete of an album: the album as it was, and the assets that it held, with those in the Trash and Recoverable ones that
   * would have come back to it
   */
  case DeleteAlbum(album: Album, assetIds: Set[String])
    extends LibraryChange("deleteAlbum", Seq(Permission.Organize), Some(Feature.Albums), assetIds.size)

  /** As [[DeleteAlbum]], of a Location */
  case DeleteLocation(location: Location, assetIds: Set[String])
    extends LibraryChange("deleteLocation", Seq(Permission.Organize), Some(Feature.Locations), assetIds.size)

  /** The delete of a Category: the Category as it was, and the Locations that the delete moved to the top level */
  case DeleteCategory(category: Location, locationIds: Set[String])
    extends LibraryChange("deleteCategory", Seq(Permission.Organize), Some(Feature.Locations), numOfAssets = 0)

  /** The move of a folder into the folder `destinationId`: the folder as it was before, under its former parent */
  case MoveFolder(folder: Folder, destinationId: String, intoBrowse: Set[String])
    extends LibraryChange("moveFolder", Seq(Permission.Organize), Some(Feature.Folders), numOfAssets = 0)

  /** The delete of a folder: the folders that it put in the Trash, that one and any below it, and the recycle of their assets */
  case DeleteFolder(folderIds: Set[String], recycle: LibraryChange.Recycle)
    extends LibraryChange("deleteFolder", Seq(Permission.Organize), Some(Feature.Folders), recycle.numOfAssets)

  def isNothing: Boolean = numOfAssets == 0 && !changesMore

  /** Whether the change did something with or without assets */
  private def changesMore: Boolean = this match
    case move: Move => move.added.isDefined || move.intoBrowse.nonEmpty
    case add: AddToAlbum => add.isNew
    case move: MoveFolder => move.folder.parentId != move.destinationId
    case delete: DeleteFolder => delete.folderIds.nonEmpty
    case _: (DeleteAlbum | DeleteLocation | DeleteCategory) => true
    case _ => false

/**
 * What the Undo of a change did: the [[LibraryChange.kind]] of the change, whether anything of it was undone, how many of its
 * assets went `back` to how they were before it, and how many it `left` as they are now: changed again since, purged, with a live
 * asset of the same content, or with their folder gone for good. The assets do not tell whether anything was undone, as a change
 * can be of a folder, an album or a Location with no asset in it.
 */
case class Undone(kind: String, isUndone: Boolean, back: Int, left: Int)
