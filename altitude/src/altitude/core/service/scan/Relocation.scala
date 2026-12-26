package altitude.core.service.scan

import java.time.LocalDateTime

import scala.collection.mutable

import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState
import altitude.core.util.NameKey
import altitude.core.util.RelPath

case class Relocation(files: List[ExternalFile], moves: List[Relocation.Move], forgotten: List[ExternalFile])

object Relocation:
  case class Move(assetId: String, from: String, to: String)

  private val NO_TIME = 0L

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

    val goesTo = mutable.Map[String, ExternalFile]()
    val taken = mutable.Set[String]()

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
    lazy val freeByPath = free.filter(_.state != ExternalFileState.Final).groupBy(file => NameKey.of(file.relPath))
    left(gone).foreach {
      file => theOne(freeByPath.getOrElse(NameKey.of(file.relPath), Nil).filter(isNewSinceGone(file))).foreach(give(file, _))
    }

    val byId = originals.map(file => file.persistedId -> file).toMap
    val comesFrom = mutable.Map.from(goesTo.map((from, to) => to.persistedId -> from))
    evicted.foreach {
      file =>
        val end = Iterator.iterate(file.persistedId)(comesFrom).find(!comesFrom.contains(_)).get
        goesTo(file.persistedId) = byId(end)
        comesFrom(end) = file.persistedId
    }

    def placed(place: ExternalFile, original: ExternalFile): ExternalFile =
      val linked = place.copy(
        assetId = original.assetId,
        checksum = original.checksum,
        newChecksum = None,
        isSamePicture = None,
        acceptedChecksum = None,
        attempts = 0,
        createdAt = original.createdAt,
        changedAt = None,
        maybeSeenAt = None
      )
      if place.goneAt.isDefined then
        linked.copy(
          state = ExternalFileState.Indexed,
          sizeBytes = sizeOf(original),
          modifiedAt = NO_TIME,
          volume = original.volume,
          goneAt = Some(now),
          changedAt = original.changedAt)
      else if place.content == original.checksum then linked.copy(state = ExternalFileState.Indexed)
      else
        val isSamePicture = original.isSamePicture.filter(_ => place.content == original.newChecksum)
        linked.copy(
          state = ExternalFileState.Changed,
          newChecksum = place.content,
          isSamePicture = isSamePicture,
          volume = original.volume,
          acceptedChecksum = original.acceptedChecksum,
          changedAt = original.changedAt.orElse(Some(now))
        )

    def freed(file: ExternalFile): ExternalFile =
      file.copy(
        assetId = None,
        state = ExternalFileState.Seen,
        checksum = file.content,
        newChecksum = None,
        isSamePicture = None,
        acceptedChecksum = None,
        attempts = 0,
        createdAt = file.foundAt,
        changedAt = None
      )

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

  private def distance(one: String, other: String): (Int, Int) =
    val (names, others) = (one.split(RelPath.SEPARATOR).toList, other.split(RelPath.SEPARATOR).toList)
    def alike(some: List[String], more: List[String]): Int = some.zip(more).takeWhile(_ == _).size
    (-alike(names.reverse, others.reverse), -alike(names, others))
