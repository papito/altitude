package altitude.core.service.scan

import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDateTime

import altitude.core.Const
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.models.ExternalFolder
import altitude.core.models.HoldReason
import altitude.core.models.Removals
import altitude.core.models.WindowOpen
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.DirectoryWalk.Walked
import altitude.core.util.NameKey
import altitude.core.util.RelPath
import altitude.core.util.Util

object Losses:
  private val REST = java.time.Duration.ofSeconds(Const.ExternalFolder.GONE_REST_SECONDS)
  private val DOUBT_LASTS = java.time.Duration.ofHours(Const.ExternalFolder.DOUBT_HOURS)

  enum Decision:
    /** Nothing yet, or nothing at all: what is gone is looked at again by the next scan */
    case Wait

    /** The assets of these files are removed, and the files forgotten, those among them that are no asset's too */
    case Remove(files: List[ExternalFile])

    /** An Admin is asked about what was gone by `upTo` */
    case Hold(upTo: LocalDateTime)

  /**
   * Why a file stays on a Removal hold though an Admin asked for the removal of what it holds ([[Losses.whyKept]]), with the
   * words that tell the Admin so, which name the file that may be it or the directory that may have it by its path, shortened
   */
  enum Kept(val message: String):
    /** It cannot be told whether it is there: it, or a directory above it, cannot be read, or is a link or an empty file now */
    case Untold extends Kept(Const.ExternalFolder.KEPT_UNTOLD)

    /** Its content is in the directory, at `relPath`, and its asset cannot go there */
    case Found(relPath: String) extends Kept(Const.ExternalFolder.KEPT_FOUND.format(DirectoryWalk.shortened(relPath)))

    /** The file at `relPath` may be it, and was not read yet */
    case Unread(relPath: String) extends Kept(Const.ExternalFolder.KEPT_UNREAD.format(DirectoryWalk.shortened(relPath)))

    /** It may have been moved into the directory at `relPath`, which cannot be read */
    case Closed(relPath: String) extends Kept(Const.ExternalFolder.KEPT_CLOSED.format(DirectoryWalk.shortened(relPath)))

  /**
   * Whether so many files are lost at once that they may not have been deleted, and by which rule: as many as the limit, or more
   * than half of those there were, of all the files or of the originals alone, where `memory` is all that is remembered. None
   * where they are not. The ones that are `gone` count with those that the scans of the last day removed unasked
   * (`removedLately`), as a directory that is moved elsewhere goes a few files at a time. Those there were are the ones that were
   * found before the first of all these went, and the removed ones. The ones that came with that scan or later say nothing of the
   * volume that had these: they may be of another one that is at its path.
   */
  def many(memory: Iterable[ExternalFile], removedLately: Removals, limit: Int)(
      gone: List[ExternalFile],
      rewritten: List[ExternalFile]): Option[HoldReason] =
    val files = gone ::: rewritten
    val removed = if gone.isEmpty then Removals() else removedLately
    // Read for the last two rules alone: the memory may have 100,000 files
    lazy val before =
      val since = (files.flatMap(_.lostAt) ++ removed.lostSince).minOption
      val ids = files.map(_.persistedId).toSet
      memory.filter(file => ids.contains(file.persistedId) || file.createdAt.zip(since).exists(_.isBefore(_)))
    def isMost(some: Iterable[ExternalFile], all: Iterable[ExternalFile], removed: Int) =
      (some.size + removed) * 2 > all.size + removed

    if files.isEmpty then None
    // The originals are among the files, so they are no more than these
    else if files.size + removed.files >= limit then Some(HoldReason.AtLimit(removed.files))
    else if isMost(files, before, removed.files) then Some(HoldReason.MostFiles(removed.files))
    else if isMost(files.filter(_.isOriginal), before.filter(_.isOriginal), removed.assets) then
      Some(HoldReason.MostOriginals(removed.assets))
    else None

  /**
   * What is remembered of a directory as a walk of it would find it, for whoever is to judge without one. Of the volumes mounted
   * there it knows only those that a file which is there was found on, so what it does not tell of may be so all the same.
   */
  def asRemembered(memory: Iterable[ExternalFile]): Walked =
    val there = memory.filter(_.goneAt.isEmpty)
    Walked(
      files = there.map {
        file => Found(file.relPath, Path.of(""), file.sizeBytes, FileTime.fromMillis(file.modifiedAt), file.volume)
      }.toList,
      unreadable = Nil,
      tooLong = Nil,
      sameName = Nil,
      own = None,
      isEmpty = there.isEmpty,
      unsure = DirectoryWalk.Unsure(Set.empty, Nil, Map.empty),
      // An original that changed is remembered with the volume its asset was made on
      mounts = there.filter(_.state != ExternalFileState.Changed).flatMap(_.volume).toSet
    )

  // The file name at the end of the path
  private def nameOf(relPath: String): String = relPath.split(RelPath.SEPARATOR).last

  // Whether the asset of another file can go to this one, which was read: not to an unchanged original of its own asset's
  private def canBeAnothers(file: ExternalFile): Boolean = !file.isOriginal || file.state == ExternalFileState.Changed

  // The sizes that a file may have which is this one
  private def sizesOf(file: ExternalFile, sizeOf: ExternalFile => Long): Set[Long] =
    if file.state == ExternalFileState.Changed then Set(sizeOf(file), file.sizeBytes) else Set(sizeOf(file))

  // A file that is there and whose content is not known, and what is remembered of it, if it is so as it is
  private case class Unread(found: Found, remembered: Option[ExternalFile]):
    /** Whether the next scans read it, so that its content is known then */
    def isToBeRead: Boolean = remembered.forall {
      file =>
        file.state match
          case ExternalFileState.Seen | ExternalFileState.Retry => true
          case ExternalFileState.Changed => !file.isGivenUp
          case _ => false
    }

