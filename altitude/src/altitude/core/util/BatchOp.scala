package altitude.core.util

import altitude.core.Const
import altitude.core.models.Permission

/**
 * A Batch op on everything a search matches but its Exclusions, which a dialog confirms first. The cases are every Batch op but
 * Curate Selected, which takes picked assets alone. Each has the name a request gives it (`apiValue`), the Permissions any one of
 * which allows it (`anyOf`), and the path of the route its dialog submits to, as the route declares it (`submitPath`). The two
 * adds submit to the routes their dialogs use for picked assets, each a PUT; every other op's is a POST. `Const.batchOps` in
 * `static/js/constants.js` repeats the API values, for the page to ask for an op's dialog and to tell which op is done.
 *
 * A purge and a restore, the Trash's own ops, are confirmed on picked assets as well: their dialog and their submits take the IDs
 * in place of a search. So does a move's submit, for the dialog its folder is chosen in, of picked assets and of a search alike
 * (`htmx/move_to_folder_dialog`). A drop on a folder moves picked assets with no dialog, and a search's after the confirmation.
 *
 * The Permissions are those the op's route for picked assets takes (`AssetController`, `AlbumController`, `LocationController`):
 * the op is the same one, on more assets. Holding one of them opens the route; a recycle and a restore are judged per asset as
 * well (`AssetRules`).
 */
enum BatchOp(val apiValue: String, val submitPath: String, val anyOf: Permission*):
  case Move extends BatchOp("move", "/htmx/batch/r/:repoId/move", Permission.Organize)

  case Recycle
    extends BatchOp("recycle", "/htmx/batch/r/:repoId/recycle", Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  case Restore
    extends BatchOp("restore", "/htmx/batch/r/:repoId/restore", Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  case Purge extends BatchOp("purge", "/htmx/batch/r/:repoId/purge", Permission.Purge)

  case RemoveFromAlbum extends BatchOp("removeFromAlbum", "/htmx/batch/r/:repoId/remove-from-album", Permission.Organize)

  case RemoveFromLocation extends BatchOp("removeFromLocation", "/htmx/batch/r/:repoId/remove-from-location", Permission.Organize)

  case AddToAlbum extends BatchOp("addToAlbum", "/htmx/album/r/:repoId/assets", Permission.Organize)

  case AddToLocation extends BatchOp("addToLocation", "/htmx/location/r/:repoId/assets", Permission.Organize)

  /** Of a search of Triage alone */
  case Sort extends BatchOp("sort", "/htmx/triage/r/:repoId/sort", Permission.Organize)

  /**
   * Whether the op is one of a view's results. A restore and a purge take assets of the Trash alone, and a recycle and the album
   * and Location ops none of them, since an asset in the Trash is in no album and no Location: they leave every other asset as it
   * is, so over another view a count of the search would promise what the op does not do. A move could take an asset out of the
   * Trash, but is not offered there, where a restore does.
   */
  def actsIn(view: String): Boolean = this match
    case Restore | Purge => view == Const.Search.View.TRASHBIN
    case Move | Recycle | RemoveFromAlbum | RemoveFromLocation | AddToAlbum | AddToLocation => view != Const.Search.View.TRASHBIN
    case Sort => view == Const.Search.View.TRIAGE

  /** The URL of the op's submit route in a Library */
  def submitUrl(repoId: String): String = submitPath.replace(":repoId", repoId)

object BatchOp:

  /**
   * An op the shared confirmation dialog words (`htmx/batch_confirm_dialog`): any but the two adds, whose own dialogs, where
   * their target is picked, confirm them. It is a type so that the dialog cannot be asked for an add, and needs no words for one.
   * A move is one of them once its folder is named, as a drop names it; until then the dialog its folder is chosen in confirms it
   * (`htmx/move_to_folder_dialog`).
   */
  type Confirmed = Move.type | Recycle.type | Restore.type | Purge.type | RemoveFromAlbum.type | RemoveFromLocation.type |
    Sort.type

  /** What an op acts with, as its dialog names it: a move's folder, a removal's album or Location */
  case class Target(id: String, name: String)

  def fromApiValue(value: String): Option[BatchOp] = BatchOp.values.find(_.apiValue == value)

  /** How many assets an op takes, as the label of its dialog's action says it after the verb: "1", or "all 1234" */
  def allOf(count: Int): String = if count == 1 then "1" else s"all $count"
