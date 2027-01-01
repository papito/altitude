package altitude.core.util

import altitude.core.Const
import altitude.core.Urls
import altitude.core.models.Feature
import altitude.core.models.Permission

enum BatchOp(val apiValue: String, val submitUrl: Urls.InLibrary, val anyOf: Permission*):
  case Move extends BatchOp("move", Urls.Batch.move, Permission.Organize)

  case Recycle extends BatchOp("recycle", Urls.Batch.recycle, Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  case Restore extends BatchOp("restore", Urls.Batch.restore, Permission.Recycle, Permission.CurateOwn, Permission.CurateAll)

  case Purge extends BatchOp("purge", Urls.Batch.purge, Permission.Purge)

  case RemoveFromAlbum extends BatchOp("removeFromAlbum", Urls.Batch.removeFromAlbum, Permission.Organize)

  case RemoveFromLocation extends BatchOp("removeFromLocation", Urls.Batch.removeFromLocation, Permission.Organize)

  case AddToAlbum extends BatchOp("addToAlbum", Urls.Album.assets, Permission.Organize)

  case SetLocation extends BatchOp("setLocation", Urls.Location.assets, Permission.Organize)

  case Sort extends BatchOp("sort", Urls.Triage.sort, Permission.Organize)

  case ShiftDate extends BatchOp("shiftDate", Urls.Batch.shiftDate, Permission.EditMetadata)

  case SetDate extends BatchOp("setDate", Urls.Batch.setDate, Permission.EditMetadata)

  case EditFields extends BatchOp("editFields", Urls.Batch.editFields, Permission.EditMetadata)

  case Export extends BatchOp("export", Urls.Export.archive)

  def actsIn(view: String): Boolean = this match
    case Restore | Purge => view == Const.Search.View.TRASHBIN
    case Move | Recycle | RemoveFromAlbum | RemoveFromLocation | AddToAlbum | SetLocation | ShiftDate | SetDate | EditFields |
        Export =>
      view != Const.Search.View.TRASHBIN
    case Sort => view == Const.Search.View.TRIAGE

  def feature: Option[Feature] = this match
    case RemoveFromAlbum | AddToAlbum => Some(Feature.Albums)
    case RemoveFromLocation | SetLocation => Some(Feature.Locations)
    case Sort => Some(Feature.Triage)
    case Move => Some(Feature.Folders)
    case Recycle | Restore | Purge | ShiftDate | SetDate | EditFields | Export => None

  def leavesExternal: Boolean = this == Move || this == Recycle

object BatchOp:

  type Confirmed = Move.type | Recycle.type | Restore.type | Purge.type | RemoveFromAlbum.type | RemoveFromLocation.type |
    Sort.type

  type Counted = Confirmed | AddToAlbum.type | SetLocation.type | SetDate.type

  type CountedPicked = Move.type | Recycle.type | RemoveFromLocation.type | Sort.type | AddToAlbum.type | SetLocation.type |
    SetDate.type

  case class Target(id: String, name: String)

  def fromApiValue(value: String): Option[BatchOp] = BatchOp.values.find(_.apiValue == value)

  def externalStay(op: BatchOp, external: Int): String = (op, external) match
    case (_, 0) => ""
    case (Recycle, 1) => "This asset cannot be moved to Trash because it belongs to an External folder."
    case (Recycle, n) => s"These $n assets cannot be moved to Trash because they belong to External folders."
    case (_, 1) => "This asset cannot be moved because it belongs to an External folder."
    case (_, n) => s"These $n assets cannot be moved because they belong to External folders."

  def ignored(excluded: Int, external: Int): String =
    val parts = List(
      Option.when(excluded > 0)(Util.counted(excluded, "excluded asset")),
      Option.when(external > 0)(Util.counted(external, "asset in an External folder", "assets in External folders"))
    ).flatten
    if parts.isEmpty then "" else s"Altitude will skip ${parts.mkString(" and ")}."
