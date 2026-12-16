package altitude.core.routes.web

import java.time.LocalDateTime

import altitude.core.Const
import altitude.core.models.AccountSnapshot
import altitude.core.models.AssetWork
import altitude.core.models.ExternalDeletion
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalHistoryCause
import altitude.core.models.ExternalHistoryCounts
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFate
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFiles
import altitude.core.models.ExternalHistoryFileShown
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.ExternalHistoryShown
import altitude.core.models.ExternalRestore
import altitude.core.models.HoldReason
import altitude.core.models.RecoveryWindow
import altitude.core.models.ToPurgeNow
import altitude.core.models.ToRestore
import altitude.core.models.WindowOpen
import altitude.core.routes.web.partial.ExternalFolderController
import altitude.core.routes.web.partial.ExternalFolderController.PurgeNowAsk
import altitude.core.routes.web.partial.ExternalFolderController.Restored
import altitude.core.service.scan.ExternalReturns
import altitude.core.service.scan.Losses

object ExternalHistorySample:
  /** What was confirmed in the sample last, whose entry its history then has first, at the time it is read */
  enum Done:
    case PurgedNow(ask: PurgeNowAsk)
    case Restored(externalFolderId: String)

/**
 * The External folder history of a Library as the style guide shows it (`StyleGuideController`), read at `now`, as no Library has
 * one: on its first page an entry of every kind, with reasons of the codes that its writers store and one that no case has any
 * more, and earlier entries with more of them; the files of the entries that list any, with every fate between them; and what the
 * confirmations of Purge now and of a Restore show. Two deleted External folders can be restored: the Restore of "Old drive" is
 * refused, as another External folder has its path now, and "Scans 2019" comes back but for 2 assets whose contents other assets
 * have. Its times are counted back from `now`, so that its Recovery windows run, or have ended, whenever it is read.
 *
 * Nothing of it is stored: what was confirmed last (`done`) only puts its entry first, and the files of every entry stay as they
 * were.
 */
