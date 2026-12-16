package altitude.core.models

import java.time.LocalDateTime

import altitude.core.Const

/**
 * An External folder (`CONTEXT.md`): the directory on the server (`path`, absolute) that its top folder, `folderId`, shows as it
 * is. The top folder has its name. `accountId`, the Admin who added or last edited it, owns the assets its scans add. `isPaused`
 * is an Admin's pause, or a forced one when the owner was deactivated or is no Admin any more, which `statusReason` then says;
 * otherwise `statusReason` is why the last scan found the directory unavailable. `scanNote` is what the last scan that walked the
 * directory went past in it: directories it could not read and files it skipped, which leave it available.
 *
 * It is on a Removal hold (`CONTEXT.md`) while it has a `heldUpTo`: the files that were gone by then are held
 * ([[ExternalFile.goneAt]]).
 *
 * `isPathUnproven` is from an edit of the path until a scan has found every original in the directory it leads to, or an Admin
 * has decided on what is missing there: the path may be wrong meanwhile, so nothing is removed unasked, nor refreshed.
 * `isRemoved` is from its removal until its row goes too, or an Admin restores it: nobody is told of it, and nothing is done with
 * it but to finish that. `removedAt` is when it was removed, from which its Recovery window is counted ([[RecoveryWindow]]): its
 * row goes once that has ended and its Recoverable assets are purged. `isPurged` is from an Admin's Purge now of one that was
 * removed: its Recoverable assets are purged, and its row goes once they are, before its Recovery window ends.
 */
