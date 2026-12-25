package altitude.core.models

import java.time.LocalDateTime

import altitude.core.util.BatchOp

object LibraryChange:

  /** Where assets were before a change: in a folder, or in none (the empty ID), and out of the Trash, or in it with their stamp */
  case class Origin(folderId: String, isRecycled: Boolean, recycledAt: Option[LocalDateTime])

  /** A folder that a change added, as the add left it, with its `nameInTrash` where the add brought it back from there */
  case class AddedFolder(id: String, parentId: String, name: String, nameInTrash: Option[String])

/**
 * A change that an account made to a Library, with all that its Undo needs to take it back (`UndoService`). It is kept in memory
 * and can be of every asset of a Library, so a case holds the IDs of its assets and no rows of them, grouped by what they have in
 * common.
 *
 * @param kind
 *   Names the change in the answer of its Undo
 * @param anyOf
 *   The Permissions any one of which allowed the change, which its Undo takes too
 * @param feature
 *   The Feature that the change belongs to: a Library with it off offers neither the change nor its Undo
 */
enum LibraryChange(val kind: String, val anyOf: Seq[Permission], val feature: Option[Feature]):

  /** A change made by a Batch op, or by the same operation on picked assets */
  def this(op: BatchOp) = this(op.apiValue, op.anyOf, op.feature)

  /** The assets that one recycle put in the Trash, and when it ran, which is their stamp there */
  case Recycle(assetIds: Set[String], recycledAt: Option[LocalDateTime]) extends LibraryChange(BatchOp.Recycle)

  /**
   * The assets that one move put into the folder `destinationId`, by where they were, without those that were in it already. For
   * each that it took out of a Stack, `primaryOf` has the primary. `added` is that folder where the move added it for them.
   */
  case Move(
      destinationId: String,
      from: Map[LibraryChange.Origin, Set[String]],
      primaryOf: Map[String, String],
      added: Option[LibraryChange.AddedFolder] = None) extends LibraryChange(BatchOp.Move)

  /** The assets that one add put into the album, without those that were in it already. `isNew` where the add made the album. */
  case AddToAlbum(album: Album, assetIds: Set[String], isNew: Boolean = false) extends LibraryChange(BatchOp.AddToAlbum)

  /** The assets that one removal took out of the album, and the album as it was, in case it is deleted before the Undo */
  case RemoveFromAlbum(album: Album, assetIds: Set[String]) extends LibraryChange(BatchOp.RemoveFromAlbum)

  /** The assets that one add put into the Location, without those that were in it already */
  case AddToLocation(locationId: String, assetIds: Set[String]) extends LibraryChange(BatchOp.AddToLocation)

  /** As [[RemoveFromAlbum]], of a Location */
  case RemoveFromLocation(location: Location, assetIds: Set[String]) extends LibraryChange(BatchOp.RemoveFromLocation)

  def isNothing: Boolean = this match
    case Recycle(assetIds, _) => assetIds.isEmpty
    case Move(_, from, _, added) => from.isEmpty && added.isEmpty
    case AddToAlbum(_, assetIds, isNew) => assetIds.isEmpty && !isNew
    case RemoveFromAlbum(_, assetIds) => assetIds.isEmpty
    case AddToLocation(_, assetIds) => assetIds.isEmpty
    case RemoveFromLocation(_, assetIds) => assetIds.isEmpty

/**
 * What the Undo of a change did: the [[LibraryChange.kind]] of the change, whether anything of it was undone, how many of its
 * assets went `back` to how they were before it, and how many it `left` as they are now: changed again since, purged, with a live
 * asset of the same content, or with their folder gone for good. The assets do not tell whether anything was undone, as a move
 * can have added its folder alone.
 */
case class Undone(kind: String, isUndone: Boolean, back: Int, left: Int)