final class ExternalHistorySample(now: LocalDateTime, done: Option[ExternalHistorySample.Done] = None):
  import ExternalHistorySample.Done

  private val Kind = ExternalHistoryKind
  private val Fate = ExternalHistoryFate
  private val Cause = ExternalHistoryCause

  // The window as the Settings have it by default
  private val window = RecoveryWindow(30)

  private val ann = AccountSnapshot("styleGuideAnn", "Ann", "ann", "ann@example.com")
  private val bob = AccountSnapshot("styleGuideBob", "Bob", "bob", "bob@example.com")

  private def ago(days: Double): LocalDateTime = now.minusMinutes(math.round(days * 24 * 60))

  /** An External folder of the sample, deleted at `deletedAt` if it is */
  private case class Folder(
      key: String,
      name: String,
      path: String,
      deletedAt: Option[LocalDateTime] = None,
      isPaused: Boolean = false):
    val id: String = s"styleGuide$key"

    def stored: ExternalFolder = ExternalFolder(
      id = Some(id),
      folderId = s"${id}Folder",
      path = path,
      isPaused = isPaused,
      accountId = ann.id,
      isRemoved = deletedAt.isDefined,
      removedAt = deletedAt)

  private val phone = Folder("Phone", "Phone", "/mnt/nas/Phone")
  private val camera = Folder("Camera", "Camera", "/Volumes/Camera")
  private val oldDrive = Folder("OldDrive", "Old drive", "/mnt/old-drive", Some(ago(7)), isPaused = true)
  private val scans = Folder("Scans", "Scans 2019", "/mnt/nas/Scans 2019", Some(ago(12)))
  private val card = Folder("Card", "Card 2025", "/Volumes/CARD", Some(ago(30.2)))
  private val trip = Folder("Trip", "Trip", "/mnt/nas/Trip", Some(ago(65)))
  private val folders = List(phone, camera, oldDrive, scans, card, trip)

  // The two that can be restored, by how many Recoverable assets each has, a remembered file for each
  private val restorable = Map(oldDrive -> 310, scans -> 120)

  // -- Its entries -------------------------------------------------------------------------------------------------------------

  private def why(causes: Product*): Option[ExternalHistoryReason] = ExternalHistoryReason.ofAll(causes.toList)

  // A reason of a code that no case has any more, as where one was renamed since, among the others of a Removal hold
  private def withRetired(reason: ExternalHistoryReason): ExternalHistoryReason =
    reason.params(ExternalHistoryReason.ALSO).arr += ujson.Obj("code" -> "DriveAsleep", "params" -> ujson.Obj("minutes" -> 20))
    reason

  private def entry(
      key: String,
      folder: Folder,
      kind: ExternalHistoryKind,
      daysAgo: Double,
      actor: Option[AccountSnapshot] = None,
      reason: Option[ExternalHistoryReason] = None,
      assets: Option[Int] = None): ExternalHistoryEntry =
    ExternalHistoryEntry(
      Some(s"styleGuideEntry$key"),
      folder.id,
      folder.name,
      folder.path,
      kind,
      actor,
      reason,
      assets,
      Some(ago(daysAgo)))

  // Newest first. The first page, as many as a history shows at first, has an entry of every kind
  private val heldNow = entry(
    "HeldNow",
    phone,
    Kind.HoldBegun,
    0.2,
    reason = why(HoldReason.AtLimit(12), HoldReason.VolumeAway("2024")).map(withRetired))
  private val removedAgain = entry("RemovedAgain", phone, Kind.Removed, 2)
  private val resumed = entry("Resumed", camera, Kind.Resumed, 3, Some(ann))
  private val paused = entry("Paused", camera, Kind.Paused, 3.5, Some(ann))
  private val available = entry("Available", camera, Kind.Available, 4.5)
  private val unavailable =
    entry("Unavailable", camera, Kind.Unavailable, 5, reason = why(Cause.Problem(Const.ExternalFolder.DIRECTORY_EMPTIED)))
  private val purgedOne = entry("PurgedOne", phone, Kind.PurgedNow, 6, Some(ann), Some(ExternalHistoryReason("Assets")))
  private val oldDriveDeleted = entry("OldDriveDeleted", oldDrive, Kind.Deleted, 7, Some(ann), assets = restorable.get(oldDrive))
  private val windowEnded = entry("WindowEnded", phone, Kind.WindowEnded, 9)
  private val returned = entry("Returned", phone, Kind.Returned, 10)
  private val scansDeleted = entry("ScansDeleted", scans, Kind.Deleted, 12, Some(ann), assets = restorable.get(scans))
  private val cameraRestored = entry("CameraRestored", camera, Kind.Restored, 15, Some(ann), assets = Some(198))
  private val cameraDeleted = entry("CameraDeleted", camera, Kind.Deleted, 16, Some(ann), assets = Some(200))
  private val pathProven = entry("PathProven", camera, Kind.PathProven, 17)
  private val pathEdited = entry("PathEdited", camera, Kind.PathEdited, 18, Some(ann), why(Cause.MovedFrom("/Volumes/Untitled")))
  private val removed = entry("Removed", phone, Kind.Removed, 25)
  private val cardDeleted = entry("CardDeleted", card, Kind.Deleted, 30.2, Some(ann), assets = Some(48))
  private val holdEnded = entry("HoldEnded", phone, Kind.HoldEnded, 39)
  private val accepted = entry("Accepted", phone, Kind.ChangesAccepted, 39.8, Some(ann), why(Cause.HoldDecided(false, false)))
  private val removedGone = entry("RemovedGone", phone, Kind.RemovedGone, 40, Some(ann), why(Cause.HoldDecided(false, false)))

  // After "Show more"
  private val heldBefore = entry(
    "HeldBefore",
    phone,
    Kind.HoldBegun,
    40.5,
    reason = why(HoldReason.MostOriginals(3), HoldReason.VolumeOver("2023"), HoldReason.InDoubt))
  private val resumedForOwner = entry("ResumedForOwner", phone, Kind.Resumed, 50, Some(ann))
  private val pausedForDemotion = entry("PausedForDemotion", phone, Kind.Paused, 52, reason = why(Cause.OwnerDemoted(bob)))
  private val resumedOnce = entry("ResumedOnce", phone, Kind.Resumed, 54, Some(ann))
  private val pausedForDeactivation =
    entry("PausedForDeactivation", phone, Kind.Paused, 56, Some(ann), why(Cause.OwnerDeactivated(bob)))
  private val tripPurged = entry("TripPurged", trip, Kind.PurgedNow, 64, Some(ann), Some(ExternalHistoryReason("Deleted")))
  private val tripDeleted = entry("TripDeleted", trip, Kind.Deleted, 65, Some(ann), assets = Some(3))
  private val removedEarlier = entry("RemovedEarlier", phone, Kind.Removed, 72)
  private val purgedEntry = entry(
    "PurgedEntry",
    phone,
    Kind.PurgedNow,
    70,
    Some(ann),
    Some(ExternalHistoryReason("Entry", ujson.Obj("entry_id" -> removedEarlier.persistedId))))
  private val acceptedEarlier =
    entry("AcceptedEarlier", phone, Kind.ChangesAccepted, 79, Some(ann), why(Cause.HoldDecided(true, true)))
  private val heldForPath =
    entry("HeldForPath", phone, Kind.HoldBegun, 80, reason = why(HoldReason.PathUnproven, HoldReason.MayBeMany(1)))
  private val phoneEdited = entry("PhoneEdited", phone, Kind.PathEdited, 81, Some(ann), why(Cause.MovedFrom("/mnt/usb/Phone")))
  private val heldUndecided = entry(
    "HeldUndecided",
    phone,
    Kind.HoldBegun,
    85,
    reason = why(HoldReason.MostFiles(0), HoldReason.MayBeMany(4), HoldReason.Undecided, HoldReason.Unknown))

  /** The entry of what was confirmed last, written as it is read */
  private val doneEntry: Option[ExternalHistoryEntry] = done.map {
    case Done.PurgedNow(ask) =>
      val target = if ask.isDeleted then "Deleted" else if ask.assetId.isDefined then "Assets" else "Entry"
      val params = if target == "Entry" then ujson.Obj("entry_id" -> ask.entryId) else ujson.Obj()
      entry("Done", folderOf(ask.externalFolderId), Kind.PurgedNow, 0, Some(ann), Some(ExternalHistoryReason(target, params)))
    case Done.Restored(id) =>
      entry("Done", folderOf(id), Kind.Restored, 0, Some(ann), assets = Some(restorable(folderOf(id)) - 2))
  }

  private val entries: List[ExternalHistoryEntry] = doneEntry.toList ++ List(
    heldNow,
    removedAgain,
    resumed,
    paused,
    available,
    unavailable,
    purgedOne,
    oldDriveDeleted,
    windowEnded,
    returned,
    scansDeleted,
    cameraRestored,
    cameraDeleted,
    pathProven,
    pathEdited,
    removed,
    cardDeleted,
    holdEnded,
    accepted,
    removedGone,
    heldBefore,
    resumedForOwner,
    pausedForDemotion,
    resumedOnce,
    pausedForDeactivation,
    tripPurged,
    tripDeleted,
    purgedEntry,
    removedEarlier,
    acceptedEarlier,
    heldForPath,
    phoneEdited,
    heldUndecided
  )

  private def folderOf(id: String): Folder =
    folders.find(_.id == id).getOrElse(throw IllegalArgumentException(s"No External folder of the sample: $id"))

  // -- Their files -------------------------------------------------------------------------------------------------------------

  private def assetOf(folder: String, relPath: String): String = s"styleGuideAsset${folder.stripPrefix("styleGuide")}" +
    relPath.filter(_.isLetterOrDigit)

  // The assets that have the contents of those that could not come back
  private def holder(n: Int): String = s"styleGuideHolder$n"

  private def file(
      of: ExternalHistoryEntry,
      relPath: String,
      fate: ExternalHistoryFate,
      reason: Option[ExternalHistoryReason] = None): ExternalHistoryFileShown =
    val assetId = Option.unless(fate == Fate.NoAsset)(assetOf(of.externalFolderId, relPath))
    ExternalHistoryFileShown(
      ExternalHistoryFile(Some(s"${of.persistedId}-$relPath"), of.persistedId, relPath, assetId, reason, of.createdAt),
      fate)

  // Of a Recoverable asset removed at `removedAt`: until when it can come back, or, its window ended, that nothing holds it
  private def recoverableFrom(removedAt: LocalDateTime): ExternalHistoryFate = window.endOf(removedAt) match
    case until if until.isAfter(now) => Fate.Recoverable(until)
    case ended => Fate.HeldOpen(ended, None)

  private def recoverableSince(removedDaysAgo: Double): ExternalHistoryFate = recoverableFrom(ago(removedDaysAgo))

  private def missed(daysAgo: Double): Option[ExternalHistoryReason] = why(Cause.Missed(ago(daysAgo + 0.1)))

  private def kept(why: Losses.Kept): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(why))

  private def notBack(why: ExternalReturns.Why): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(why))

  private def cameBack(code: String): Option[ExternalHistoryReason] = Some(ExternalHistoryReason(code))

  // What the deleted External folders remember of their files, a remembered original for each asset
  private def rememberedBy(folder: Folder): List[String] = folder match
    case `oldDrive` => (1 to restorable(oldDrive)).toList.map(n => f"DCIM/100CANON/IMG_$n%04d.JPG")
    case `scans` => (1 to restorable(scans)).toList.map(n => f"${1998 + n / 50}/Scan $n%04d.tif")
    case _ => Nil

  // Of "Scans 2019", the files of those whose contents other assets have, each with the one that has it: they stay Recoverable
  // assets as it is restored
  private val taken = List("1998/Scan 0007.tif" -> holder(6), "1999/Scan 0063.tif" -> holder(7))

  private def takenBy(path: String, holderId: String): ExternalReturns.Why =
    ExternalReturns.Why.ContentTaken(assetOf(scans.id, path), holderId, isNewContent = false)

  // The files that the entries list, but what was confirmed last, as they were before it
  private val listed: Map[ExternalHistoryEntry, List[ExternalHistoryFileShown]] =
    val Returned = ExternalReturns.Why
    Map(
      removedAgain -> List(
        file(removedAgain, "2023/IMG_0101.jpg", recoverableSince(2), missed(2)),
        file(removedAgain, "2023/IMG_0108.jpg", recoverableSince(2), missed(2))),
      purgedOne -> List(file(purgedOne, "2023/IMG_0104.jpg", Fate.Purged)),
      windowEnded -> List(
        file(windowEnded, "2023/IMG_0105.jpg", Fate.Purged),
        file(windowEnded, "2023/IMG_0106.jpg", Fate.Purged)),
      returned -> List(
        file(returned, "2023/IMG_0101.jpg", Fate.Removed(removedAgain), cameBack("ByContent")),
        file(returned, "2023/IMG_0111.jpg", Fate.InLibrary, cameBack("ByPicture")),
        file(
          returned,
          "2023/IMG_0112.jpg",
          Fate.NoAsset,
          notBack(Returned.Several(List("styleGuideAssetA", "styleGuideAssetB")))),
        file(
          returned,
          "2023/IMG_0113.jpg",
          recoverableSince(25),
          notBack(Returned.ContentTaken(assetOf(phone.id, "2023/IMG_0113.jpg"), holder(1), isNewContent = false))
        ),
        file(
          returned,
          "2023/IMG_0114.jpg",
          recoverableSince(25),
          notBack(Returned.ContentTaken(assetOf(phone.id, "2023/IMG_0114.jpg"), holder(2), isNewContent = true))),
        file(
          returned,
          "2023/IMG_0115.jpg",
          recoverableSince(25),
          notBack(Returned.ImportedMeanwhile(assetOf(phone.id, "2023/IMG_0115.jpg"), Some(holder(3))))),
        file(
          returned,
          "2023/IMG_0116.jpg",
          Fate.Purged,
          notBack(Returned.NoLongerRecoverable(assetOf(phone.id, "2023/IMG_0116.jpg")))),
        file(
          returned,
          "2023/IMG_0117.jpg",
          recoverableSince(25),
          notBack(Returned.ImportedMeanwhile(assetOf(phone.id, "2023/IMG_0117.jpg"), None)))
      ),
      cameraRestored -> List(
        file(
          cameraRestored,
          "DCIM/IMG_2201.JPG",
          recoverableSince(16),
          notBack(Returned.ContentTaken(assetOf(camera.id, "DCIM/IMG_2201.JPG"), holder(4), isNewContent = false))
        ),
        file(
          cameraRestored,
          "DCIM/IMG_2202.JPG",
          recoverableSince(16),
          notBack(Returned.ContentTaken(assetOf(camera.id, "DCIM/IMG_2202.JPG"), holder(5), isNewContent = false))
        )
      ),
      removed -> List("2023/IMG_0113.jpg", "2023/IMG_0114.jpg", "2023/IMG_0115.jpg", "2023/IMG_0117.jpg")
        .map(path => file(removed, path, recoverableSince(25), missed(25))),
      accepted -> List(file(accepted, "2023/IMG_0140.jpg", Fate.InLibrary), file(accepted, "2023/IMG_0141.jpg", Fate.InLibrary)),
      // Every fate between them: those it removed, and those that stayed on hold with why
      removedGone -> List(
        file(removedGone, "2023/IMG_0101.jpg", Fate.CameBack(returned)),
        file(removedGone, "2023/IMG_0102.jpg", Fate.HeldOpen(window.endOf(ago(40)), Some(WindowOpen.VolumeAway))),
        file(removedGone, "2023/IMG_0103.jpg", recoverableSince(40)),
        file(removedGone, "2023/IMG_0104.jpg", Fate.PurgedNow(purgedOne)),
        file(removedGone, "2023/IMG_0105.jpg", Fate.WindowEnded(windowEnded)),
        file(removedGone, "2023/IMG_0106.jpg", Fate.WindowEnded(windowEnded)),
        file(removedGone, "2023/IMG_0107 (1).jpg", Fate.InLibrary, kept(Losses.Kept.Found("2023/IMG_0107.jpg"))),
        file(removedGone, "2023/IMG_0108.jpg", Fate.Removed(removedAgain), kept(Losses.Kept.Unread("2023/IMG_0108 copy.jpg"))),
        file(removedGone, "2023/IMG_0109.jpg", Fate.InLibrary, kept(Losses.Kept.Untold)),
        file(removedGone, "2023/Notes.txt", Fate.NoAsset),
        file(removedGone, "2023/Private/IMG_0130.jpg", Fate.InLibrary, kept(Losses.Kept.Closed("2023/Private")))
      ),
      tripPurged -> List("IMG_3001.JPG", "IMG_3002.JPG", "IMG_3003.JPG").map(path => file(tripPurged, path, Fate.Purged)),
      purgedEntry -> List("2022/IMG_0901.jpg", "2022/IMG_0902.jpg").map(path => file(purgedEntry, path, Fate.Purged)),
      removedEarlier -> List("2022/IMG_0901.jpg", "2022/IMG_0902.jpg")
        .map(path => file(removedEarlier, path, Fate.PurgedNow(purgedEntry), missed(72))),
      acceptedEarlier -> List(file(acceptedEarlier, "2022/IMG_0800.jpg", Fate.InLibrary))
    )

  // The files of what was confirmed last: the assets that Purge now took, as they were before it, or those that stay Recoverable
  // assets after the Restore
  private lazy val doneFiles: List[ExternalHistoryFileShown] = doneEntry.toList.flatMap {
    by =>
      done.toList.flatMap {
        case Done.PurgedNow(ask) =>
          ExternalHistorySample(now).purgedBy(ask).map(one => file(by, one.file.relPath, Fate.Purged))
        case Done.Restored(_) =>
          taken.map((path, holderId) => file(by, path, recoverableSince(12), notBack(takenBy(path, holderId))))
      }
  }

  /** The deletion that an entry of one stands for, while it does: within its window, ended, or purged now */
  private def deletionOf(entry: ExternalHistoryEntry): Option[ExternalDeletion] =
    val folder = folderOf(entry.externalFolderId)
    val isPurged = done.exists {
      case Done.PurgedNow(ask) => ask.isDeleted && ask.externalFolderId == folder.id
      case _ => false
    }
    val isRestored = done.contains(Done.Restored(folder.id))
    Option
      .when(entry.kind == Kind.Deleted && folder.deletedAt.contains(entry.createdAt.get) && !isRestored)(folder.deletedAt.get)
      .map(at => ExternalDeletion(window.endOf(at), isPurged = isPurged || folder == trip))

  /** The files of an entry: its own, or for a deletion that stands within its window, what the deleted External folder remembers */
  private def filesOf(entry: ExternalHistoryEntry): List[ExternalHistoryFileShown] =
    if doneEntry.contains(entry) then doneFiles.sortBy(_.file.relPath)
    else if entry.kind != Kind.Deleted then listed.getOrElse(entry, Nil).sortBy(_.file.relPath)
    else
      val folder = folderOf(entry.externalFolderId)
      deletionOf(entry).filter(_.isOpen(now)).toList.flatMap {
        _ =>
          folder.deletedAt.toList.flatMap(at => rememberedBy(folder).sorted.map(path => file(entry, path, recoverableFrom(at))))
      }

  private def countsOf(entry: ExternalHistoryEntry): ExternalHistoryCounts =
    val own = if entry.kind == Kind.Deleted then Nil else filesOf(entry)
    ExternalHistoryCounts(own.groupBy(_.file.reason.map(_.code)).view.mapValues(_.size).toMap)

  // -- What its routes answer --------------------------------------------------------------------------------------------------

  /** Its newest `shown` entries, as the history reads them */
  def page(shown: Int): ExternalHistoryPage =
    val read = entries.take(shown)
    ExternalHistoryPage(read.map(entry => ExternalHistoryShown(entry, countsOf(entry), deletionOf(entry))), entries.size > shown)

  /** A page of the files of the entry, from the first or from the one after `after`; none for an entry it does not have */
  def files(entryId: String, after: Option[ExternalHistoryFiles.After]): Option[ExternalHistoryFiles] =
    entries.find(_.id.contains(entryId)).map {
      entry =>
        val all = filesOf(entry)
        val from = after.fold(all)(last => all.dropWhile(!_.file.id.contains(last.fileId)).drop(1))
        val page = from.take(Const.ExternalHistory.FILES_PAGE)
        val next =
          Option.when(from.size > page.size)(ExternalHistoryFiles.After(page.last.file.relPath, page.last.file.persistedId))
        ExternalHistoryFiles(entry, page, next)
    }

  /** The Recoverable assets that Purge now is asked of, each by its file: the deleted External folder's, an entry's, or a file's */
  private def purgedBy(ask: PurgeNowAsk): List[ExternalHistoryFileShown] =
    entries.find(_.id.contains(ask.entryId)).toList.flatMap(filesOf).filter {
      one => one.fate.isRecoverable && ask.assetId.forall(one.file.assetId.contains)
    }

  /**
   * What the confirmation of Purge now shows of what it is asked of: the External folder, its name, and what people made of the
   * assets, until when they can come back; none where there is nothing for it
   */
  def toPurgeNow(ask: PurgeNowAsk): Option[(ExternalFolder, String, ToPurgeNow)] =
    val purged = purgedBy(ask)
    val until = purged.map(_.fate).collect {
      case Fate.Recoverable(until) => until
      case Fate.HeldOpen(ended, _) => ended
    }
    val n = purged.size
    val work = if n == 1 then AssetWork(1, 1, 1, 0, 1) else AssetWork(n, (n + 6) / 7, (n + 2) / 3, n / 100, n.min(3))
    val folder = folderOf(ask.externalFolderId)
    Option.when(n > 0)((folder.stored, folder.name, ToPurgeNow(work, until.maxOption, bound = "styleGuide")))

  /** What the confirmation of a Restore of the deleted External folder shows, while it can be restored */
  def toRestore(externalFolderId: String): Option[ToRestore] =
    restorable.collectFirst {
      case (folder, assets) if folder.id == externalFolderId =>
        ToRestore(folder.stored, folder.name, assets, folder.deletedAt.map(window.endOf), folder.isPaused, refusal = None)
    }

  /**
   * What its Restore comes to: the refusal of "Old drive", which another External folder holds the path of now, as the real one
   * words it, or what came of the Restore of "Scans 2019"
   */
  def restore(externalFolderId: String): Option[Either[List[String], Restored]] =
    toRestore(externalFolderId).map {
      shown =>
        if shown.externalFolder.id.contains(oldDrive.id) then
          Left(List(Const.Msg.Err.EXTERNAL_PATH_SAME.format("Archive", ""), ExternalFolderController.FREE_THE_PATH_FIRST))
        else
          val stayed = taken.map((path, holderId) => (assetOf(scans.id, path), holderId, path))
          val back = rememberedBy(scans).map(assetOf(scans.id, _)).toSet -- stayed.map(_._1)
          val outcome = ExternalRestore(
            back,
            stayed.map((assetId, holderId, _) => assetId -> holderId).toMap,
            stayed.map((assetId, _, path) => assetId -> path).toMap)
          Right(Restored(shown.name, outcome, shown.isPaused))
    }