case class ExternalFolder(
    id: Option[String] = None,
    folderId: String,
    path: String,
    isPathUnproven: Boolean = false,
    isPaused: Boolean = false,
    accountId: String,
    statusReason: Option[String] = None,
    lastScanAt: Option[LocalDateTime] = None,
    scanNote: Option[String] = None,
    heldUpTo: Option[LocalDateTime] = None,
    isRemoved: Boolean = false,
    removedAt: Option[LocalDateTime] = None,
    isPurged: Boolean = false,
    createdAt: Option[LocalDateTime] = None,
    updatedAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedDirectory:

  /** Whether the last scan found that its directory cannot be read: while it is paused, the status reason is the pause's */
  def isUnavailable: Boolean = !isPaused && statusReason.isDefined

  /** Whether its Removal hold, if it is on one, holds the file */
  def holds(file: ExternalFile): Boolean = heldUpTo.zip(file.goneAt).exists((upTo, goneAt) => !goneAt.isAfter(upTo))

/**
 * Which originals of some External assets cannot be read, as far as the scans know: those of the assets `gone`, whose own files
 * are gone, and those of every asset of the External folders `unavailable`
 */
case class UnreadableOriginals(gone: Set[String] = Set.empty, unavailable: Set[String] = Set.empty):
  def isGone(asset: Asset): Boolean = gone.contains(asset.persistedId)

  /** Whether the directory that has the asset's original cannot be read as a whole */
  def isFolderUnavailable(asset: Asset): Boolean = asset.externalFolderId.exists(unavailable.contains)

  def has(asset: Asset): Boolean = isGone(asset) || isFolderUnavailable(asset)

/** What an Admin enters to add or edit an External folder: the name is its top folder's */
case class ExternalFolderSpec(name: String, path: String)

/** What an External folder's memory holds of a file. Persist `dbValue`, never the enum name. */
enum ExternalFileState(val dbValue: String):
  /** Not read yet, or changed since: read once a scan finds the size and modified time a scan found a rest period before */
  case Seen extends ExternalFileState("seen")

  /** An asset's original */
  case Indexed extends ExternalFileState("indexed")

  /** An asset's original whose size or modified time is another than was read: to be read again */
  case Changed extends ExternalFileState("changed")

  /** Its content is another asset's, already in the Library: read again once no asset out of the Trash has that content */
  case Duplicate extends ExternalFileState("duplicate")

  /** Of an unsupported type, or an image or video that cannot be decoded: not read again until the file changes */
  case Final extends ExternalFileState("final")

  /** Failed, with attempts left: read again by a later scan */
  case Retry extends ExternalFileState("retry")

  /** Out of attempts: left alone until the file changes or an Admin retries the failed files */
  case Parked extends ExternalFileState("parked")

  /** An asset's original that a scan no longer finds, kept under a Removal hold (`CONTEXT.md`) */
  case Gone extends ExternalFileState("gone")

object ExternalFileState:
  def fromDbValue(value: String): ExternalFileState =
    values.find(_.dbValue == value).getOrElse(throw IllegalArgumentException(s"Unknown External folder file state: $value"))

/**
 * An External folder's memory of one file of its directory. `relPath` is "/"-separated; `modifiedAt` is epoch milliseconds as the
 * last scan saw it, and `foundAt` when a scan first found it so; `checksum` is of the file as it was last read, none until it has
 * been. `assetId` is the asset it is the original of.
 *
 * `goneAt` is when a scan first found it gone, none while it is there, and `maybeSeenAt` when one last found that it may have
 * been there until then: another file changed or went which may have been this one, a directory that may have had it was opened,
 * or the scans had a gap before that one ([[missedSince]]). `volume` is the directory that a volume is mounted on which has the
 * file, by its path below the External folder's, none for the directory's own volume.
 *
 * An asset's original keeps the checksum of the content that its asset was made from, and the volume it had that on. `changedAt`
 * is when a scan first found it other than that, however often it changed since. `newChecksum` is of what one that changed has
 * now, once it has been read, and `isSamePicture` whether that is the picture its asset was made from, with other metadata alone.
 * `acceptedChecksum` is of a content that it is to be taken as it is with ([[isTold]]). `refreshBeganAt` is when a refresh of the
 * asset began to write, none once it is done: what the store has of the asset may be of the new content until then. `createdAt`
 * is when a scan first found the file, at its path or, for an original that moved, where it was first.
 */
case class ExternalFile(
    id: Option[String] = None,
    externalFolderId: String,
    relPath: String,
    sizeBytes: Long,
    modifiedAt: Long,
    foundAt: Option[LocalDateTime] = None,
    goneAt: Option[LocalDateTime] = None,
    maybeSeenAt: Option[LocalDateTime] = None,
    changedAt: Option[LocalDateTime] = None,
    volume: Option[String] = None,
    checksum: Option[String] = None,
    newChecksum: Option[String] = None,
    isSamePicture: Option[Boolean] = None,
    acceptedChecksum: Option[String] = None,
    refreshBeganAt: Option[LocalDateTime] = None,
    state: ExternalFileState = ExternalFileState.Seen,
    attempts: Int = 0,
    assetId: Option[String] = None,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel
  with ScannedFile:

  override def directoryId: String = externalFolderId

  def isOriginal: Boolean = assetId.isDefined

  /** The checksum of what the file has at its path, where that has been read; of one that changed, of what it has now */
  def content: Option[String] = if state == ExternalFileState.Changed then newChecksum else checksum

  /** An asset's original that is there and has another content, as it was read. Not one whose refresh was cut off and that is back */
  def isRewritten: Boolean = isOriginal && goneAt.isEmpty && content.exists(!checksum.contains(_))

  /**
   * An asset's original that changed and is not read again until it changes: it is no image and no video any more, or failed
   * `Const.ExternalFolder.MAX_ATTEMPTS` times. Its asset stays as it was.
   */
  def isGivenUp: Boolean = state == ExternalFileState.Changed && attempts >= Const.ExternalFolder.MAX_ATTEMPTS

  /**
   * Whether an original that changed is to be taken as it is, with no question to an Admin any more: it is the same picture
   * still, or what it has now was accepted. An Admin accepts what they were shown of a Removal hold, and a scan what is another
   * asset's content, where the file is no part of a hold: this asset cannot have it too, and stays as it was.
   */
  def isTold: Boolean = isSamePicture.contains(true) || isAccepted

  /** Whether what an original that changed has now was accepted, by an Admin or a scan ([[isTold]]) */
  def isAccepted: Boolean = newChecksum.exists(acceptedChecksum.contains)

  /**
   * Whether an original is there with another picture and an Admin may have to be asked of it. One that was given up is no
   * question to anybody, as nothing is done with it.
   */
  def isInQuestion: Boolean = isRewritten && !isTold && !isGivenUp

  /**
   * Whether an Admin may still have to decide on the file where the path is not proven: it is gone, or is an original that
   * changed and is not told of, or not read yet
   */
  def isUndecided: Boolean = goneAt.isDefined || state == ExternalFileState.Changed && !isTold && !isGivenUp

  /** When the content that the file is remembered with was lost: the file was found changed, or gone */
  def lostAt: Option[LocalDateTime] = changedAt.orElse(goneAt)

  /** From when on the scans have missed the file wherever it may have been, with no gap in them, for one that is gone */
  def missedSince: Option[LocalDateTime] = goneAt.map(gone => maybeSeenAt.filter(_.isAfter(gone)).getOrElse(gone))

  /** Whether a scan has stamped it later than `now`, as it has where the clock was set back since */
  def isOfLater(now: LocalDateTime): Boolean = List(foundAt, goneAt, maybeSeenAt, changedAt).flatten.exists(_.isAfter(now))

/**
 * What an External folder is doing, as everyone who sees the Library is told; its reason is an Admin's to see
 * (`ExternalFolder.statusReason`). `jsonValue` names it in the folder tree's JSON and is the class of its status chip, and
 * `label` is what the chip says.
 */
enum ExternalFolderStatus(val jsonValue: String, val label: String):
  case Available extends ExternalFolderStatus("available", "Available")

  /** Available, with a scan of it under way */
  case Scanning extends ExternalFolderStatus("scanning", "Scanning now")
  case Paused extends ExternalFolderStatus("paused", "Paused")

  /** Its directory cannot be read (`CONTEXT.md`) */
  case Unavailable extends ExternalFolderStatus("unavailable", "Unavailable")

  /** On a Removal hold (`CONTEXT.md`) */
  case OnHold extends ExternalFolderStatus("on_hold", "On hold")

/**
 * What an External folder's Removal hold holds, as an Admin is shown it before they decide. `assets` is how many assets have
 * their file gone, `otherFiles` how many more files are gone that are no asset's, and `changed` how many originals are there with
 * another picture. `copies` of those cannot be given to their assets, as their content is another asset's or will be that of
 * another one of them: where the changes are accepted the other assets are refreshed, and these stay as they were. `firstGone`
 * and `firstChanged` are the first of the files of either kind, by their paths. `bound` stands for what the Admin decides on, and
 * holds what they then ask for to what they were shown (`ExternalFolderService.removeGone`).
 */
case class RemovalHold(
    assets: Int,
    otherFiles: Int,
    changed: Int,
    copies: Int,
    firstGone: List[String],
    firstChanged: List[String],
    bound: String)

/**
 * Why the scans ask an Admin about the files of a Removal hold and remove nothing unasked. Several may be so at once, but of the
 * first three, by which too many are lost at once, only the first that holds is told. Each of these counts the files that are
 * gone and those with another picture, and with any gone also what the scans removed unasked within the last day
 * (`removedLately`).
 */
enum HoldReason:
  /** As many files are lost as the scans never remove unasked; `removedLately` counts files */
  case AtLimit(removedLately: Int)

  /** More than half of the files there were are lost; `removedLately` counts files */
  case MostFiles(removedLately: Int)

  /** More than half of the files that assets were made from are lost, though not of all the files; `removedLately` counts assets */
  case MostOriginals(removedLately: Int)

  /** An edit led to the directory, and no scan has found all that is remembered there (`ExternalFolder.isPathUnproven`) */
  case PathUnproven

  /**
   * The files were on a volume mounted at `directory`, by its path below the External folder's, and it may be away: none is
   * mounted there now, or nothing is left of what was on it along with them
   */
  case VolumeAway(directory: String)

  /** Another volume is mounted at `directory` than when the files were found, above them: they may be there below it */
  case VolumeOver(directory: String)

  /** A file there may be one that is gone, or a directory that may have it cannot be looked into, and none of the above */
  case InDoubt

  /**
   * None of the above, and `others` more files are gone or changed of which the scans cannot tell yet what became of them. Too
   * many would be lost at once with those
   */
  case MayBeMany(others: Int)

  /**
   * None of these any more, as where the rest of the hold was decided on or is back. The scans would not ask by now, but what is
   * on hold stays so until an Admin decides on it
   */
  case Undecided

  /** None that is known, as no scan has looked since the server started, or since a part of the hold was decided on */
  case Unknown

/**
 * A Removal hold with what an Admin has to know before they decide: the `reasons` of it, `limit` files being what the scans never
 * remove unasked, and what people have made of the assets whose files are gone (`goneWork`) and of those that are made anew from
 * files that have another picture (`changedWork`), which a copy's is not
 */
case class HoldInDetail(hold: RemovalHold, reasons: List[HoldReason], limit: Int, goneWork: AssetWork, changedWork: AssetWork)

/**
 * What people have made of some assets in the Library, which goes with them as they leave it and comes back only with them, as
 * nothing else brings it back. `assets` is how many assets they are. Of them `inAlbums` are in an album, `atLocations` at a
 * Location, and `edited` have an Edit. `people` is how many named people have a Face on one of them. Metadata values are not
 * counted: no page takes any yet.
 */
case class AssetWork(assets: Int, inAlbums: Int, atLocations: Int, edited: Int, people: Int):
  def isNone: Boolean = inAlbums + atLocations + edited + people == 0

/**
 * How many files an External folder remembers in each state. One that is gone counts as [[ExternalFileState.Gone]] whatever it
 * was, and an original that was given up (`ExternalFile.isGivenUp`) as [[ExternalFileState.Parked]].
 */
case class ExternalFileCounts(byState: Map[ExternalFileState, Int]):
  private def of(states: ExternalFileState*): Int = states.map(byState.getOrElse(_, 0)).sum

  /** Originals as their assets were made from them */
  def indexed: Int = of(ExternalFileState.Indexed)

  /** Originals that were rewritten, whose assets are not refreshed yet */
  def changed: Int = of(ExternalFileState.Changed)

  /** New files that no scan has read yet */
  def unread: Int = of(ExternalFileState.Seen)
  def inLibrary: Int = of(ExternalFileState.Duplicate)
  def unsupported: Int = of(ExternalFileState.Final)
  def failed: Int = of(ExternalFileState.Retry, ExternalFileState.Parked)
  def gone: Int = of(ExternalFileState.Gone)

/** Why an External folder's directory, or some of it, is not watched for changes though it was to be: its scans alone find them */
enum WatchProblem:
  /** The system lets the server watch no more directories, or have no more watches */
  case AtLimit

  /** So it is, and some directories in it are not watched for that. The others are */
  case PartlyAtLimit

  /** Some directories in it cannot be watched for anything else, which the log says. The others are watched */
  case Partly

  /** It takes long to have its directories watched, which may come to an end yet */
  case Slow

  /** Anything else, which the log says */
  case Other

/**
 * An External folder as the dialog of it shows it to an Admin. `unreadable` are the directories below its own that the last scan
 * could not look into whole, by their paths there. `hold` is there while it is on a Removal hold, and `watchProblem` while its
 * directory was to be watched and is not, or not all of it. `window` is the Recovery window as the Settings have it, for which an
 * asset that is removed now can come back.
 */
case class ExternalFolderOverview(
    externalFolder: ExternalFolder,
    name: String,
    status: ExternalFolderStatus,
    owner: String,
    files: ExternalFileCounts,
    unreadable: List[String],
    hold: Option[HoldInDetail],
    window: RecoveryWindow,
    watchProblem: Option[WatchProblem] = None)

/**
 * What came of an Admin's removal of what a Removal hold holds: how many assets were `removed`, and how many of the files stay on
 * hold (`kept`), as it cannot be told that each is gone. `firstKept` are the first of those, by their paths, each with why.
 */
case class RemovedGone(removed: Int, kept: Int, firstKept: List[KeptFile])

/**
 * What came of an Admin's Restore of a deleted External folder (`ExternalFolderService.restore`): the IDs of the assets that came
 * back with it (`restored`), and of those that stay Recoverable assets as another asset of the Library has their contents now,
 * each with the ID of that one (`contentTaken`) and with the path of its file under the directory (`relPaths`). Each of those
 * comes back once its content is free and a scan reads its file again.
 */
case class ExternalRestore(restored: Set[String], contentTaken: Map[String, String], relPaths: Map[String, String] = Map.empty)

/**
 * What a Restore of an External folder would bring back, as its confirmation shows it before an Admin confirms
 * (`ExternalFolderService.toRestore`): the External folder as it is stored, its top folder's `name`, how many `assets` come back
 * with it (its Recoverable assets whose files it remembers), `until` when it can be restored (the end of its Recovery window,
 * none for one that is not deleted), and whether it comes back paused (`isPaused`), as no scan follows then. `refusal` is why a
 * Restore would be refused now, where it would be by what is read here: whether another holds its path or its name only the
 * Restore asks.
 */
case class ToRestore(
    externalFolder: ExternalFolder,
    name: String,
    assets: Int,
    until: Option[LocalDateTime],
    isPaused: Boolean,
    refusal: Option[String])

case class KeptFile(relPath: String, reason: String)

/**
 * What the scans removed of an External folder with no Admin asked, within the last day: `assets` is how many assets, `files` how
 * many files, those of the assets among them, and `lostSince` when the first of them was lost, none for nothing
 */
case class Removals(assets: Int = 0, files: Int = 0, lostSince: Option[LocalDateTime] = None)

/**
 * A directory below an External folder's that a scan could not look into whole, by its path there. `look` changes as something
 * comes into it (`DirectoryWalk.Walked.closed`), and `foundAt` is when a scan first found it closed with that look.
 */
case class ClosedDirectory(relPath: String, look: Long, foundAt: LocalDateTime):
  /** Whether a file that is gone may be in it: a scan found it closed, or changed, no sooner than the file was lost */
  def mayHave(file: ExternalFile): Boolean = file.goneAt.isDefined && file.lostAt.exists(!foundAt.isBefore(_))

object ClosedDirectory:
  /**
   * Which files that are gone may be in one of the directories, where `gone` are all that are. One may be there by another file
   * too, which had the content of it and went there first, as a copy of it or as an original that it was copied over
   */
  def mayHave(directories: Iterable[ClosedDirectory], gone: Iterable[ExternalFile]): ExternalFile => Boolean =
    // Whatever any of them may have, the one that was found last may
    directories.maxByOption(_.foundAt) match
      case None => _ => false
      case Some(last) =>
        val contents = gone.filter(last.mayHave).flatMap(_.content).toSet
        file => last.mayHave(file) || file.checksum.exists(contents.contains)

  /** Those that a walk found closed, by their paths with the look of each, where `known` are the ones remembered */
  def foundBy(closed: Map[String, Long], known: List[ClosedDirectory], now: LocalDateTime): List[ClosedDirectory] =
    val before = known.map(directory => (directory.relPath, directory.look) -> directory).toMap
    closed.toList.map((relPath, look) => before.getOrElse((relPath, look), ClosedDirectory(relPath, look, now)))

/**
 * The Recovery window (`external_folder.recovery_days`) as the Setting is now, which every Recoverable asset has: counted from
 * its removal (`asset.recycled_at`), in UTC, so a change of the Setting moves the end of each one, also of one removed before it.
 * Once a window has ended by the clock, its asset is purged where nothing holds it up ([[WindowOpen]]); Purge now ends it sooner.
 * A deleted External folder has one too, counted from its deletion (`ExternalFolder.removedAt`), before whose end its row stays.
 */
case class RecoveryWindow(days: Int):
  /** When the window of an asset removed at `removedAt` ends */
  def endOf(removedAt: LocalDateTime): LocalDateTime = removedAt.plusDays(days)

  /** The latest removal whose window has ended by `now`: so have those of every one before it */
  def latestEnded(now: LocalDateTime): LocalDateTime = now.minusDays(days)

object RecoveryWindow:
  /** The window as the Settings have it, read once for an operation */
  def of(settings: Settings): RecoveryWindow = RecoveryWindow(settings.externalFolderRecoveryDays)

/**
 * Why a Recoverable asset whose Recovery window has ended is not purged yet: its file may still be in the directory unseen. The
 * first four are of its External folder, the others of the asset, asked in this order. Each ends by itself or by what an Admin
 * does, and Purge now purges the asset whatever holds it up.
 */
enum WindowOpen:
  /** The External folder is paused, so no scan looks: a resume ends it */
  case Paused

  /** The directory is unavailable, as one with no entry at all is while an asset of it is recoverable: its drive may be away */
  case Unavailable

  /** The External folder is on a Removal hold, which an Admin's decision or the files that come back end */
  case OnHold

  /** An edit led to a path that is not proven yet, which an Admin's decision or a scan that finds every original there ends */
  case PathUnproven

  /** No scan has walked the directory since the window ended: the next one ends it */
  case NotWalkedSince

  /** The volume that had the file is not mounted where it was, has none of the files it had, or is below another one now */
  case VolumeAway

  /** A directory that may have the file cannot be looked into */
  case InClosedDirectory

  /**
   * A file there that the next scans read again may bring the asset back: one with the content that the asset was made from, or
   * one with its file name, which may have its picture, while no other asset has that content nor the file's. One whose import is
   * to come or failed with attempts left, or a copy of an asset that is gone since
   */
  case ToBeReadAgain

  /** A file that may be it, of its content's size or of its name, was found within a day and is not read yet */
  case Unread

/**
 * What an Admin purges now (`ExternalFolderService.purgeNow`), whatever holds up the purge at the end of the Recovery windows:
 * Recoverable assets of one External folder, deleted or not
 */
enum PurgeNowTarget:
  def externalFolderId: String

  /** Those among the IDs that are Recoverable assets of the External folder, one file's asset or a set; any other is left out */
  case Assets(externalFolderId: String, assetIds: Set[String])

  /**
   * A deleted External folder with every Recoverable asset it has: its row goes once they are purged, before its window ends, and
   * with it what it keeps from the Watch folders' deletions
   */
  case Deleted(externalFolderId: String)

  /**
   * What an entry of the External folder's history keeps recoverable: the Recoverable assets of its files, as the entry shows
   * them (`ExternalHistoryFate.isRecoverable`), which a later entry did not bring back, remove or purge since. The entry of a
   * deletion stands for the deleted External folder ([[Deleted]]) while that deletion stands.
   */
  case Entry(externalFolderId: String, entryId: String)

object PurgeNowTarget:
  /** A target as what Purge now takes: the assets, or the deleted External folder, that an [[Entry]] stands for */
  type Resolved = Assets | Deleted

/**
 * What Purge now of a target would purge, as its confirmation shows it before an Admin confirms: what people made of the
 * Recoverable assets (`work`, whose `assets` is how many they are), until when the last of them can come back (none for none),
 * and `bound`, which holds Purge now to these very assets (`ExternalFolderService.purgeNow`)
 */
case class ToPurgeNow(work: AssetWork, until: Option[LocalDateTime], bound: String)