/**
 * What becomes of the files that are gone from an External folder's directory (`externalFolder`), as it was `walked` from
 * `walkStarted` on, once every file was read that could be and what was moved is where it is now ([[Relocation]]). To remove an
 * asset takes its albums, its Edit and its Faces along, with the unnamed people who have no other, which no file brings back, so
 * every doubt keeps it. `memory` is all that is remembered of the directory's files, `sizeOf` the size of the content that an
 * original's asset was made from, `taken` the contents among those that changed originals have now which are other assets' of the
 * Library, `closed` the directories that the walk could not look into, each with since when, `removedLately` what the scans of
 * the last day removed unasked, and `limit` from how many files on an Admin is asked.
 *
 * **An asset is removed only where its file is gone.** One whose file is there stays, whatever the file has now. An original that
 * has another content is either the same picture still, with other metadata alone, and then nothing of what follows: a program
 * that writes tags may go over a whole library. Or it is another picture, as one file that was edited is, and as each file is
 * where another volume is at the path: what tells these apart is how many they are, and an Admin. Where the content is another
 * asset's already, the asset stays as it was made ([[toAccept]]), since a content has one asset.
 *
 * An original that is gone is **in doubt** while a file is there that may be it, moved or renamed, as its content is not known
 * though it has its size, or its path but for case and accents. These are such files, with what ends the doubt:
 *
 *   - One that is new or changed since the last look, or was found less than its rest ago (`seen`, `changed`): the next scan
 *     reads it, and if it is the file, its asset goes there. If it changes or goes before that, the scans that miss the file are
 *     counted anew, as it may have been there until then (`ExternalFile.missedSince`).
 *   - One whose import failed or that could not be read (`retry`): it is read again, until it is out of attempts.
 *   - One that a scan passed over, or that its import was refused or broken off for by a pause, a full or closed queue or a stop
 *     (`seen`): as a new one.
 *   - One that could not be read at all (`parked`, or `final` where its name is no text), since the file went or before that, as
 *     it may have been a copy. Each scan tries a `parked` one again (`ExternalMemory`), and a `final` one only an Admin has read.
 *   - One whose content is known and is that of the file, so that it is the file: the next scan gives it the asset. It may not
 *     succeed, as where the directory has a name that no folder can have.
 *   - One that was there at the last scan, with the content of the file or not read yet, and of which the walk cannot tell now,
 *     as it is empty for a moment: the next scan may.
 *   - One that changes all the time is always new.
 *
 * An original may also be **in a directory that cannot be looked into**, which a scan first found so, or found changed, as it
 * first missed the file or since, or as it first missed another that is gone still and had the content of it. One that was closed
 * before and is as it was then has nothing to do with it, as `lost+found` at the root of a volume.
 *
 * So that none of them holds a removal up for good, an Admin is asked of a file that has waited for
 * `Const.ExternalFolder.DOUBT_HOURS`, as of those of a Removal hold.
 *
 * After an edit of the path the directory may be the **wrong one** (`ExternalFolder.isPathUnproven`), as an older copy of the
 * right one is, which lacks a few files and has other versions of some. So nothing that is lost there is removed unasked and no
 * asset is refreshed from it, however few they are, until it has proved to be the right one ([[isWhole]]) or an Admin has said
 * what becomes of them.
 */
