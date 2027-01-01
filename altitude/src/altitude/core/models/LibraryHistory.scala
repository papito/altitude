package altitude.core.models

import java.time.LocalDateTime

import altitude.core.util.JsonCodec
import altitude.core.util.NameKey
import altitude.core.util.Util

enum HistoryAction(val dbValue: String):
  case AssetsMoved extends HistoryAction("asset_moved")
  case AssetsTrashed extends HistoryAction("asset_trashed")
  case AssetsRestored extends HistoryAction("asset_restored")
  case AssetsPurged extends HistoryAction("asset_purged")
  case TrashEmptied extends HistoryAction("trash_emptied")
  case AssetsSorted extends HistoryAction("asset_sorted")
  case AssetsCurated extends HistoryAction("asset_curated")
  case AssetsStacked extends HistoryAction("asset_stacked")
  case AssetsUnstacked extends HistoryAction("asset_unstacked")
  case RemovedFromStack extends HistoryAction("stack_asset_removed")
  case PrimaryChosen extends HistoryAction("stack_primary_chosen")
  case DuplicatesAccepted extends HistoryAction("duplicates_accepted")
  case DuplicatesDismissed extends HistoryAction("duplicates_dismissed")

  case DatesShifted extends HistoryAction("dates_shifted")
  case DatesSet extends HistoryAction("dates_set")
  case FieldsEdited extends HistoryAction("fields_edited")
  case FieldValueSet extends HistoryAction("field_value_set")
  case FieldValueRemoved extends HistoryAction("field_value_removed")
  case FieldCleared extends HistoryAction("field_cleared")
  case EditSaved extends HistoryAction("edit_saved")
  case EditReverted extends HistoryAction("edit_reverted")
  case VersionUploaded extends HistoryAction("version_uploaded")
  case VersionMadeLatest extends HistoryAction("version_made_latest")
  case VersionDeleted extends HistoryAction("version_deleted")
  case VersionCommentChanged extends HistoryAction("version_comment_changed")

  case AddedToAlbum extends HistoryAction("album_assets_added")
  case RemovedFromAlbum extends HistoryAction("album_assets_removed")
  case LocationSet extends HistoryAction("location_set")
  case LocationCleared extends HistoryAction("location_cleared")
  case RemovedFromLocation extends HistoryAction("location_assets_removed")
  case AlbumAdded extends HistoryAction("album_added")
  case AlbumRenamed extends HistoryAction("album_renamed")
  case AlbumDeleted extends HistoryAction("album_deleted")
  case LocationAdded extends HistoryAction("location_added")
  case LocationRenamed extends HistoryAction("location_renamed")
  case LocationMoved extends HistoryAction("location_moved")
  case LocationDeleted extends HistoryAction("location_deleted")
  case CategoryAdded extends HistoryAction("category_added")
  case CategoryRenamed extends HistoryAction("category_renamed")
  case CategoryDeleted extends HistoryAction("category_deleted")

  case FolderAdded extends HistoryAction("folder_added")
  case FolderRenamed extends HistoryAction("folder_renamed")
  case FolderMoved extends HistoryAction("folder_moved")
  case FolderDeleted extends HistoryAction("folder_deleted")

  case FaceMoved extends HistoryAction("face_moved")
  case FaceMatchRemoved extends HistoryAction("face_match_removed")
  case PersonNamed extends HistoryAction("person_named")
  case PeopleMerged extends HistoryAction("people_merged")
  case PersonHidden extends HistoryAction("person_hidden")
  case PersonShown extends HistoryAction("person_shown")
  case CoverChosen extends HistoryAction("person_cover_chosen")
  case MarkedAsBadMatch extends HistoryAction("person_marked_bad_match")
  case PeopleKeptApart extends HistoryAction("people_kept_apart")
  case PeopleNoLongerKeptApart extends HistoryAction("people_no_longer_kept_apart")

  case CustomFieldAdded extends HistoryAction("custom_field_added")
  case CustomFieldEdited extends HistoryAction("custom_field_edited")
  case CustomFieldDeleted extends HistoryAction("custom_field_deleted")
  case SettingsChanged extends HistoryAction("settings_changed")
  case LibraryRenamed extends HistoryAction("library_renamed")
  case FilesTakenOver extends HistoryAction("files_taken_over")
  case WatchFolderAdded extends HistoryAction("watch_folder_added")
  case WatchFolderEdited extends HistoryAction("watch_folder_edited")
  case WatchFolderPaused extends HistoryAction("watch_folder_paused")
  case WatchFolderResumed extends HistoryAction("watch_folder_resumed")
  case WatchFolderRemoved extends HistoryAction("watch_folder_removed")

  case Uploaded extends HistoryAction("upload_imported")
  case WatchFolderImported extends HistoryAction("watch_folder_imported")
  case ExternalFolderImported extends HistoryAction("external_folder_imported")

  case ChangeUndone extends HistoryAction("change_undone")

