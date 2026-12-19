package altitude.core.service.scan

import java.time.LocalDateTime

import scala.collection.mutable

import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.util.NameKey
import altitude.core.util.RelPath

/**
 * Files of an External folder whose assets change places with each other, or with a file that has no asset, and that are to be
 * written together. `files` is each of them as it is to be remembered, `moves` says which assets have their original at another
 * path now, and `forgotten` are the files that are gone and whose asset has another.
 */
case class Relocation(files: List[ExternalFile], moves: List[Relocation.Move], forgotten: List[ExternalFile])

/**
 * Tells where the originals of assets are after files were moved and renamed in an External folder's directory. An asset goes
 * with the content that it was made from, so that what the Library holds of it (its albums, its people, its Edit) stays with the
 * picture. What tells is the checksum, as each file has been read: no name, and no time but where that says otherwise below.
 */
object Relocation:
  /** The asset's original is at `to`, and no longer at `from` */
  case class Move(assetId: String, from: String, to: String)

  // The modified time of no file, in the place of one that is not known
  private val NO_TIME = 0L

  /**
   * What to write for the files that are remembered of the directory. `isGone` is whether the walk vouches that the file is gone,
   * and `isThere` whether it is where it was, as it was found. `isSure` is whether a file has been gone for so long that it is
   * not at its path again in a moment. `sizeOf` is the size of the content that an original's asset was made from, and `now` the
   * time of the scan. `isCopy` is whether the Library has the content that a changed original has now as another asset's.
   *
   * An original that is **gone** is, the first that holds:
   *
   *   1. The file with its content that is no asset's original: one that was found only since, as one that was moved or renamed
   *      is, or else a copy that was there before. For such a copy it must be sure that the original is gone, where a new file
   *      says so itself.
   *   1. The original of another asset that has changed to its content: one that was moved over that file. That other asset's own
   *      original is then looked for by its content in the same way.
   *   1. For one that had changed before it went, and whose asset has not been given the new content: the new file that has that
   *      content, or where it was not read before it went, the one new file of its size and modified time.
   *   1. The one new file whose path differs from its own only in case or in how an accent is spelled: renamed so, and rewritten.
   *
   * An original that is there and **changed** stays the original of its asset, whatever it has now, unless one of these holds.
   * Then the asset goes there, and the file is one like any that is new:
   *
   *   - Its content is now at the place of another original, as where two files changed names (2.), or its own place went to
   *     another asset so. But not where that one has had the content since before this one changed: it is a copy that came to
   *     stay over another asset's file ([[ExternalFile.isTold]]), and the path says whose this file is.
   *   - It is another picture now, and a file that is there since, and is no asset's, has its content: it was renamed, and
   *     another took its name. Where it is the same picture with other metadata, the path says which file the asset is of, as a
   *     program that writes tags may leave the file as it was beside it under a name of its own.
   *   - It is a copy of another asset's (`isCopy`), and a file that is no asset's has its content, whatever its age.
   *
   * An asset whose original was overwritten by another's, and whose content is nowhere, is left without a place. It takes the one
   * that the other came from: it is then gone from there, for a scan to judge as any file that is gone, or is what the file that
   * is there now makes of it.
   */
  def of(
      memory: Iterable[ExternalFile],
      isGone: ExternalFile => Boolean,
      isThere: ExternalFile => Boolean,
      isSure: ExternalFile => Boolean,
      sizeOf: ExternalFile => Long,
      now: LocalDateTime,
      isCopy: ExternalFile => Boolean = _ => false): List[Relocation] =
    val originals = memory.filter(_.isOriginal).toList.sortBy(_.relPath)
    val gone = originals.filter(file => file.goneAt.isDefined && isGone(file))
    val changed = originals.filter(file => file.goneAt.isEmpty && file.state == ExternalFileState.Changed && isThere(file))
    val displaced = changed.filter(_.isRewritten)
    if gone.isEmpty && displaced.isEmpty then return Nil

    val free = memory.filter(file => !file.isOriginal && file.goneAt.isEmpty && isThere(file)).toList
    val freeByContent = free.filter(_.content.isDefined).groupBy(_.content.get)
    val displacedByContent = displaced.groupBy(_.newChecksum.get)

    // Where each asset goes, by the ID of the file that has been its original, and the files that are given to one
    val goesTo = mutable.Map[String, ExternalFile]()
    val taken = mutable.Set[String]()

    // Since the content of the original was lost, or since that went with another it had by then, the file was found as it is; or
    // since it went, anything at its path
    def isNewFor(original: ExternalFile)(file: ExternalFile): Boolean = original.lostAt.forall(isFrom(_, file.foundAt))
    def isNewSinceGone(original: ExternalFile)(file: ExternalFile): Boolean = original.goneAt.forall(isFrom(_, file.foundAt))
    def isAtNewPath(original: ExternalFile)(file: ExternalFile): Boolean = original.goneAt.forall(isFrom(_, file.createdAt))

    def give(original: ExternalFile, places: List[ExternalFile]): Unit =
      places
        .filterNot(place => taken.contains(place.persistedId) || place.persistedId == original.persistedId)
        .sortBy(place => (!isAtNewPath(original)(place), distance(original.relPath, place.relPath), place.relPath))
        .headOption
        .foreach {
          place =>
            goesTo(original.persistedId) = place
            taken += place.persistedId
        }

    def left(files: List[ExternalFile]): List[ExternalFile] = files.filterNot(file => goesTo.contains(file.persistedId))
    def having(places: Map[String, List[ExternalFile]], content: Option[String]): List[ExternalFile] =
      content.flatMap(places.get).getOrElse(Nil)

    gone.foreach(file => give(file, having(freeByContent, file.checksum).filter(place => isSure(file) || isNewFor(file)(place))))
    left(gone).foreach {
      file => give(file, having(displacedByContent, file.checksum).filter(place => isSure(file) || isNewFor(file)(place)))
    }
    def isNoSooner(original: ExternalFile)(place: ExternalFile): Boolean =
      place.changedAt.zip(original.changedAt).forall((place, original) => !place.isBefore(original))
    displaced.foreach(file => give(file, having(displacedByContent, file.checksum).filter(isNoSooner(file))))
    def isSinceChanged(original: ExternalFile)(file: ExternalFile): Boolean = original.foundAt.forall(isFrom(_, file.createdAt))
    left(displaced).foreach {
      file =>
        val places = having(freeByContent, file.checksum)
        if isCopy(file) then give(file, places)
        else if !file.isSamePicture.contains(true) then give(file, places.filter(isSinceChanged(file)))
    }
    def evicted: List[ExternalFile] = left(displaced).filter(file => taken.contains(file.persistedId))
    evicted.foreach(file => give(file, having(freeByContent, file.checksum)))

    val goneSinceChanged = left(gone).filter(_.state == ExternalFileState.Changed)
    goneSinceChanged.filter(_.newChecksum.isDefined).foreach {
      file => give(file, having(freeByContent, file.newChecksum).filter(isNewSinceGone(file)))
    }
    lazy val freeByLook = free.groupBy(file => (file.sizeBytes, file.modifiedAt))
    goneSinceChanged.filter(_.newChecksum.isEmpty).foreach {
      file =>
        theOne(freeByLook.getOrElse((file.sizeBytes, file.modifiedAt), Nil).filter(isNewSinceGone(file))).foreach(give(file, _))
    }
    // What no import takes is no photo renamed
    lazy val freeByPath = free.filter(_.state != ExternalFileState.Final).groupBy(file => NameKey.of(file.relPath))
    left(gone).foreach {
      file => theOne(freeByPath.getOrElse(NameKey.of(file.relPath), Nil).filter(isNewSinceGone(file))).foreach(give(file, _))
    }

    // An asset left without a place takes the one at the other end of its chain, which nobody came to
    val byId = originals.map(file => file.persistedId -> file).toMap
    val comesFrom = mutable.Map.from(goesTo.map((from, to) => to.persistedId -> from))
    evicted.foreach {
      file =>
        val end = Iterator.iterate(file.persistedId)(comesFrom).find(!comesFrom.contains(_)).get
        goesTo(file.persistedId) = byId(end)
        comesFrom(end) = file.persistedId
    }

    /**
     * The file as the place of the asset whose original `original` has been. Where it has another content than the asset was made
     * from, what it was made from is still on the volume it was on, which may be away
     */
    def placed(place: ExternalFile, original: ExternalFile): ExternalFile =
      val linked = place.copy(
        assetId = original.assetId,
        checksum = original.checksum,
        newChecksum = None,
        isSamePicture = None,
        acceptedChecksum = None,
        refreshBeganAt = original.refreshBeganAt,
        attempts = 0,
        createdAt = original.createdAt,
        changedAt = None,
        maybeSeenAt = None
      )
      if place.goneAt.isDefined then
        // Of no modified time that a file there could have, so that one which comes to be there is read. Its content was lost as it
        // was overwritten, which tells what was found since ([[ExternalFile.lostAt]])
        linked.copy(
          state = ExternalFileState.Indexed,
          sizeBytes = sizeOf(original),
          modifiedAt = NO_TIME,
          volume = original.volume,
          goneAt = Some(now),
          changedAt = original.changedAt)
      // Where a refresh was cut off as it wrote, the asset is to be refreshed though the content is its own
      else if place.content == original.checksum && original.refreshBeganAt.isEmpty then
        linked.copy(state = ExternalFileState.Indexed)
      else
        // What was told of the picture was told of this asset only where the content is the one it was told of
        val isSamePicture = original.isSamePicture.filter(_ => place.content == original.newChecksum)
        linked.copy(
          state = ExternalFileState.Changed,
          newChecksum = place.content,
          isSamePicture = isSamePicture,
          volume = if place.content == original.checksum then place.volume else original.volume,
          // That is of a content, and of this asset wherever it is
          acceptedChecksum = original.acceptedChecksum,
          changedAt = original.changedAt.orElse(Some(now))
        )

    /** A file that is there and has been an asset's original, now that the asset has another: one like any that is new */
    def freed(file: ExternalFile): ExternalFile =
      file.copy(
        assetId = None,
        state = ExternalFileState.Seen,
        checksum = file.content,
        newChecksum = None,
        isSamePicture = None,
        acceptedChecksum = None,
        refreshBeganAt = None,
        attempts = 0,
        createdAt = file.foundAt,
        changedAt = None
      )

    // Each chain from the place that nobody came to, then what is left, which are rings
    val written = mutable.Set[String]()
    def chainFrom(start: String): Relocation =
      val ids = Iterator
        .iterate(Option(start))(_.flatMap(goesTo.get).map(_.persistedId).filter(_ != start))
        .takeWhile(_.isDefined)
        .flatten
        .toList
      written ++= ids
      val assets = ids.flatMap(byId.get).filter(file => goesTo.contains(file.persistedId))
      val isOpen = !comesFrom.contains(start)
      val (forgotten, stays) = Option.when(isOpen)(byId(start)).toList.partition(_.goneAt.isDefined)
      Relocation(
        files = assets.map(original => placed(goesTo(original.persistedId), original)) ::: stays.map(freed),
        moves = assets.filter(original => goesTo(original.persistedId).goneAt.isEmpty).map {
          original => Move(original.assetId.get, original.relPath, goesTo(original.persistedId).relPath)
        },
        forgotten = forgotten
      )

    val moving = originals.map(_.persistedId).filter(goesTo.contains)
    val (starts, others) = moving.partition(!comesFrom.contains(_))
    starts.map(chainFrom) ::: others.flatMap(id => Option.unless(written.contains(id))(chainFrom(id)))

  private def isFrom(since: LocalDateTime, time: Option[LocalDateTime]): Boolean = time.exists(!_.isBefore(since))

  private def theOne[A](all: List[A]): Option[List[A]] = Option.when(all.size == 1)(all)

  /**
   * How far a path is from another, the nearest first: by the names at their ends that are the same, as a file keeps its name
   * where a directory above it is renamed, and then by those at their beginnings, as it keeps its directory where it is renamed
   * itself
   */
  private def distance(one: String, other: String): (Int, Int) =
    val (names, others) = (one.split(RelPath.SEPARATOR).toList, other.split(RelPath.SEPARATOR).toList)
    def alike(some: List[String], more: List[String]): Int = some.zip(more).takeWhile(_ == _).size
    (-alike(names.reverse, others.reverse), -alike(names, others))