class Losses(
    val memory: Iterable[ExternalFile],
    walked: Walked,
    val externalFolder: ExternalFolder,
    sizeOf: ExternalFile => Long,
    taken: Set[String],
    closed: List[ClosedDirectory],
    val removedLately: Removals,
    walkStarted: LocalDateTime,
    val limit: Int):
  import Losses.*

  private val byPath = memory.map(file => file.relPath -> file).toMap

  // What is there, with what is remembered of it as it is
  private val there: List[(Found, Option[ExternalFile])] =
    walked.files.map(file => file -> byPath.get(file.relPath).filter(file.isAs))
  private val unread: List[Unread] = there.collect {
    case (file, known) if known.forall(_.content.isEmpty) => Unread(file, known)
  }
  private lazy val unreadBySize = unread.groupBy(_.found.sizeBytes)
  // By the key of each one's file name, as a Recoverable asset's file is told by its name too
  private lazy val unreadByName = unread.groupBy(one => NameKey.of(nameOf(one.found.relPath)))
  private lazy val unreadAt = unread.map(one => one.found.relPath -> one).toMap

  private val known: List[ExternalFile] = there.flatMap((_, remembered) => remembered).filter(_.content.isDefined)
  private lazy val knownIds: Set[String] = known.map(_.persistedId).toSet
  private lazy val contents: Set[String] = known.flatMap(_.content).toSet
  // Those that an asset can still go to: not the unchanged originals of others
  private lazy val places: Map[String, List[ExternalFile]] =
    known.filter(canBeAnothers).groupBy(_.content.get)
  // What is remembered of the files of which the walk cannot tell now, as one that is empty for a moment, or in a directory that
  // could not be listed this time: each may be there as it was
  private lazy val untold: List[ExternalFile] =
    val found = walked.files.map(_.relPath).toSet
    memory.filter(file => file.goneAt.isEmpty && !found.contains(file.relPath) && !walked.isGone(file.relPath)).toList
  private lazy val untoldByContent = untold.filter(_.content.isDefined).groupBy(_.content.get)
  private lazy val untoldBySize = untold.filter(_.content.isEmpty).groupBy(_.sizeBytes)
  private lazy val looks: Set[(Long, Long)] = there.map((file, _) => (file.sizeBytes, file.modifiedAt.toMillis)).toSet

  /**
   * The files that are gone and are no asset's, and that are somewhere else in the directory: by their content, or by their size
   * and time where they were not read. Nothing is lost with them, so what was remembered of them is to be forgotten.
   */
  val movedFiles: List[ExternalFile] = memory
    .filter(file => !file.isOriginal && file.goneAt.isDefined && walked.isGone(file.relPath))
    .filter(file => file.checksum.fold(looks.contains((file.sizeBytes, file.modifiedAt)))(contents.contains))
    .toList

  /**
   * Whether the directory has what it had, so that it is the right one: every asset's original, at its path or where it was moved
   * to, with the content or at least the picture that its asset was made from, or as an Admin has said that it is to be taken.
   * Each is to be found: one of which the walk cannot tell is not. One that was given up is to be there too, and says nothing
   * beside that, so where no other is an original, as where none is, every file is to be there: nothing else could tell.
   */
  lazy val isWhole: Boolean =
    val asRemembered = there.flatMap((_, remembered) => remembered).map(_.persistedId).toSet
    val originals = memory.filter(_.isOriginal)
    (if originals.forall(_.isGivenUp) then memory else originals).forall {
      file =>
        asRemembered.contains(file.persistedId) && (file.state != ExternalFileState.Changed || file.isTold || file.isGivenUp)
    }

  // Whether the files may be those of another directory than the one the External folder is to show
  private def mayBeWrong: Boolean = externalFolder.isPathUnproven && !isWhole

  private val lost: List[ExternalFile] =
    val moved = movedFiles.map(_.persistedId).toSet
    memory.filter(file => file.goneAt.isDefined && walked.isGone(file.relPath) && !moved.contains(file.persistedId)).toList

  // The originals that are there and changed, with no answer yet to what is to become of them, and those of them that were read and
  // have another picture. One that was given up is none of them: it stays as it is, and is not to hold others up for good
  private val changed: List[ExternalFile] = memory
    .filter(file => file.state == ExternalFileState.Changed && file.goneAt.isEmpty && !file.isTold && !file.isGivenUp)
    .toList
  val rewritten: List[ExternalFile] = changed.filter(_.isInQuestion)

  /** Whether an Admin is to be asked of the originals that have another picture now */
  def isToAskOfRewritten: Boolean = reasonsToAsk(Nil, rewritten, isAnyInDoubt = false).nonEmpty

  // The files that are there and may be this one, each by its path with what is remembered of it. One after another as they are
  // asked for, since thousands may have the one size of a camera's files
  private def doubles(file: ExternalFile): Iterator[(String, Option[ExternalFile])] =
    val sizes = sizesOf(file, sizeOf)
    val alike = sizes.iterator.flatMap(unreadBySize.getOrElse(_, Nil)) ++
      walked.foundLike(file.relPath).flatMap(found => unreadAt.get(found.relPath))
    alike.map(one => (one.found.relPath, one.remembered)) ++
      (foundIn(file).iterator ++ sizes.iterator.flatMap(untoldBySize.getOrElse(_, Nil)) ++
        file.checksum.flatMap(untoldByContent.get).getOrElse(Nil)).map(one => (one.relPath, Some(one)))

  // The files that are there and have the content of this one
  private def foundIn(file: ExternalFile): List[ExternalFile] = file.checksum.flatMap(places.get).getOrElse(Nil)

  // Not a file that is no asset's: nothing is lost with what is remembered of it
  private def isInDoubt(file: ExternalFile): Boolean = file.isOriginal && doubles(file).nonEmpty

  // A directory that cannot be looked into and may have the file, if there is one: it was found so, or changed, no sooner than the
  // file was missed, or another that had its content. It is asked of no file that is no asset's: nothing is lost with what is
  // remembered of one
  private lazy val lastClosed: Option[ClosedDirectory] = closed.maxByOption(_.foundAt)
  private lazy val mayBeClosedIn: ExternalFile => Boolean = ClosedDirectory.mayHave(closed, lost)
  private def closedSince(file: ExternalFile): Option[ClosedDirectory] =
    lastClosed.filter(_ => file.isOriginal && mayBeClosedIn(file))

  private def isSince(at: Option[LocalDateTime], duration: java.time.Duration): Boolean =
    at.exists(!_.isAfter(walkStarted.minus(duration)))

  private def hasWaited(file: ExternalFile): Boolean = isSince(file.goneAt, DOUBT_LASTS)

  /**
   * The volumes that may have what some of the files had, and are away or below another one: they were on another than is there
   * now, or none of the files that were on it along with them is there as it was. So it is asked of those that are gone, and of
   * originals that are there with another picture, as another volume may have files of the same names. A directory that is merely
   * empty says nothing.
   */
  private def volumesOf(files: List[ExternalFile]): List[HoldReason] =
    files
      .groupBy(file => (file.volume, walked.volumeOf(file.relPath)))
      .toList
      .sortBy((volumes, _) => volumes)
      .collect {
        // The one that is mounted deeper hides the other
        case ((before, Some(now)), _) if before.forall(_.length < now.length) => HoldReason.VolumeOver(now)
        // Of the files that were on one volume, the one that was lost first has the fewest others there before it
        case ((Some(before), now), files) if !now.contains(before) || isBare(before, files.minBy(_.lostAt.map(Util.instantOf))) =>
          HoldReason.VolumeAway(before)
      }
      .distinct

  // Whether nothing is left on the volume, mounted in the directory, of what was on it along with the lost file
  private def isBare(volume: String, lost: ExternalFile): Boolean = !known.exists {
    other =>
      other.volume.contains(volume) && other.state != ExternalFileState.Changed && other.goneAt.isEmpty &&
      other.foundAt.zip(lost.lostAt).exists(_.isBefore(_))
  }

  private def mayBeAway(file: ExternalFile): Boolean = volumesOf(List(file)).nonEmpty

  private def isMany(gone: List[ExternalFile], rewritten: List[ExternalFile]): Boolean =
    many(memory, removedLately, limit)(gone, rewritten).isDefined

  /**
   * Why an Admin is to be asked of these losses, by each rule that says so, or none where no rule does. `isAnyInDoubt` is whether
   * one of those that are gone may be there, or in a directory that cannot be looked into ([[isDoubtful]]), for so long that no
   * scan is going to tell.
   *
   * These rules are nowhere else: the scans hold what has a reason here ([[decision]]), and an Admin is told the reasons
   * ([[reasonsToHold]]).
   */
  private def reasonsToAsk(gone: List[ExternalFile], rewritten: List[ExternalFile], isAnyInDoubt: => Boolean): List[HoldReason] =
    val told = List(
      Option.when((gone.nonEmpty || rewritten.nonEmpty) && mayBeWrong)(HoldReason.PathUnproven),
      volumesOf(gone ::: rewritten),
      many(memory, removedLately, limit)(gone, rewritten)
    ).flatten
    if told.isEmpty && isAnyInDoubt then List(HoldReason.InDoubt) else told

  // Whether it cannot be told that the file is gone for good, though the walk does not find it
  private def isDoubtful(file: ExternalFile): Boolean = isInDoubt(file) || closedSince(file).isDefined

  /**
   * What a scan does about the files that are gone. One counts as gone once the scans have missed it for
   * `Const.ExternalFolder.GONE_REST_SECONDS`, with no gap in them (`ExternalFile.missedSince`).
   *
   * While the External folder is on hold, nothing is removed, and what is gone by now is held as well, until none of the files
   * that are held is gone any more.
   */
  def decision: Decision =
    val sure = lost.filter(file => if isInDoubt(file) then hasWaited(file) else isSince(file.missedSince, REST))
    val removable = sure.filter(closedSince(_).isEmpty)
    def upTo: LocalDateTime = (externalFolder.heldUpTo.toList ::: sure.flatMap(_.goneAt)).maxOption.getOrElse(walkStarted)

    if held.nonEmpty then Decision.Hold(upTo)
    else if reasonsToAsk(sure, rewritten, isAnyInDoubt = sure.exists(file => isDoubtful(file) && hasWaited(file))).nonEmpty then
      Decision.Hold(upTo)
    else if removable.isEmpty then Decision.Wait
    // With those that are gone for less, in doubt, or changed and not read yet, they may come to be an Admin's to decide on
    else if mayComeToBeAsked then if removable.exists(hasWaited) then Decision.Hold(upTo) else Decision.Wait
    else Decision.Remove(removable)

  // Whether the losses would be an Admin's to decide on, were every file lost that is gone now, or changed and not read yet
  private def mayComeToBeAsked: Boolean = isMany(lost, changed) || (lost.nonEmpty || changed.nonEmpty) && mayBeWrong

  /**
   * Why an Admin is asked of what a Removal hold of all that was gone by `upTo` holds, with the originals that have another
   * picture, or none where the files only wait for them: the rest of it was decided on, or is back. It is as [[decision]] has it,
   * but that a file which is held and in doubt is so from the first moment on: no scan is going to remove it.
   */
  def reasonsToHold(upTo: LocalDateTime): List[HoldReason] =
    val held = heldBy(externalFolder.copy(heldUpTo = Some(upTo)))
    val reasons = reasonsToAsk(held, rewritten, isAnyInDoubt = held.exists(isDoubtful))
    if reasons.isEmpty && (held.nonEmpty || rewritten.nonEmpty) && isMany(lost, changed) then
      val ofHold = (held ::: rewritten).map(_.persistedId).toSet
      List(HoldReason.MayBeMany((lost ::: changed).count(file => !ofHold.contains(file.persistedId))))
    else reasons

  /** What a removal of the files is remembered as, for the removals of a day to count together ([[isMany]]) */
  def removalOf(files: List[ExternalFile]): Removals =
    Removals(assets = files.count(_.isOriginal), files = files.size, lostSince = files.flatMap(_.lostAt).minOption)

  // The originals that changed and were read, whose assets can be made anew from them or stay as they are, as the case may be
  private lazy val read: List[ExternalFile] = memory
    .filter(
      file =>
        file.state == ExternalFileState.Changed && file.goneAt.isEmpty && file.isSamePicture.isDefined && !file.isGivenUp &&
          knownIds.contains(file.persistedId))
    .toList
    .sortBy(_.relPath)

  // Whether the content that the file has now is another asset's
  private def isCopy(file: ExternalFile): Boolean = file.isRewritten && file.newChecksum.exists(taken.contains)

  /**
   * The originals whose assets are to be made anew from what the files have now. One that is the same picture is whatever else is
   * the matter, and so is one that an Admin has said is to be taken as it is. Any other is only where it is no part of a hold,
   * nor may come to be: the asset forgets the content it was made from, by which it would be told once the right volume is back.
   *
   * One that is another picture waits, for `Const.ExternalFolder.DOUBT_HOURS` at most, while a file is there that was found since
   * and may have the content it had, as its size says: an asset goes with its picture, which may have been renamed for another to
   * take its name ([[Relocation]]).
   *
   * Of several that have one content now, one asset gets it, the one of the first path. A content has one asset, so the others
   * stay as they are, as does one whose file has the content of an asset that is there already.
   *
   * From a directory that may be the wrong one no asset is made anew but where an Admin has said so, not even for other metadata:
   * the right directory's file would be forgotten for one of an older copy.
   */
  def toRefresh: List[ExternalFile] =
    val ready = read.filterNot(isCopy)
    ready.filter(if mayBeWrong then _.isAccepted else isToBeTaken).distinctBy(_.newChecksum)

  /**
   * The originals that are copies of other assets' files now, and that would be refreshed if they were not: they are to be taken
   * as they are, each with its asset as it was. So they count no more with what changes later.
   */
  def toAccept: List[ExternalFile] =
    if mayBeWrong then Nil else read.filter(file => isCopy(file) && !file.isTold && isToBeTaken(file))

  private lazy val mayBeHeld: Boolean = held.nonEmpty || mayComeToBeAsked

  private def isToBeTaken(file: ExternalFile): Boolean =
    file.isTold || !mayBeHeld && !mayBeAway(file) && !mayHaveMoved(file)

  private def mayHaveMoved(file: ExternalFile): Boolean =
    !isSince(file.foundAt, DOUBT_LASTS) && unreadBySize.getOrElse(sizeOf(file), Nil).exists {
      one => one.isToBeRead && one.remembered.flatMap(_.createdAt).forall(at => file.foundAt.forall(!at.isBefore(_)))
    }

  /** The files that the Removal hold holds, what the walk cannot tell of now included */
  def held: List[ExternalFile] = heldBy(externalFolder)

  /** The files that its Removal hold would hold if it were this one */
  def heldBy(externalFolder: ExternalFolder): List[ExternalFile] =
    val moved = movedFiles.map(_.persistedId).toSet
    memory.filter(file => externalFolder.holds(file) && !moved.contains(file.persistedId)).toList

  /**
   * Why a held file cannot be removed though an Admin has asked, or none where it can: the walk vouches that it is gone, and no
   * file is there that may be it. One that the next scan reads may be it for however long none has run. That a file cannot be
   * read, or that a directory cannot be looked into, counts for `Const.ExternalFolder.DOUBT_HOURS` from when it was first found
   * as it is. After that no scan is going to tell, and the Admin has. A file that has its content is it, for however long the
   * asset cannot go there.
   */
  def whyKept(file: ExternalFile): Option[Kept] =
    def isYoung(foundAt: Option[LocalDateTime]) = !isSince(foundAt, DOUBT_LASTS)
    if !walked.isGone(file.relPath) then Some(Kept.Untold)
    else
      foundIn(file).headOption
        .map(one => Kept.Found(one.relPath))
        .orElse(doubles(file)
          .collectFirst {
            case (relPath, remembered) if unreadAt.get(relPath).exists(_.isToBeRead) || isYoung(remembered.flatMap(_.foundAt)) =>
              relPath
          }
          .map(Kept.Unread(_)))
        .orElse(closedSince(file)
          .filter(directory => isYoung(Some(directory.foundAt)))
          .map(directory => Kept.Closed(directory.relPath)))

  /**
   * Why a Recoverable asset whose Recovery window has ended, and whose directory a scan has walked since, is not to be purged
   * yet, or none: its file may be there unseen, or about to bring it back. `lost` is the file as the asset's removal kept it,
   * gone since then, with the size of the content that the asset was made from, `fileName` the asset's, and `live` which of the
   * contents asked of ([[toReadAgain]]) live assets have. Asked in this order:
   *
   *   - The volume that had the file may be away, as [[volumesOf]] tells for what the scans lose, as far as what is remembered
   *     tells: no file there is on it now, none that it had at the removal is there any more, or another one is mounted above the
   *     file's path since. A file that went away with its volume and came back counts as one it had: it is remembered since
   *     before.
   *   - A directory that cannot be looked into may have it: one that a scan found closed, or changed, no sooner than the removal
   *     ([[closedSince]]), however long it has been so.
   *   - A file that is there and that the next scans read again may bring the asset back ([[toReadAgain]]): one with the content
   *     that the asset was made from, or one with its file name, which may have its picture with other metadata. That is one
   *     whose import is to come or failed with attempts left, or a copy of an asset that is gone since, which the next scan reads
   *     again (`ExternalFileDao.rereadFreed`). It does while no live asset has the content that the asset was made from, nor the
   *     one that the file has, as for a return (`ExternalReturns`). The picture is not asked, as that takes reading the file. Of
   *     an Admin's removal it is what keeps a file whose content is found ([[whyKept]]).
   *   - A file that is there and not read yet may be it, as the file of a Recoverable asset is told by its content or by its
   *     name: one of the content's size, or of the file name. It counts where the next scans read it, or where it was found
   *     within `Const.ExternalFolder.DOUBT_HOURS`, as for an Admin's removal ([[whyKept]]).
   */
  def whyOpen(lost: ExternalFile, fileName: String, live: Set[String]): Option[WindowOpen] =
    def mayBeIt(one: Unread) = one.isToBeRead || !isSince(one.remembered.flatMap(_.foundAt), DOUBT_LASTS)
    def alike = unreadBySize.getOrElse(lost.sizeBytes, Nil).iterator ++ unreadByName.getOrElse(NameKey.of(fileName), Nil)
    def isFree(content: Option[String]) = content.exists(!live.contains(_))

    if mayBeAwayFrom(lost) then Some(WindowOpen.VolumeAway)
    else if closedSince(lost).isDefined then Some(WindowOpen.InClosedDirectory)
    else if isFree(lost.checksum) && toReadAgain(lost, fileName).exists(file => isFree(file.content)) then
      Some(WindowOpen.ToBeReadAgain)
    else Option.when(alike.exists(mayBeIt))(WindowOpen.Unread)

  /**
   * The files there that the next scans read again and that may bring a Recoverable asset back then ([[whyOpen]]): those with the
   * content that it was made from, and those with its file name, which may have its picture. Whether one does is up to which of
   * their contents and the asset's live assets have, which is to be asked of these.
   */
  def toReadAgain(lost: ExternalFile, fileName: String): List[ExternalFile] =
    (foundIn(lost).filter(isReadAgain) ++ readAgainByName.getOrElse(NameKey.of(fileName), Nil)).distinctBy(_.relPath)

  // Whether the next scans read the file again, whose content is known: no original, and its import is to come or failed with
  // attempts left, or it is a copy, read again once no asset has its content
  private def isReadAgain(file: ExternalFile): Boolean =
    !file.isOriginal && List(ExternalFileState.Seen, ExternalFileState.Retry, ExternalFileState.Duplicate).contains(file.state)
  // Those by the key of each one's file name, as a return tells a file by its picture among the assets of its name
  private lazy val readAgainByName = known.filter(isReadAgain).groupBy(file => NameKey.of(nameOf(file.relPath)))

  // [[volumesOf]] of one file, asked of as many as a removal kept: another volume is mounted over it, or none of the files that
  // are there on its own was remembered before it was lost
  private def mayBeAwayFrom(lost: ExternalFile): Boolean =
    val now = walked.volumeOf(lost.relPath)
    if now.exists(over => lost.volume.forall(_.length < over.length)) then true
    else lost.volume.exists(before => !now.contains(before) || !firstOn.get(before).zip(lost.lostAt).exists(_.isBefore(_)))

  // For each volume, when the first of the files on it that are there as they were was first found, at its path or before it
  // moved there: one that went away with the volume and came back is found anew, and was there all along
  private lazy val firstOn: Map[String, LocalDateTime] =
    known
      .filter(file => file.state != ExternalFileState.Changed && file.goneAt.isEmpty)
      .flatMap(file => file.volume.zip(file.createdAt))
      .groupMapReduce(_._1)(_._2)((one, other) => if one.isBefore(other) then one else other)