object HistoryAction:
  val EVERY: Set[HistoryAction] = values.toSet
  val OF_SCANS: Set[HistoryAction] = Set(WatchFolderImported, ExternalFolderImported)

  def fromDbValue(value: String): HistoryAction =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown Library history action: $value"))

enum HistoryKind(
    val code: String,
    val label: String,
    val actions: List[HistoryAction],
    val externalKinds: List[ExternalHistoryKind] = Nil):

  case Moved extends HistoryKind("moved", "Moved to folder", List(HistoryAction.AssetsMoved))
  case Trashed extends HistoryKind("trashed", "Moved to Trash", List(HistoryAction.AssetsTrashed))
  case Restored extends HistoryKind("restored", "Restored from Trash", List(HistoryAction.AssetsRestored))
  case Purged extends HistoryKind("purged", "Purged", List(HistoryAction.AssetsPurged, HistoryAction.TrashEmptied))
  case Sorted extends HistoryKind("sorted", "Moved out of Triage", List(HistoryAction.AssetsSorted))
  case Curated extends HistoryKind("curated", "Curated", List(HistoryAction.AssetsCurated))
  case Stacked
    extends HistoryKind(
      "stacked",
      "Stacked or unstacked",
      List(
        HistoryAction.AssetsStacked,
        HistoryAction.AssetsUnstacked,
        HistoryAction.RemovedFromStack,
        HistoryAction.PrimaryChosen)
    )

  case Duplicates
    extends HistoryKind(
      "duplicates",
      "Resolved duplicates",
      List(HistoryAction.DuplicatesAccepted, HistoryAction.DuplicatesDismissed))

  case Dates extends HistoryKind("dates", "Set or shifted dates", List(HistoryAction.DatesShifted, HistoryAction.DatesSet))
  case Fields
    extends HistoryKind(
      "fields",
      "Edited fields",
      List(HistoryAction.FieldsEdited, HistoryAction.FieldValueSet, HistoryAction.FieldValueRemoved, HistoryAction.FieldCleared))
  case Edits extends HistoryKind("edits", "Edited an image", List(HistoryAction.EditSaved, HistoryAction.EditReverted))
  case Versions
    extends HistoryKind(
      "versions",
      "Changed a version",
      List(
        HistoryAction.VersionUploaded,
        HistoryAction.VersionMadeLatest,
        HistoryAction.VersionDeleted,
        HistoryAction.VersionCommentChanged)
    )

  case AlbumAssets
    extends HistoryKind(
      "album_assets",
      "Added to or removed from an album",
      List(HistoryAction.AddedToAlbum, HistoryAction.RemovedFromAlbum))
  case LocationAssets
    extends HistoryKind(
      "location_assets",
      "Set or removed a Location",
      List(HistoryAction.LocationSet, HistoryAction.LocationCleared, HistoryAction.RemovedFromLocation))
  case Places
    extends HistoryKind(
      "places",
      "Changed an album or Location",
      List(
        HistoryAction.AlbumAdded,
        HistoryAction.AlbumRenamed,
        HistoryAction.AlbumDeleted,
        HistoryAction.LocationAdded,
        HistoryAction.LocationRenamed,
        HistoryAction.LocationMoved,
        HistoryAction.LocationDeleted,
        HistoryAction.CategoryAdded,
        HistoryAction.CategoryRenamed,
        HistoryAction.CategoryDeleted
      )
    )

  case Folders
    extends HistoryKind(
      "folders",
      "Added, renamed or moved a folder",
      List(HistoryAction.FolderAdded, HistoryAction.FolderRenamed, HistoryAction.FolderMoved))
  case FolderDeletions extends HistoryKind("folder_deletions", "Deleted a folder", List(HistoryAction.FolderDeleted))

  case Faces extends HistoryKind("faces", "Corrected a Face", List(HistoryAction.FaceMoved, HistoryAction.FaceMatchRemoved))
  case People
    extends HistoryKind(
      "people",
      "Named, merged or hid a Person",
      List(
        HistoryAction.PersonNamed,
        HistoryAction.PeopleMerged,
        HistoryAction.PersonHidden,
        HistoryAction.PersonShown,
        HistoryAction.CoverChosen,
        HistoryAction.MarkedAsBadMatch,
        HistoryAction.PeopleKeptApart,
        HistoryAction.PeopleNoLongerKeptApart
      )
    )

  case Setup
    extends HistoryKind(
      "setup",
      "Changed Custom fields, Features or Overrides",
      List(
        HistoryAction.CustomFieldAdded,
        HistoryAction.CustomFieldEdited,
        HistoryAction.CustomFieldDeleted,
        HistoryAction.SettingsChanged)
    )
  case Library
    extends HistoryKind(
      "library",
      "Renamed the Library or took over its files",
      List(HistoryAction.LibraryRenamed, HistoryAction.FilesTakenOver))
  case WatchFolders
    extends HistoryKind(
      "watch_folders",
      "Changed a Watch folder",
      List(
        HistoryAction.WatchFolderAdded,
        HistoryAction.WatchFolderEdited,
        HistoryAction.WatchFolderPaused,
        HistoryAction.WatchFolderResumed,
        HistoryAction.WatchFolderRemoved
      )
    )

  case Imports
    extends HistoryKind(
      "imports",
      "Imported assets",
      List(HistoryAction.Uploaded, HistoryAction.WatchFolderImported, HistoryAction.ExternalFolderImported))

  case External(group: ExternalHistoryGroup)
    extends HistoryKind(s"external${JsonCodec.camelToSnake(group.toString)}", group.label, Nil, group.kinds)

  case Undos extends HistoryKind("undos", "Undid a change", List(HistoryAction.ChangeUndone))

