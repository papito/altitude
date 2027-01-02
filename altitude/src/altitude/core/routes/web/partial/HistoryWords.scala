package altitude.core.routes.web.partial

import java.time.LocalDate
import java.time.LocalDateTime
import play.twirl.api.Html
import play.twirl.api.HtmlFormat
import play.twirl.api.StringInterpolation

import scala.util.Try

import altitude.core.models.CaptureDateSource
import altitude.core.models.CustomFieldType
import altitude.core.models.ExternalHistoryCounts
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.FieldColor
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryAuthor
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryKind
import altitude.core.models.HistoryListed
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValue
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.SettingGroup
import altitude.core.models.Settings
import altitude.core.models.SettingType
import altitude.core.service.scan.ExternalReturns
import altitude.core.util.Util

object HistoryWords:
  final case class Line(label: String, words: Html)

  private val MAX_NAMES = 3
  private val MAX_VALUE_CHARACTERS = 60
  private val MINUTES_PER_DAY = 24 * 60

  private val ADDED_OR_REMOVED = Set(
    HistoryAction.CustomFieldAdded,
    HistoryAction.CustomFieldDeleted,
    HistoryAction.WatchFolderAdded,
    HistoryAction.WatchFolderRemoved,
    HistoryAction.VersionUploaded,
    HistoryAction.VersionDeleted,
    HistoryAction.Uploaded,
    HistoryAction.WatchFolderImported,
    HistoryAction.ExternalFolderImported
  )

  private val EDIT_CONTROLS = Map(
    "rotate" -> "Rotate",
    "flipH" -> "Flip horizontally",
    "flipV" -> "Flip vertically",
    "straighten" -> "Straighten",
    "crop" -> "Crop",
    "keepInside" -> "Keep the crop inside the image",
    "exposure" -> "Exposure",
    "contrast" -> "Contrast",
    "highlights" -> "Highlights",
    "shadows" -> "Shadows",
    "whites" -> "Whites",
    "blacks" -> "Blacks",
    "gamma" -> "Gamma",
    "curve" -> "Tone curve",
    "temperature" -> "Temperature",
    "tint" -> "Tint",
    "vibrance" -> "Vibrance",
    "saturation" -> "Saturation",
    "sharpen" -> "Sharpen",
    "clarity" -> "Clarity",
    "vignette" -> "Vignette",
    "grain" -> "Grain"
  )

  def keptFor(ownDays: Int, externalDays: Option[Int]): String =
    def time(days: Int): String = if days == 0 then "forever" else s"for ${Util.counted(days, "day")}"
    val others = externalDays.filter(_ != ownDays).fold("")(days => s", and those about External folders ${time(days)}")
    s"Entries are kept ${time(ownDays)}$others."

  def authorOf(listed: HistoryListed): String = listed.author match
    case Some(HistoryAuthor.Scan) => "A scan"
    case Some(HistoryAuthor.DailyJob) => "The daily job"
    case _ => listed.actor.fold("Deleted account")(_.name)

  def iconOf(listed: HistoryListed): (String, String) = listed match
    case HistoryListed.OfExternalFolder(entry, _) => iconOf(entry.kind)
    case HistoryListed.OfLibrary(_) =>
      listed.kind match
        case HistoryKind.Moved => ("folder", "info")
        case HistoryKind.Trashed | HistoryKind.FolderDeletions => ("trash-alt", "warning")
        case HistoryKind.Restored => ("trash-restore-alt", "success")
        case HistoryKind.Purged => ("fire", "error")
        case HistoryKind.Sorted => ("inbox", "accent")
        case HistoryKind.Curated => ("check-double", "accent")
        case HistoryKind.Stacked => ("layer-group", "neutral")
        case HistoryKind.Duplicates => ("clone", "accent")
        case HistoryKind.Dates => ("clock", "info")
        case HistoryKind.Fields => ("tag", "info")
        case HistoryKind.Edits => ("crop-alt", "info")
        case HistoryKind.Versions => ("history", "info")
        case HistoryKind.AlbumAssets => ("images", "info")
        case HistoryKind.LocationAssets => ("map-marker-alt", "info")
        case HistoryKind.Places => ("images", "neutral")
        case HistoryKind.Folders => ("folder", "neutral")
        case HistoryKind.Faces | HistoryKind.People => ("user", "magenta")
        case HistoryKind.Setup | HistoryKind.Library => ("cog", "neutral")
        case HistoryKind.WatchFolders => ("eye", "neutral")
        case HistoryKind.Imports => ("upload", "info")
        case HistoryKind.Undos => ("undo-alt", "success")
        case HistoryKind.External(_) => ("folder", "neutral")

  def iconOf(kind: ExternalHistoryKind): (String, String) = kind match
    case ExternalHistoryKind.Removed | ExternalHistoryKind.RemovedGone => ("minus-circle", "error")
    case ExternalHistoryKind.HoldBegun => ("exclamation-triangle", "warning")
    case ExternalHistoryKind.HoldEnded | ExternalHistoryKind.PathProven => ("check-circle", "success")
    case ExternalHistoryKind.ChangesAccepted => ("check-double", "accent")
    case ExternalHistoryKind.PathEdited => ("pen", "accent")
    case ExternalHistoryKind.Paused => ("pause", "neutral")
    case ExternalHistoryKind.Resumed => ("play", "neutral")
    case ExternalHistoryKind.Unavailable => ("unlink", "error")
    case ExternalHistoryKind.Available => ("link", "success")
    case ExternalHistoryKind.Deleted => ("trash-alt", "error")
    case ExternalHistoryKind.Restored => ("trash-restore-alt", "success")
    case ExternalHistoryKind.PurgedNow => ("times-circle", "error")
    case ExternalHistoryKind.Returned => ("undo-alt", "success")
    case ExternalHistoryKind.WindowEnded => ("hourglass-end", "error")

  def sentenceOf(listed: HistoryListed, undone: Map[String, LibraryHistoryEntry]): Html = listed match
    case HistoryListed.OfExternalFolder(entry, files) =>
      val why = reasonOf(entry).filter(_ => entry.kind == ExternalHistoryKind.Paused).fold(html"")(words => html" $words")
      html"""External folder ${name(entry.name)}: <span class="external">${changeOf(entry, files)}$why</span>"""
    case HistoryListed.OfLibrary(entry) if entry.action == HistoryAction.ChangeUndone =>
      entry.undoesId.flatMap(undone.get) match
        case None => html"Undid a change"
        case Some(former) =>
          val other = former.actor.filter(account => !entry.actor.exists(_.id == account.id))
          val whose = other.fold(html"Undid")(account => html"Undid a change by ${name(account.name)}:")
          html"$whose “${sentenceOf(former)}”"
    case HistoryListed.OfLibrary(entry) => sentenceOf(entry)

  private def sentenceOf(entry: LibraryHistoryEntry): Html =
    val names = entry.detail.names
    val assets = strong(entry.assets.fold("assets")(Util.counted(_, "asset")))
    val held = entry.assets.filter(_ > 0)

    def one(noun: String, article: String = "a"): Html =
      names.headOption.fold(html"$article $noun")(first => html"$noun ${name(first)}")
    def renamed(noun: String, article: String = "a"): Html = fromTo("Renamed", noun, article)
    def fromTo(verb: String, noun: String, article: String): Html = names match
      case from :: to :: _ => html"$verb $noun ${name(from)} to ${name(to)}"
      case _ => html"$verb ${one(noun, article)}"
    def pair(others: String): Html = names match
      case first :: second :: _ => html"${name(first)} and ${name(second)}"
      case _ => html"$others"
    def among(noun: String, several: String, article: String = "a"): Html = names match
      case Nil | List(_) => one(noun, article)
      case _ => html"$several ${listOf(names)}"
    def file: Html = entry.detail.files match
      case List(only) if entry.assets.contains(1) => name(only)
      case _ => assets
    def asVersion: String = entry.detail.numbers.version.fold("")(number => s", as version $number")
    def version(number: Option[Int]): String = number.fold("a version")(number => s"version $number")

    def outcome: String =
      val numbers = List("kept" -> entry.detail.numbers.kept, "trashed" -> entry.detail.numbers.trashed).collect {
        case (verb, Some(number)) => s"$verb ${Util.count(number)}"
      }
      if numbers.isEmpty then "" else numbers.mkString(": ", ", ", "")

    entry.action match
      case HistoryAction.AssetsMoved => html"Moved $assets to ${one("folder")}"
      case HistoryAction.AssetsTrashed => html"Moved $assets to Trash"
      case HistoryAction.AssetsRestored => html"Restored $assets from Trash"
      case HistoryAction.AssetsPurged => html"Purged $assets"
      case HistoryAction.TrashEmptied => html"Emptied the Trash: purged $assets"
      case HistoryAction.AssetsSorted => html"Moved $assets out of Triage"
      case HistoryAction.AssetsCurated =>
        val frames = strong(entry.assets.fold("frames")(Util.counted(_, "frame")))
        html"Curated $frames$outcome"
      case HistoryAction.AssetsStacked => html"Stacked $assets"
      case HistoryAction.AssetsUnstacked => html"Unstacked $assets"
      case HistoryAction.RemovedFromStack => html"Removed $file from its stack"
      case HistoryAction.PrimaryChosen => html"Made $file the primary of its stack"
      case HistoryAction.DuplicatesAccepted =>
        val sets = entry.detail.numbers.sets.fold(html"")(sets => html"${strong(Util.counted(sets, "set"))} of ")
        html"Resolved ${sets}duplicates$outcome"
      case HistoryAction.DuplicatesDismissed =>
        val sets = entry.detail.numbers.sets.fold("")(sets => s" in ${Util.counted(sets, "set")}")
        html"Marked $assets$sets as not duplicates"

      case HistoryAction.DatesShifted =>
        val shift = entry.detail.numbers.minutes.fold(html"")(minutes => html" by ${strong(shiftOf(minutes))}")
        html"Shifted the Date Taken of $assets$shift"
      case HistoryAction.DatesSet =>
        val set = entry.detail.changes.filter(_.property == HistoryProperty.DateTaken).flatMap(_.to.values).flatMap(_.text)
        html"Set the Date Taken of $assets${set.headOption.fold(html"")(date => html" to ${strong(dateTaken(date))}")}"
      case HistoryAction.FieldsEdited => html"Edited ${among("field", "fields")} on $assets"
      case HistoryAction.FieldValueSet =>
        val (before, now) = fieldValuesOf(entry)
        now.diff(before) match
          case List(value) if now.size > 1 => html"Added ${valueName(value)} to ${one("field")} on $file"
          case List(value) => html"Set ${one("field")} to ${valueName(value)} on $file"
          case _ => html"Set ${one("field")} on $file"
      case HistoryAction.FieldValueRemoved =>
        val (before, now) = fieldValuesOf(entry)
        val removed = before.diff(now) match
          case List(value) => valueName(value)
          case _ => html"a value"
        html"Removed $removed from ${one("field")} on $file"
      case HistoryAction.FieldCleared => html"Cleared ${one("field")} on $file"
      case HistoryAction.EditSaved => html"Edited $file$asVersion"
      case HistoryAction.EditReverted => html"Reverted $file to the original"
      case HistoryAction.VersionUploaded => html"Uploaded ${version(entry.detail.numbers.version)} of $file"
      case HistoryAction.VersionMadeLatest =>
        html"Made ${version(entry.detail.numbers.restoredFrom)} of $file the latest$asVersion"
      case HistoryAction.VersionDeleted => html"Deleted ${version(entry.detail.numbers.version)} of $file"
      case HistoryAction.VersionCommentChanged =>
        html"Changed the comment of ${version(entry.detail.numbers.version)} of $file"

      case HistoryAction.AddedToAlbum => html"Added $assets to ${one("album", "an")}"
      case HistoryAction.RemovedFromAlbum => html"Removed $assets from ${one("album", "an")}"
      case HistoryAction.LocationSet =>
        html"Set the Location of $assets${names.headOption.fold(html"")(to => html" to ${name(to)}")}"
      case HistoryAction.LocationCleared => html"Cleared the Location of $assets"
      case HistoryAction.RemovedFromLocation => html"Removed $assets from ${one("Location")}"
      case HistoryAction.AlbumAdded => html"Added ${one("album", "an")}"
      case HistoryAction.AlbumRenamed => renamed("album", "an")
      case HistoryAction.AlbumDeleted => html"Deleted ${one("album", "an")}${held.fold(html"")(_ => html", which had $assets")}"
      case HistoryAction.LocationAdded => html"Added ${one("Location")}"
      case HistoryAction.LocationRenamed => renamed("Location")
      case HistoryAction.LocationMoved =>
        entry.detail.changes.find(_.property == HistoryProperty.Category) match
          case Some(change) =>
            change.to.values.flatMap(_.text).headOption match
              case Some(category) => html"Moved ${one("Location")} to Category ${name(category)}"
              case None => html"Moved ${one("Location")} out of its Category"
          case None => html"Moved ${one("Location")} to another Category"
      case HistoryAction.LocationDeleted =>
        html"Deleted ${one("Location")}${held.fold(html"")(_ => html", which had $assets")}"
      case HistoryAction.CategoryAdded => html"Added ${one("Category")}"
      case HistoryAction.CategoryRenamed => renamed("Category")
      case HistoryAction.CategoryDeleted => html"Deleted ${one("Category")}"

      case HistoryAction.FolderAdded => html"Added ${among("folder", "folders")}"
      case HistoryAction.FolderRenamed => renamed("folder")
      case HistoryAction.FolderMoved => fromTo("Moved", "folder", "a")
      case HistoryAction.FolderDeleted =>
        html"Deleted ${one("folder")}${held.fold(html"")(_ => html" and moved its $assets to Trash")}"

      case HistoryAction.FaceMoved =>
        names match
          case from :: to :: _ => html"Moved a Face from ${name(from)} to ${name(to)}"
          case _ => html"Moved a Face to another Person"
      case HistoryAction.FaceMatchRemoved => html"Removed a Face from ${one("Person")}"
      case HistoryAction.PersonNamed => renamed("Person")
      case HistoryAction.PeopleMerged =>
        names match
          case from :: into :: _ => html"Merged ${name(from)} into ${name(into)}"
          case _ => html"Merged two people"
      case HistoryAction.PersonHidden => html"Hid ${one("Person")}"
      case HistoryAction.PersonShown => html"Showed ${one("Person")} again"
      case HistoryAction.CoverChosen => html"Changed the cover image of ${one("Person")}"
      case HistoryAction.MarkedAsBadMatch => html"Marked ${one("Person")} as a bad match"
      case HistoryAction.PeopleKeptApart => html"Marked ${pair("two people")} as different people"
      case HistoryAction.PeopleNoLongerKeptApart => html"Removed the “different people” mark from ${pair("two people")}"

      case HistoryAction.CustomFieldAdded => html"Added ${one("Custom field")}"
      case HistoryAction.CustomFieldEdited => editedSetup(entry, "Custom field", one("Custom field"))
      case HistoryAction.CustomFieldDeleted =>
        html"Deleted ${one("Custom field")}${held.fold(html"")(_ => html", which had values on $assets")}"
      case HistoryAction.SettingsChanged => settingsChanged(entry.detail.changes)
      case HistoryAction.LibraryRenamed =>
        names match
          case from :: to :: _ => html"Renamed the Library from ${name(from)} to ${name(to)}"
          case _ => html"Renamed the Library"
      case HistoryAction.FilesTakenOver => html"Took over the Library’s files"
      case HistoryAction.WatchFolderAdded => html"Added ${one("Watch folder")}"
      case HistoryAction.WatchFolderEdited => editedSetup(entry, "Watch folder", one("Watch folder"))
      case HistoryAction.WatchFolderPaused => html"Paused ${one("Watch folder")}"
      case HistoryAction.WatchFolderResumed => html"Resumed ${one("Watch folder")}"
      case HistoryAction.WatchFolderRemoved => html"Removed ${one("Watch folder")}"

      case HistoryAction.Uploaded =>
        html"Uploaded $assets${names.headOption.fold(html"")(from => html" from ${name(from)}")}"
      case HistoryAction.WatchFolderImported => html"Imported $assets from ${one("Watch folder")}"
      case HistoryAction.ExternalFolderImported => html"Imported $assets from ${one("External folder", "an")}"

      case HistoryAction.ChangeUndone => html"Undid a change"

  def changeOf(entry: ExternalHistoryEntry, files: ExternalHistoryCounts): Html =
    val n = files.total.toLong
    def ones(count: Long, one: String, several: String) = if count == 1 then one else several
    entry.kind match
      case ExternalHistoryKind.Removed =>
        html"<strong>Removed ${Util.counted(n, "asset")}</strong> because ${ones(n, "its original file was", "their original files were")} missing."
      case ExternalHistoryKind.RemovedGone =>
        val removed = files.of(None).toLong
        val stayed = if n == removed then "" else s" ${Util.counted(n - removed, "file stayed", "files stayed")} on hold."
        if removed == 0 then html"<strong>No assets were removed.</strong>$stayed"
        else html"<strong>Removed ${Util.counted(removed, "asset that was", "assets that were")} on hold.</strong>$stayed"
      case ExternalHistoryKind.HoldBegun => html"<strong>Removal hold started.</strong>"
      case ExternalHistoryKind.HoldEnded =>
        html"<strong>The Removal hold ended because all missing files were found.</strong>"
      case ExternalHistoryKind.ChangesAccepted => html"<strong>Accepted changes to ${Util.counted(n, "file")}.</strong>"
      case ExternalHistoryKind.PathEdited =>
        html"""<strong>Path changed to <span class="path">${entry.path}</span>.</strong>"""
      case ExternalHistoryKind.PathProven =>
        html"<strong>A scan confirmed that the new path contains all original files.</strong>"
      case ExternalHistoryKind.Paused => html"<strong>Paused.</strong>"
      case ExternalHistoryKind.Resumed => html"<strong>Resumed.</strong>"
      case ExternalHistoryKind.Unavailable => html"<strong>Unavailable.</strong>"
      case ExternalHistoryKind.Available => html"<strong>Available again.</strong>"
      case ExternalHistoryKind.Deleted =>
        entry.assets.filter(_ > 0) match
          case Some(assets) =>
            html"<strong>Deleted the folder and removed ${Util.counted(assets, "asset")} from the Library.</strong>"
          case None => html"<strong>Deleted the folder.</strong> It had no assets."
      case ExternalHistoryKind.Restored =>
        val back = entry.assets.getOrElse(0).toLong
        val restored =
          if back == 0 then html"<strong>Restored the folder with no assets.</strong>"
          else html"<strong>Restored the folder and ${Util.counted(back, "asset")}.</strong>"
        if n == 0 then restored
        else if n == 1 then html"$restored 1 additional asset remained recoverable because another asset had identical content."
        else html"$restored ${Util.count(n)} additional assets remained recoverable because other assets had identical content."
      case ExternalHistoryKind.PurgedNow => html"<strong>Manually purged ${Util.counted(n, "asset")}.</strong>"
      case ExternalHistoryKind.Returned =>
        val back = ExternalReturns.CAME_BACK.toList.map(code => files.of(Some(code)).toLong).sum
        val found =
          Util.counted(n - back, "additional file was found, but its asset", "additional files were found, but their assets")
        val none = if back == n then "" else s" $found could not be recovered."
        if back == 0 then
          html"<strong>Found ${Util.counted(n, "missing file")}. ${ones(n, "No asset was", "No assets were")} recovered.</strong>"
        else
          html"<strong>Found ${Util.counted(back, "missing file")} and recovered ${ones(back, "its asset", "their assets")}.</strong>$none"
      case ExternalHistoryKind.WindowEnded =>
        html"<strong>Purged ${Util.counted(n, "asset")}</strong> at the end of ${ones(n, "its Recovery window", "their Recovery windows")}."

  def linesOf(listed: HistoryListed): List[Line] = listed match
    case HistoryListed.OfExternalFolder(entry, _) =>
      val purges = Set(ExternalHistoryKind.PurgedNow, ExternalHistoryKind.WindowEnded)
      List(Some(Line("Path", html"<bdi>${entry.path}</bdi>")), reasonOf(entry).map(Line("Reason", _))).flatten ++
        Option.when(purges(entry.kind))(Line("Undo", html"The assets were permanently deleted, so this can’t be undone."))
    case HistoryListed.OfLibrary(entry) =>
      val purges = Set(HistoryAction.AssetsPurged, HistoryAction.TrashEmptied)
      entry.detail.changes.map(lineOf(entry, _)) ++ resultOf(entry).map(words => Line("Result", html"$words")) ++
        filesOf(entry) ++
        Option.when(purges(entry.action))(Line("Undo", html"The files were deleted, so this can’t be undone."))

  private def reasonOf(entry: ExternalHistoryEntry): Option[Html] =
    entry.reason.map(includes.html.external_history_reason(_, entry.kind)).filter(_.body.trim.nonEmpty)

  private def resultOf(entry: LibraryHistoryEntry): Option[String] =
    val numbers = entry.detail.numbers
    entry.action match
      case HistoryAction.AssetsRestored =>
        numbers.duplicate.map {
          left =>
            val stayed = Util.counted(
              left,
              "asset stayed in Trash because an identical asset already exists",
              "assets stayed in Trash because identical assets already exist")
            s"$stayed."
        }
      case HistoryAction.ChangeUndone =>
        val undone = entry.assets.map(back => s"Undone for ${Util.counted(back, "asset")}.")
        val left = numbers.left.map(left => s"${Util.count(left)} skipped because of later changes.")
        Option.when(undone.isDefined || left.isDefined)((undone ++ left).mkString(" "))
      case _ =>
        val outcomes =
          List(numbers.duplicate -> "already in the Library", numbers.unsupported -> "unsupported", numbers.failed -> "failed")
        val files = outcomes.collect { case (Some(number), outcome) => s"${Util.count(number)} $outcome" }
        Option.when(files.nonEmpty)(files.mkString("Not imported: ", ", ", ""))

  private def filesOf(entry: LibraryHistoryEntry): Option[Line] =
    val files = entry.detail.files
    Option.when(files.nonEmpty) {
      val total = entry.assets.getOrElse(files.size)
      val more = if total > files.size then html"and ${Util.count(total - files.size)} more" else html""
      val listed = HtmlFormat.fill(files.map(file => html"<li><bdi>$file</bdi></li>"))
      Line(if total == 1 then "Asset" else "Assets", html"""<ul class="files">$listed</ul>$more""")
    }

  private def lineOf(entry: LibraryHistoryEntry, change: HistoryChange): Line =
    val counts = !entry.assets.contains(1) && (change.from.values ++ change.to.values).exists(_.assets.isDefined)
    def words(value: HistoryValue): Html =
      val default = if value.isDefault then " (the Default)" else ""
      val assets = value.assets.filter(_ => counts).fold("")(assets => s": ${Util.counted(assets, "asset")}")
      html"<bdi>${wordOf(change, value.text)}</bdi>$default$assets"
    def pieces(side: HistoryValues): List[Html] =
      side.values.map(words) ++ Option.when(side.omitted > 0)(html"${Util.count(side.omitted)} more")

    val hasNone = change.property match
      case HistoryProperty.Field | HistoryProperty.DateTaken => false
      case HistoryProperty.Folder => entry.action == HistoryAction.WatchFolderEdited
      case _ => true
    def side(values: HistoryValues): HistoryValues =
      if values.values.isEmpty && hasNone then HistoryValues(List(HistoryValue())) else values

    val shown =
      if ADDED_OR_REMOVED(entry.action) then joined(pieces(change.from) ++ pieces(change.to))
      else
        val (from, to) = (pieces(side(change.from)), pieces(side(change.to)))
        if from == to && from.nonEmpty then html"changed"
        else if counts then
          val items = from.map(piece => html"<li>from $piece</li>") ++ to.map(piece => html"<li>to $piece</li>")
          html"""<ul class="values">${HtmlFormat.fill(items)}</ul>"""
        else
          (from, to) match
            case (Nil, Nil) => html"cleared"
            case (_, Nil) if change.property == HistoryProperty.Field => html"removed ${joined(from)}"
            case (Nil, _) => html"to ${joined(to)}"
            case (_, Nil) => html"from ${joined(from)}"
            case _ => html"from ${joined(from)} to ${joined(to)}"
    Line(labelOf(change), shown)

  private def labelOf(change: HistoryChange): String = change.property match
    case HistoryProperty.Name => "Name"
    case HistoryProperty.Folder => "Folder"
    case HistoryProperty.Location => "Location"
    case HistoryProperty.Category => "Category"
    case HistoryProperty.Person => "Person"
    case HistoryProperty.CreatedDate => "Earliest Date Taken"
    case HistoryProperty.DateTaken => "Date Taken"
    case HistoryProperty.Field => change.name.getOrElse("Field")
    case HistoryProperty.EditControl => change.name.fold("Edit")(key => EDIT_CONTROLS.getOrElse(key, key))
    case HistoryProperty.Comment => "Comment"
    case HistoryProperty.Setting => change.name.fold("Setting")(settingLabel)
    case HistoryProperty.FieldType => "Type"
    case HistoryProperty.Color => "Color"
    case HistoryProperty.IsMultiple => "Allows several values"
    case HistoryProperty.HasPresets => "Values from Presets"
    case HistoryProperty.Presets => "Presets"
    case HistoryProperty.Path => "Path"
    case HistoryProperty.DeletesImported => "Delete imported files"

  private def wordOf(change: HistoryChange, value: Option[String]): String =
    def yesOrNo(text: String): String = text match
      case "true" => "Yes"
      case "false" => "No"
      case other => other
    (change.property, value) match
      case (HistoryProperty.Folder, None) => "no folder"
      case (HistoryProperty.Location, None) => "no Location"
      case (HistoryProperty.Category, None) => "no Category"
      case (HistoryProperty.Color, None) => "no color"
      case (HistoryProperty.Presets, None) => "no Presets"
      case (HistoryProperty.EditControl, None) => "none"
      case (HistoryProperty.Comment, None) => "no comment"
      case (_, None) => "not set"
      case (HistoryProperty.CreatedDate | HistoryProperty.DateTaken, Some(text)) => dateTaken(text)
      case (HistoryProperty.FieldType, Some(text)) => CustomFieldType.fromDbValue(text).fold(text)(_.label)
      case (HistoryProperty.Color, Some(text)) => FieldColor.fromDbValue(text).fold(text)(_.toString)
      case (HistoryProperty.IsMultiple | HistoryProperty.HasPresets | HistoryProperty.DeletesImported, Some(text)) =>
        yesOrNo(text)
      case (HistoryProperty.EditControl, Some(text)) => editValue(change.name, text)
      case (HistoryProperty.Setting, Some(text)) =>
        change.name.flatMap(Settings.byName.get).map(_.valueType) match
          case Some(SettingType.Flag) => if text == "true" then "On" else "Off"
          case _ => if text.isEmpty then "empty" else text
      case (_, Some(text)) => text

  private def dateTaken(text: String): String =
    Try(Util.humanReadableDateTaken(LocalDateTime.parse(text), None))
      .orElse(Try(Util.humanReadableDateTaken(LocalDate.parse(text).atStartOfDay, Some(CaptureDateSource.ManualDateOnly))))
      .getOrElse(text)

  private def editValue(control: Option[String], text: String): String = control match
    case Some("rotate") => s"$text°"
    case Some("flipH" | "flipV" | "keepInside") => if text == "true" then "On" else "Off"
    case Some("curve") => if text == "[[0,0],[1,1]]" then "straight" else "adjusted"
    case Some("crop") =>
      def percent(side: ujson.Value): String = s"${SettingType.plain(BigDecimal(side.num) * 100)}%"
      Try(ujson.read(text)).map(crop => s"${percent(crop("w"))} × ${percent(crop("h"))} of the image").getOrElse(text)
    case _ => text

  private def settingsChanged(changes: List[HistoryChange]): Html =
    val keys = changes.flatMap(_.name)
    val areFeatures = keys.forall(key => Settings.byName.get(key).exists(_.group == SettingGroup.Features))
    (changes, keys) match
      case (List(change), List(key)) if areFeatures =>
        val turned = if change.to.values.exists(_.text.contains("true")) then "on" else "off"
        html"Turned $turned the Feature ${name(settingLabel(key))}"
      case (_, List(key)) => html"Changed the Override ${name(settingLabel(key))}"
      case (_, Nil) => html"Changed Settings"
      case _ => html"Changed the ${if areFeatures then "Features" else "Overrides"} ${listOf(keys.map(settingLabel))}"

  private def settingLabel(key: String): String = Settings.byName.get(key).fold(key)(_.label)

  private def editedSetup(entry: LibraryHistoryEntry, noun: String, one: Html): Html =
    (entry.detail.names, entry.detail.changes) match
      case (from :: to :: _, List(_)) => html"Renamed $noun ${name(from)} to ${name(to)}"
      case (from :: to :: _, _) => html"Edited $noun ${name(from)} and renamed it to ${name(to)}"
      case _ => html"Edited $one"

  private def fieldValuesOf(entry: LibraryHistoryEntry): (List[String], List[String]) =
    val change = entry.detail.changes.find(_.property == HistoryProperty.Field)
    def texts(side: HistoryChange => HistoryValues) = change.toList.flatMap(side(_).values).flatMap(_.text)
    (texts(_.from), texts(_.to))

  private def shiftOf(minutes: Long): String =
    val size = minutes.abs
    val amounts = List(size / MINUTES_PER_DAY -> "day", size % MINUTES_PER_DAY / 60 -> "hour", size % 60 -> "minute").filter(
      (amount, _) => amount > 0)
    amounts.map((amount, unit) => Util.counted(amount, unit)).mkString(if minutes < 0 then "−" else "+", ", ", "")

  private def strong(text: String): Html = html"<strong>$text</strong>"

  private def name(text: String): Html = html"<strong><bdi>$text</bdi></strong>"

  private def valueName(text: String): Html = name(Util.shortened(text, MAX_VALUE_CHARACTERS))

  private def listOf(names: List[String]): Html =
    val others = names.size - MAX_NAMES
    joined(names.take(MAX_NAMES).map(name) ++ Option.when(others > 0)(html"${Util.count(others)} more"))

  private def joined(pieces: List[Html]): Html = pieces match
    case Nil => html""
    case List(one) => one
    case _ =>
      val start = pieces.init.tail.foldLeft(pieces.head)((all, piece) => html"$all, $piece")
      html"$start and ${pieces.last}"
