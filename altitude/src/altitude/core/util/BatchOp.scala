package altitude.core.util

import altitude.core.Const
import altitude.core.Urls
import altitude.core.models.Feature
import altitude.core.models.Permission

/**
 * A Batch op on everything a search matches but its Exclusions, which a dialog confirms first. The cases are every Batch op but
 * Curate Selected, which takes picked assets alone. Each has the name a request gives it (`apiValue`), the Permissions any one of
 * which allows it (`anyOf`), and the route its dialog submits to (`submitUrl`). The two adds submit to the routes their dialogs
 * use for picked assets, each a PUT; every other op's is a POST. `Const.batchOps` in `static/js/constants.js` repeats the API
 * values, for the page to ask for an op's dialog and to tell which op is done.
 *
 * A purge and a restore, the Trash's own ops, are confirmed on picked assets as well: their dialog and their submits take the IDs
 * in place of a search. The dialogs and submits of a date shift and of a change of fields do too, since what they do is always
 * chosen there, and so does a move's submit, for the dialog its folder is chosen in, of picked assets and of a search alike
 * (`htmx/move_to_folder_dialog`). A drop on a folder moves picked assets with no dialog, and a search's after the confirmation.
 * An export takes picked assets or a search too.
 *
 * The Permissions are those the op's route for picked assets takes (`AssetController`, `AlbumController`, `LocationController`):
 * the op is the same one, on more assets. Holding one of them opens the route; a recycle and a restore are judged per asset as
 * well (`AssetRules`). An export changes nothing, so it needs no Permission.
 */
enum BatchOp(val apiValue: String, val submitUrl: Urls.InLibrary, val anyOf: Permission*):
  case Move extends BatchOp("move", Urls.Batch.move, Permission.Organize)

  case Recycle extends BatchOp("recycle", Urls.Batch.recycle, Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  case Restore extends BatchOp("restore", Urls.Batch.restore, Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  case Purge extends BatchOp("purge", Urls.Batch.purge, Permission.Purge)

  case RemoveFromAlbum extends BatchOp("removeFromAlbum", Urls.Batch.removeFromAlbum, Permission.Organize)

  case RemoveFromLocation extends BatchOp("removeFromLocation", Urls.Batch.removeFromLocation, Permission.Organize)

  case AddToAlbum extends BatchOp("addToAlbum", Urls.Album.assets, Permission.Organize)

  case AddToLocation extends BatchOp("addToLocation", Urls.Location.assets, Permission.Organize)

  /** Of a search of Triage alone */
  case Sort extends BatchOp("sort", Urls.Triage.sort, Permission.Organize)

  case ShiftDate extends BatchOp("shiftDate", Urls.Batch.shiftDate, Permission.EditMetadata)

  case EditFields extends BatchOp("editFields", Urls.Batch.editFields, Permission.EditMetadata)

  case Export extends BatchOp("export", Urls.Export.archive)

  /**
   * Whether the op is one of a view's results. A restore and a purge take assets of the Trash alone, and a recycle and the album
   * and Location ops none of them, since an asset in the Trash is in no album and no Location: they leave every other asset as it
   * is, so over another view a count of the search would promise what the op does not do. A move could take an asset out of the
   * Trash, but is not offered there, where a restore does. Nor are a date shift and a change of fields, since assets in the Trash
   * are not edited, or an export.
   */
  def actsIn(view: String): Boolean = this match
    case Restore | Purge => view == Const.Search.View.TRASHBIN
    case Move | Recycle | RemoveFromAlbum | RemoveFromLocation | AddToAlbum | AddToLocation | ShiftDate | EditFields | Export =>
      view != Const.Search.View.TRASHBIN
    case Sort => view == Const.Search.View.TRIAGE

  /** The Feature that the op is of, without which a Library does not have it */
  def feature: Option[Feature] = this match
    case RemoveFromAlbum | AddToAlbum => Some(Feature.Albums)
    case RemoveFromLocation | AddToLocation => Some(Feature.Locations)
    case Sort => Some(Feature.Triage)
    case Move => Some(Feature.Folders)
    case Recycle | Restore | Purge | ShiftDate | EditFields | Export => None

  /** Whether the op leaves the External assets of what it acts on where they are, so that its dialog counts them apart */
  def leavesExternal: Boolean = this == Move || this == Recycle

object BatchOp:

  /**
   * An op the shared confirmation dialog words (`htmx/batch_confirm_dialog`): any but the two adds, the date shift, the change of
   * fields and the export, which have dialogs of their own. It is a type so that the dialog cannot be asked for one of these, and
   * needs no words for it. A move is one of them once its folder is named, as a drop names it; until then the dialog its folder
   * is chosen in confirms it (`htmx/move_to_folder_dialog`).
   */
  type Confirmed = Move.type | Recycle.type | Restore.type | Purge.type | RemoveFromAlbum.type | RemoveFromLocation.type |
    Sort.type

  /**
   * An op whose dialog needs only the number of assets a search matches: those of a date shift, a change of fields and an export
   * need more
   */
  type Counted = Confirmed | AddToAlbum.type | AddToLocation.type

  /** What an op acts with, as its dialog names it: a move's folder, a removal's album or Location */
  case class Target(id: String, name: String)

  def fromApiValue(value: String): Option[BatchOp] = BatchOp.values.find(_.apiValue == value)

  /**
   * What an op's dialog says of the `external` ones it leaves ([[BatchOp.leavesExternal]]) where it has nothing else to take, in
   * place of the words that say there is nothing; nothing of none. Where it takes some, the dialog counts them among what it
   * ignores (`includes/batch_assets`). The page says the same once the op is done (`externalStay` in
   * `static/js/assets/asset-actions.js`).
   */
  def externalStay(op: BatchOp, external: Int): String = (op, external) match
    case (_, 0) => ""
    case (Recycle, 1) => "This asset cannot be moved to Trash because it belongs to an External folder."
    case (Recycle, n) => s"These $n assets cannot be moved to Trash because they belong to External folders."
    case (_, 1) => "This asset cannot be moved because it belongs to an External folder."
    case (_, n) => s"These $n assets cannot be moved because they belong to External folders."

  /**
   * What a Move's or a Recycle's dialog says it leaves beside what it takes: the `excluded` and the `external` ones, in a
   * sentence, or nothing of none
   */
  def ignored(excluded: Int, external: Int): String =
    val parts = List(
      Option.when(excluded > 0)(Util.counted(excluded, "excluded asset")),
      Option.when(external > 0)(Util.counted(external, "asset in an External folder", "assets in External folders"))
    ).flatten
    if parts.isEmpty then "" else s"Altitude will skip ${parts.mkString(" and ")}."