enum HistoryGroup(val label: String, val kinds: List[HistoryKind]):
  case Assets
    extends HistoryGroup(
      "Assets",
      List(
        HistoryKind.Moved,
        HistoryKind.Trashed,
        HistoryKind.Restored,
        HistoryKind.Purged,
        HistoryKind.Sorted,
        HistoryKind.Curated,
        HistoryKind.Stacked,
        HistoryKind.Duplicates
      )
    )
  case Details
    extends HistoryGroup("Details", List(HistoryKind.Dates, HistoryKind.Fields, HistoryKind.Edits, HistoryKind.Versions))
  case AlbumsAndLocations
    extends HistoryGroup("Albums and Locations", List(HistoryKind.AlbumAssets, HistoryKind.LocationAssets, HistoryKind.Places))
  case Folders extends HistoryGroup("Folders", List(HistoryKind.Folders, HistoryKind.FolderDeletions))
  case People extends HistoryGroup("People", List(HistoryKind.Faces, HistoryKind.People))
  case LibrarySetup extends HistoryGroup("Library setup", List(HistoryKind.Setup, HistoryKind.Library, HistoryKind.WatchFolders))
  case Imports extends HistoryGroup("Imports", List(HistoryKind.Imports))
  case ExternalFolders extends HistoryGroup("External folders", ExternalHistoryGroup.values.toList.map(HistoryKind.External(_)))
  case Undo extends HistoryGroup("Undo", List(HistoryKind.Undos))

