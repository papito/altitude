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
    case Wait

    case Remove(files: List[ExternalFile])

    case Hold(upTo: LocalDateTime)

  enum Kept(val message: String):
    case Untold extends Kept(Const.ExternalFolder.KEPT_UNTOLD)

    case Found(relPath: String) extends Kept(Const.ExternalFolder.KEPT_FOUND.format(DirectoryWalk.shortened(relPath)))

    case Unread(relPath: String) extends Kept(Const.ExternalFolder.KEPT_UNREAD.format(DirectoryWalk.shortened(relPath)))

    case Closed(relPath: String) extends Kept(Const.ExternalFolder.KEPT_CLOSED.format(DirectoryWalk.shortened(relPath)))

  def many(memory: Iterable[ExternalFile], removedLately: Removals, limit: Int)(
      gone: List[ExternalFile],
      rewritten: List[ExternalFile]): Option[HoldReason] =
    val files = gone ::: rewritten
    val removed = if gone.isEmpty then Removals() else removedLately
    lazy val before =
      val since = (files.flatMap(_.lostAt) ++ removed.lostSince).minOption
      val ids = files.map(_.persistedId).toSet
      memory.filter(file => ids.contains(file.persistedId) || file.createdAt.zip(since).exists(_.isBefore(_)))
    def isMost(some: Iterable[ExternalFile], all: Iterable[ExternalFile], removed: Int) =
      (some.size + removed) * 2 > all.size + removed

    if files.isEmpty then None
    else if files.size + removed.files >= limit then Some(HoldReason.AtLimit(removed.files))
    else if isMost(files, before, removed.files) then Some(HoldReason.MostFiles(removed.files))
    else if isMost(files.filter(_.isOriginal), before.filter(_.isOriginal), removed.assets) then
      Some(HoldReason.MostOriginals(removed.assets))
    else None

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
      mounts = there.filter(_.state != ExternalFileState.Changed).flatMap(_.volume).toSet
    )

  private def nameOf(relPath: String): String = relPath.split(RelPath.SEPARATOR).last

  private def canBeAnothers(file: ExternalFile): Boolean = !file.isOriginal || file.state == ExternalFileState.Changed

  private def sizesOf(file: ExternalFile, sizeOf: ExternalFile => Long): Set[Long] =
    if file.state == ExternalFileState.Changed then Set(sizeOf(file), file.sizeBytes) else Set(sizeOf(file))

  private case class Unread(found: Found, remembered: Option[ExternalFile]):
    def isToBeRead: Boolean = remembered.forall {
      file =>
        file.state match
          case ExternalFileState.Seen | ExternalFileState.Retry => true
          case ExternalFileState.Changed => !file.isGivenUp
          case _ => false
    }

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

  private val there: List[(Found, Option[ExternalFile])] =
    walked.files.map(file => file -> byPath.get(file.relPath).filter(file.isAs))
  private val unread: List[Unread] = there.collect {
    case (file, known) if known.forall(_.content.isEmpty) => Unread(file, known)
  }
  private lazy val unreadBySize = unread.groupBy(_.found.sizeBytes)
  private lazy val unreadByName = unread.groupBy(one => NameKey.of(nameOf(one.found.relPath)))
  private lazy val unreadAt = unread.map(one => one.found.relPath -> one).toMap

  private val known: List[ExternalFile] = there.flatMap((_, remembered) => remembered).filter(_.content.isDefined)
  private lazy val knownIds: Set[String] = known.map(_.persistedId).toSet
  private lazy val contents: Set[String] = known.flatMap(_.content).toSet
  private lazy val places: Map[String, List[ExternalFile]] =
    known.filter(canBeAnothers).groupBy(_.content.get)
  private lazy val untold: List[ExternalFile] =
    val found = walked.files.map(_.relPath).toSet
    memory.filter(file => file.goneAt.isEmpty && !found.contains(file.relPath) && !walked.isGone(file.relPath)).toList
  private lazy val untoldByContent = untold.filter(_.content.isDefined).groupBy(_.content.get)
  private lazy val untoldBySize = untold.filter(_.content.isEmpty).groupBy(_.sizeBytes)
  private lazy val looks: Set[(Long, Long)] = there.map((file, _) => (file.sizeBytes, file.modifiedAt.toMillis)).toSet

  val movedFiles: List[ExternalFile] = memory
    .filter(file => !file.isOriginal && file.goneAt.isDefined && walked.isGone(file.relPath))
    .filter(file => file.checksum.fold(looks.contains((file.sizeBytes, file.modifiedAt)))(contents.contains))
    .toList

  lazy val isWhole: Boolean =
    val asRemembered = there.flatMap((_, remembered) => remembered).map(_.persistedId).toSet
    val originals = memory.filter(_.isOriginal)
    (if originals.forall(_.isGivenUp) then memory else originals).forall {
      file =>
        asRemembered.contains(file.persistedId) && (file.state != ExternalFileState.Changed || file.isTold || file.isGivenUp)
    }

  private def mayBeWrong: Boolean = externalFolder.isPathUnproven && !isWhole

  private val lost: List[ExternalFile] =
    val moved = movedFiles.map(_.persistedId).toSet
    memory.filter(file => file.goneAt.isDefined && walked.isGone(file.relPath) && !moved.contains(file.persistedId)).toList

  private val changed: List[ExternalFile] = memory
    .filter(file => file.state == ExternalFileState.Changed && file.goneAt.isEmpty && !file.isTold && !file.isGivenUp)
    .toList
  val rewritten: List[ExternalFile] = changed.filter(_.isInQuestion)

  def isToAskOfRewritten: Boolean = reasonsToAsk(Nil, rewritten, isAnyInDoubt = false).nonEmpty

  private def doubles(file: ExternalFile): Iterator[(String, Option[ExternalFile])] =
    val sizes = sizesOf(file, sizeOf)
    val alike = sizes.iterator.flatMap(unreadBySize.getOrElse(_, Nil)) ++
      walked.foundLike(file.relPath).flatMap(found => unreadAt.get(found.relPath))
    alike.map(one => (one.found.relPath, one.remembered)) ++
      (foundIn(file).iterator ++ sizes.iterator.flatMap(untoldBySize.getOrElse(_, Nil)) ++
        file.checksum.flatMap(untoldByContent.get).getOrElse(Nil)).map(one => (one.relPath, Some(one)))

  private def foundIn(file: ExternalFile): List[ExternalFile] = file.checksum.flatMap(places.get).getOrElse(Nil)

  private def isInDoubt(file: ExternalFile): Boolean = file.isOriginal && doubles(file).nonEmpty

  private lazy val lastClosed: Option[ClosedDirectory] = closed.maxByOption(_.foundAt)
  private lazy val mayBeClosedIn: ExternalFile => Boolean = ClosedDirectory.mayHave(closed, lost)
  private def closedSince(file: ExternalFile): Option[ClosedDirectory] =
    lastClosed.filter(_ => file.isOriginal && mayBeClosedIn(file))

  private def isSince(at: Option[LocalDateTime], duration: java.time.Duration): Boolean =
    at.exists(!_.isAfter(walkStarted.minus(duration)))

  private def hasWaited(file: ExternalFile): Boolean = isSince(file.goneAt, DOUBT_LASTS)

  private def volumesOf(files: List[ExternalFile]): List[HoldReason] =
    files
      .groupBy(file => (file.volume, walked.volumeOf(file.relPath)))
      .toList
      .sortBy((volumes, _) => volumes)
      .collect {
        case ((before, Some(now)), _) if before.forall(_.length < now.length) => HoldReason.VolumeOver(now)
        case ((Some(before), now), files) if !now.contains(before) || isBare(before, files.minBy(_.lostAt.map(Util.instantOf))) =>
          HoldReason.VolumeAway(before)
      }
      .distinct

  private def isBare(volume: String, lost: ExternalFile): Boolean = !known.exists {
    other =>
      other.volume.contains(volume) && other.state != ExternalFileState.Changed && other.goneAt.isEmpty &&
      other.foundAt.zip(lost.lostAt).exists(_.isBefore(_))
  }

  private def mayBeAway(file: ExternalFile): Boolean = volumesOf(List(file)).nonEmpty

  private def isMany(gone: List[ExternalFile], rewritten: List[ExternalFile]): Boolean =
    many(memory, removedLately, limit)(gone, rewritten).isDefined

  private def reasonsToAsk(gone: List[ExternalFile], rewritten: List[ExternalFile], isAnyInDoubt: => Boolean): List[HoldReason] =
    val told = List(
      Option.when((gone.nonEmpty || rewritten.nonEmpty) && mayBeWrong)(HoldReason.PathUnproven),
      volumesOf(gone ::: rewritten),
      many(memory, removedLately, limit)(gone, rewritten)
    ).flatten
    if told.isEmpty && isAnyInDoubt then List(HoldReason.InDoubt) else told

  private def isDoubtful(file: ExternalFile): Boolean = isInDoubt(file) || closedSince(file).isDefined

  def decision: Decision =
    val sure = lost.filter(file => if isInDoubt(file) then hasWaited(file) else isSince(file.missedSince, REST))
    val removable = sure.filter(closedSince(_).isEmpty)
    def upTo: LocalDateTime = (externalFolder.heldUpTo.toList ::: sure.flatMap(_.goneAt)).maxOption.getOrElse(walkStarted)

    if held.nonEmpty then Decision.Hold(upTo)
    else if reasonsToAsk(sure, rewritten, isAnyInDoubt = sure.exists(file => isDoubtful(file) && hasWaited(file))).nonEmpty then
      Decision.Hold(upTo)
    else if removable.isEmpty then Decision.Wait
    else if mayComeToBeAsked then if removable.exists(hasWaited) then Decision.Hold(upTo) else Decision.Wait
    else Decision.Remove(removable)

  private def mayComeToBeAsked: Boolean = isMany(lost, changed) || (lost.nonEmpty || changed.nonEmpty) && mayBeWrong

  def reasonsToHold(upTo: LocalDateTime): List[HoldReason] =
    val held = heldBy(externalFolder.copy(heldUpTo = Some(upTo)))
    val reasons = reasonsToAsk(held, rewritten, isAnyInDoubt = held.exists(isDoubtful))
    if reasons.isEmpty && (held.nonEmpty || rewritten.nonEmpty) && isMany(lost, changed) then
      val ofHold = (held ::: rewritten).map(_.persistedId).toSet
      List(HoldReason.MayBeMany((lost ::: changed).count(file => !ofHold.contains(file.persistedId))))
    else reasons

  def removalOf(files: List[ExternalFile]): Removals =
    Removals(assets = files.count(_.isOriginal), files = files.size, lostSince = files.flatMap(_.lostAt).minOption)

  private lazy val read: List[ExternalFile] = memory
    .filter(
      file =>
        file.state == ExternalFileState.Changed && file.goneAt.isEmpty && file.isSamePicture.isDefined && !file.isGivenUp &&
          knownIds.contains(file.persistedId))
    .toList
    .sortBy(_.relPath)

  private def isCopy(file: ExternalFile): Boolean = file.isRewritten && file.newChecksum.exists(taken.contains)

  def toRefresh: List[ExternalFile] =
    val ready = read.filterNot(isCopy)
    ready.filter(if mayBeWrong then _.isAccepted else isToBeTaken).distinctBy(_.newChecksum)

  def toAccept: List[ExternalFile] =
    if mayBeWrong then Nil else read.filter(file => isCopy(file) && !file.isTold && isToBeTaken(file))

  private lazy val mayBeHeld: Boolean = held.nonEmpty || mayComeToBeAsked

  private def isToBeTaken(file: ExternalFile): Boolean =
    file.isTold || !mayBeHeld && !mayBeAway(file) && !mayHaveMoved(file)

  private def mayHaveMoved(file: ExternalFile): Boolean =
    !isSince(file.foundAt, DOUBT_LASTS) && unreadBySize.getOrElse(sizeOf(file), Nil).exists {
      one => one.isToBeRead && one.remembered.flatMap(_.createdAt).forall(at => file.foundAt.forall(!at.isBefore(_)))
    }

  def held: List[ExternalFile] = heldBy(externalFolder)

  def heldBy(externalFolder: ExternalFolder): List[ExternalFile] =
    val moved = movedFiles.map(_.persistedId).toSet
    memory.filter(file => externalFolder.holds(file) && !moved.contains(file.persistedId)).toList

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

  def whyOpen(lost: ExternalFile, fileName: String, live: Set[String]): Option[WindowOpen] =
    def mayBeIt(one: Unread) = one.isToBeRead || !isSince(one.remembered.flatMap(_.foundAt), DOUBT_LASTS)
    def alike = unreadBySize.getOrElse(lost.sizeBytes, Nil).iterator ++ unreadByName.getOrElse(NameKey.of(fileName), Nil)
    def isFree(content: Option[String]) = content.exists(!live.contains(_))

    if mayBeAwayFrom(lost) then Some(WindowOpen.VolumeAway)
    else if closedSince(lost).isDefined then Some(WindowOpen.InClosedDirectory)
    else if isFree(lost.checksum) && toReadAgain(lost, fileName).exists(file => isFree(file.content)) then
      Some(WindowOpen.ToBeReadAgain)
    else Option.when(alike.exists(mayBeIt))(WindowOpen.Unread)

  def toReadAgain(lost: ExternalFile, fileName: String): List[ExternalFile] =
    (foundIn(lost).filter(isReadAgain) ++ readAgainByName.getOrElse(NameKey.of(fileName), Nil)).distinctBy(_.relPath)

  private def isReadAgain(file: ExternalFile): Boolean =
    !file.isOriginal && List(ExternalFileState.Seen, ExternalFileState.Retry, ExternalFileState.Duplicate).contains(file.state)
  private lazy val readAgainByName = known.filter(isReadAgain).groupBy(file => NameKey.of(nameOf(file.relPath)))

  private def mayBeAwayFrom(lost: ExternalFile): Boolean =
    val now = walked.volumeOf(lost.relPath)
    if now.exists(over => lost.volume.forall(_.length < over.length)) then true
    else lost.volume.exists(before => !now.contains(before) || !firstOn.get(before).zip(lost.lostAt).exists(_.isBefore(_)))

  private lazy val firstOn: Map[String, LocalDateTime] =
    known
      .filter(file => file.state != ExternalFileState.Changed && file.goneAt.isEmpty)
      .flatMap(file => file.volume.zip(file.createdAt))
      .groupMapReduce(_._1)(_._2)((one, other) => if one.isBefore(other) then one else other)