object HistoryGroup:
  val kinds: List[HistoryKind] = values.toList.flatMap(_.kinds)

  require(
    HistoryAction.values.forall(action => kinds.count(_.actions.contains(action)) == 1),
    "Every Library history action is in exactly one kind of HistoryGroup"
  )

enum HistoryProperty(val dbValue: String, val holdsNames: Boolean = false):
  case Name extends HistoryProperty("name", holdsNames = true)
  case Folder extends HistoryProperty("folder", holdsNames = true)
  case Location extends HistoryProperty("location", holdsNames = true)
  case Category extends HistoryProperty("category", holdsNames = true)
  case Person extends HistoryProperty("person", holdsNames = true)
  case CreatedDate extends HistoryProperty("created_date")
  case DateTaken extends HistoryProperty("date_taken")
  case Field extends HistoryProperty("field")
  case EditControl extends HistoryProperty("edit_control")
  case Comment extends HistoryProperty("comment")
  case Setting extends HistoryProperty("setting")
  case FieldType extends HistoryProperty("field_type")
  case Color extends HistoryProperty("color")
  case IsMultiple extends HistoryProperty("is_multiple")
  case HasPresets extends HistoryProperty("has_presets")
  case Presets extends HistoryProperty("presets")
  case Path extends HistoryProperty("path")
  case DeletesImported extends HistoryProperty("deletes_imported")

object HistoryProperty:
  given JsonCodec.ReadWriter[HistoryProperty] = JsonCodec
    .readwriter[String]
    .bimap(
      _.dbValue,
      value =>
        values
          .find(_.dbValue == value)
          .getOrElse(throw IllegalArgumentException(s"Unknown Library history property: $value")))

final case class HistoryValue(text: Option[String] = None, assets: Option[Int] = None, isDefault: Boolean = false)

object HistoryValue:
  given JsonCodec.ReadWriter[HistoryValue] = JsonCodec.macroRW

final case class HistoryValues(values: List[HistoryValue] = Nil, omitted: Int = 0)

object HistoryValues:
  val MAX_VALUES = 20
  val MAX_CHARACTERS = 500

  given JsonCodec.ReadWriter[HistoryValues] = JsonCodec.macroRW

  def of(texts: String*): HistoryValues = limited(texts.toList.map(text => HistoryValue(Some(text))))

  def counted(assetsOf: Map[Option[String], Int]): HistoryValues =
    limited(assetsOf.toList.sortBy((text, assets) => (-assets, text)).map((text, assets) => HistoryValue(text, Some(assets))))

  private def limited(values: List[HistoryValue]): HistoryValues =
    HistoryValues(
      values.take(MAX_VALUES).map(value => value.copy(text = value.text.map(Util.shortened(_, MAX_CHARACTERS)))),
      omitted = (values.size - MAX_VALUES).max(0))

final case class HistoryChange(
    property: HistoryProperty,
    name: Option[String] = None,
    from: HistoryValues = HistoryValues(),
    to: HistoryValues = HistoryValues())

object HistoryChange:
  given JsonCodec.ReadWriter[HistoryChange] = JsonCodec.macroRW

  def between(former: Map[HistoryProperty, List[String]], now: Map[HistoryProperty, List[String]]): List[HistoryChange] =
    for
      property <- HistoryProperty.values.toList
      (from, to) = (former.getOrElse(property, Nil), now.getOrElse(property, Nil))
      if from != to
    yield HistoryChange(property, from = changedFirst(from, to), to = changedFirst(to, from))

  def ofEdit(applied: EditRecipe): List[HistoryChange] =
    def valuesOf(json: ujson.Value): HistoryValues = json match
      case ujson.Null => HistoryValues()
      case ujson.Str(text) => HistoryValues.of(text)
      case value => HistoryValues.of(value.render())

    val before = EditRecipe.Identity.toJson
    for
      (control, value) <- applied.toJson.value.toList
      if control != "cropFitted" && value != before(control)
    yield HistoryChange(HistoryProperty.EditControl, Some(control), valuesOf(before(control)), valuesOf(value))

  private def changedFirst(values: List[String], others: List[String]): HistoryValues =
    val (kept, changed) =
      if values.size > HistoryValues.MAX_VALUES then values.partition(others.toSet) else (Nil, values)
    HistoryValues.of((changed ++ kept)*)

final case class HistoryNumbers(
    kept: Option[Int] = None,
    trashed: Option[Int] = None,
    minutes: Option[Long] = None,
    left: Option[Int] = None,
    duplicate: Option[Int] = None,
    unsupported: Option[Int] = None,
    failed: Option[Int] = None,
    version: Option[Int] = None,
    restoredFrom: Option[Int] = None,
    sets: Option[Int] = None)

object HistoryNumbers:
  given JsonCodec.ReadWriter[HistoryNumbers] = JsonCodec.macroRW

final case class HistoryDetail(
    names: List[String] = Nil,
    changes: List[HistoryChange] = Nil,
    numbers: HistoryNumbers = HistoryNumbers(),
    files: List[String] = Nil):

  def searchedNames: String =
    val changed = changes.filter(_.property.holdsNames).flatMap(change => change.from.values ++ change.to.values)
    (names ++ changed.flatMap(_.text)).distinct.map(NameKey.of).mkString("\n")

object HistoryDetail:
  val MAX_FILES = 20

  given JsonCodec.ReadWriter[HistoryDetail] = JsonCodec.macroRW

case class LibraryHistoryEntry(
    id: Option[String] = None,
    action: HistoryAction,
    actor: Option[AccountSnapshot] = None,
    assets: Option[Int] = None,
    detail: HistoryDetail = HistoryDetail(),
    undoesId: Option[String] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:
  def position: HistoryPosition = HistoryPosition(createdAt.get, persistedId)

  def author: Option[HistoryAuthor] =
    actor
      .map(account => HistoryAuthor.Account(account.id))
      .orElse(Option.when(HistoryAction.OF_SCANS.contains(action))(HistoryAuthor.Scan))

/** With no authors or no kinds it keeps the entries of all. The name is any part of one, in any case. */
final case class LibraryHistoryFilter(
    authors: Set[HistoryAuthor] = Set.empty,
    kinds: Set[HistoryKind] = Set.empty,
    span: HistorySpan = HistorySpan(),
    name: Option[String] = None):

  def actions: Set[HistoryAction] = if kinds.isEmpty then HistoryAction.EVERY else kinds.flatMap(_.actions)

  def external: ExternalHistorySearch =
    val externalKinds = if kinds.isEmpty then ExternalHistoryKind.EVERY else kinds.flatMap(_.externalKinds)
    ExternalHistorySearch(kinds = externalKinds, span = span, authors = authors, name = name)

enum HistoryListed:
  case OfLibrary(entry: LibraryHistoryEntry)
  case OfExternalFolder(entry: ExternalHistoryEntry, files: ExternalHistoryCounts = ExternalHistoryCounts())

  def position: HistoryPosition = this match
    case OfLibrary(entry) => entry.position
    case OfExternalFolder(entry, _) => entry.position

  def kind: HistoryKind = this match
    case OfLibrary(entry) => HistoryGroup.kinds.find(_.actions.contains(entry.action)).get
    case OfExternalFolder(entry, _) => HistoryGroup.kinds.find(_.externalKinds.contains(entry.kind)).get

  def actor: Option[AccountSnapshot] = this match
    case OfLibrary(entry) => entry.actor
    case OfExternalFolder(entry, _) => entry.actor

  /** None on the entry of an upload whose account is gone: no scan made it */
  def author: Option[HistoryAuthor] = this match
    case OfLibrary(entry) => entry.author
    case OfExternalFolder(entry, _) => Some(entry.author)

/**
 * `undone` has, by their IDs, the entries that the Undos among these took back, and `undos` the Undos of those among these that
 * were undone, by the ID of the entry undone
 */
final case class LibraryHistoryPage(
    entries: List[HistoryListed],
    next: Option[HistoryPosition],
    undone: Map[String, LibraryHistoryEntry] = Map.empty,
    undos: Map[String, LibraryHistoryEntry] = Map.empty)
