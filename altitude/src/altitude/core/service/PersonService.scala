package altitude.core.service

import java.sql.SQLException
import java.text.Normalizer

import scala.annotation.tailrec

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.Api
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.dao.FaceDao
import altitude.core.dao.PersonDao
import altitude.core.dao.jdbc.BaseDao.newDuplicateExceptionOrRethrow
import altitude.core.models.Asset
import altitude.core.models.CountedAssets
import altitude.core.models.Face
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.ListedPeople
import altitude.core.models.ListedPerson
import altitude.core.models.Person
import altitude.core.service.filestore.FileStoreService
import altitude.core.transactions.TransactionManager
import altitude.core.util.NameKey
import altitude.core.util.Query
import altitude.core.util.SearchQuery
import altitude.core.util.Util

object PersonService:
  val UNKNOWN_NAME_PREFIX = "Unknown"

  // Trimming leaves no-break spaces at the ends of a name, so the pattern allows spaces there itself
  private val RESERVED_NAME = s"(?iU)\\s*$UNKNOWN_NAME_PREFIX\\s*\\d+\\s*".r

  def normalizedName(name: String): String = NameKey.normalized(name)

  def nameKey(name: String): String = NameKey.of(name)

  def isReservedName(name: String): Boolean = RESERVED_NAME.matches(Normalizer.normalize(name, Normalizer.Form.NFKC))

  val SUGGESTED_PEOPLE = 3

  private val SUGGESTION_CANDIDATES = 20

  private val MERGE_SUGGESTIONS = 5

  private val MERGE_SUGGESTION_CANDIDATES = 200

  private val FACES_COMPARED = 3

  case class ComparedPerson(person: Person, otherFaces: List[Face])

  case class MergeSuggestions(viewed: ComparedPerson, suggested: List[ComparedPerson])

  enum FaceTarget:
    case ExistingPerson(personId: String)
    case Named(name: String)
    case Unknown

  case class AssignablePeople(suggested: List[Person], others: List[Person])

  case class FaceMove(face: Face, source: Person, target: Person, sourceDeleted: Boolean)

  case class FacePersonChange(face: Face, before: Person, after: Person)

  private case class FormerPeople(source: Person, dest: Person, sourceAssetIds: Set[String])

class PersonService(val app: Altitude) extends BaseService[Person]:
  import PersonService.*

  protected val dao: PersonDao = app.DAO.person
  private val faceDao: FaceDao = app.DAO.face

  override protected val txManager: TransactionManager = app.txManager
  private def history: LibraryHistoryService = app.service.libraryHistory

  override def add(objIn: Person): Person =
    throw NotImplementedError("Use the alternate addPerson() method")

  def getPersonById(personId: String): Person =
    txManager.asReadOnly {
      dao.getById(personId)
    }

  def getFaceById(faceId: String): Face =
    txManager.asReadOnly {
      faceDao.getById(faceId)
    }

  def getLiveInRepository(personId: String): Person =
    val live = new Query()
      .add(FieldConst.ID -> personId)
      .add(FieldConst.Person.IS_DELETED -> false)
      .add(FieldConst.Person.IS_BAD_MATCH -> false)
    query(live).records.headOption.getOrElse {
      throw NotFoundException.ofRow(NotFoundException.Row.Person, s"Live person [$personId] not found")
    }

  def getLive(personIds: Set[String]): List[Person] =
    txManager.asReadOnly {
      peopleByIds(personIds, FieldConst.Person.IS_DELETED -> false, FieldConst.Person.IS_BAD_MATCH -> false)
    }

  def addFace(face: Face, asset: Asset, person: Person): Face =
    require(person.persistedId.nonEmpty, "Cannot add a face to an unsaved person object")
    require(asset.persistedId.nonEmpty, "Cannot add a face to an unsaved asset object")

    txManager.withFaceVector[Face] {
      val firstOnAsset = !faceDao.hasFaceOfPerson(asset.persistedId, person.persistedId)

      var persistedFace: Option[Face] = None
      try persistedFace = Some(faceDao.add(face, asset, person))
      catch
        case e: SQLException =>
          throw newDuplicateExceptionOrRethrow(
            e,
            Some(s"Face already exists for person ${person.persistedId} in asset ${asset.persistedId}"))

      if person.numOfFaces == 0 then
        updateById(person.persistedId, Map(FieldConst.Person.COVER_FACE_ID -> persistedFace.get.persistedId))

      if firstOnAsset then increment(person.persistedId, FieldConst.Person.NUM_OF_FACES)
      logger.trace(
        s"Added face [${persistedFace.get.persistedId}] to person [${person.persistedId}] in asset [${asset.persistedId}]")

      persistedFace.get
    }

  def addPerson(person: Person): Person =
    txManager.withTransaction {
      require(person.getFaces.size < 2, "Adding a new person with more than one face is currently not supported")

      val personForUpdate = person.copy(
        numOfFaces = person.getFaces.size
      )

      val added = dao.add(personForUpdate)
      logger.trace(s"Added person [${added.persistedId}]")
      added
    }

  def merge(dest: Person, source: Person, takeSourceName: Boolean = false): Person =
    if source == dest then throw IllegalArgumentException("Cannot merge a person with itself. That's perverse!")

    history.recordingWith[Person, FormerPeople](entryOfMerge)(mergeLocked(dest, source, takeSourceName))

  private def entryOfMerge(merged: Person, former: FormerPeople): Option[LibraryHistoryEntry] =
    val FormerPeople(source, dest, sourceAssetIds) = former
    val changes = changeOf(HistoryProperty.Person, source, dest) ::
      Option.when(merged.name != dest.name)(changeOf(HistoryProperty.Name, dest, merged)).toList
    Some(history.entryFor(HistoryAction.PeopleMerged, sourceAssetIds, List(source, dest).flatMap(_.name), changes))

  private def changeOf(property: HistoryProperty, from: Person, to: Person): HistoryChange =
    HistoryChange(property, from = HistoryValues.of(from.name.get), to = HistoryValues.of(to.name.get))

  private def mergeLocked(dest: Person, source: Person, takeSourceName: Boolean): (Person, FormerPeople) =
    val ids = Set(dest.persistedId, source.persistedId)
    val notLive = ids -- dao.lockAndGetLive(ids)
    if notLive.nonEmpty then
      throw NotFoundException.ofRow(NotFoundException.Row.Person, s"People [${notLive.mkString(",")}] are not live")
    val persistedDest: Person = dao.getById(dest.persistedId)
    val persistedSource: Person = dao.getById(source.persistedId)

    logger.debug(
      s"Merging person [${persistedSource.persistedId}] ${persistedSource.name.get} " +
        s"into [${persistedDest.persistedId}] ${persistedDest.name.get}")

    val sourceAssetIds = faceDao.getLiveAssetIds(persistedSource.persistedId)
    val sharedVideoFaces = faceDao.getFacesOnSharedVideos(persistedDest.persistedId, persistedSource.persistedId)

    val query = new Query().add(FieldConst.Face.PERSON_ID -> persistedSource.persistedId)

    faceDao.updateByQuery(query, Map(FieldConst.Face.PERSON_ID -> persistedDest.persistedId))

    updateById(
      persistedSource.persistedId,
      Map(
        FieldConst.Person.NUM_OF_FACES -> 0,
        FieldConst.Person.IS_DELETED -> true
      )
    )

    keepOneFacePerVideo(sharedVideoFaces, persistedDest, persistedSource)

    val takenName: Option[String] =
      if (!persistedDest.isNamed || takeSourceName) && persistedSource.isNamed then persistedSource.name
      else None

    val recountQuery = new SearchQuery(
      params = Map(FieldConst.Asset.IS_RECYCLED -> false),
      personIds = Set(persistedDest.persistedId),
      showsHidden = true
    )

    val mergedFaceCount = app.service.librarySearch.count(recountQuery)

    val nameFields: Map[String, Any] = takenName match
      case Some(name) =>
        logger.debug(s"Person [${persistedDest.persistedId}] takes the name [$name] of the merged person")
        Map(
          FieldConst.Person.NAME -> name,
          FieldConst.Person.NAME_KEY -> PersonService.nameKey(name),
          FieldConst.Person.IS_NAMED -> true
        )
      case None => Map.empty

    val coverFields: Map[String, Any] =
      if persistedDest.coverFaceId.nonEmpty then Map.empty
      else
        val sourceCover = dao
          .getById(persistedSource.persistedId)
          .coverFaceId
          .flatMap(faceId => faceDao.getByIds(Set(faceId)).headOption)
          .filter(face => face.personId.contains(persistedDest.persistedId) && !isInTheTrash(face))
        val cover = sourceCover.orElse(faceDao.getBestCoverCandidate(persistedDest.persistedId))
        logger.debug(
          s"Person [${persistedDest.persistedId}], who has no cover, takes [${cover.map(_.persistedId).getOrElse("none")}]")
        Map(FieldConst.Person.COVER_FACE_ID -> cover.map(_.persistedId))

    updateById(persistedDest.persistedId, Map(FieldConst.Person.NUM_OF_FACES -> mergedFaceCount) ++ nameFields ++ coverFields)

    (dao.getById(persistedDest.persistedId), FormerPeople(persistedSource, persistedDest, sourceAssetIds))

  private def keepOneFacePerVideo(faces: List[Face], dest: Person, source: Person): Unit =
    faces.groupBy(_.assetId.get).foreach {
      case (videoId, videoFaces) =>
        val survivor = videoFaces.maxBy(face => (face.quality, face.personId.contains(dest.persistedId)))
        val lost = videoFaces.filterNot(_.persistedId == survivor.persistedId)

        lost.foreach {
          face =>
            logger.debug(
              s"Face [${face.persistedId}] loses to face [${survivor.persistedId}] in video [$videoId] on a merge; deleted")
            faceDao.deleteById(face.persistedId)
        }
        List(dest, source).filter(person => lost.exists(face => person.coverFaceId.contains(face.persistedId))).foreach {
          person => updateById(person.persistedId, Map(FieldConst.Person.COVER_FACE_ID -> survivor.persistedId))
        }
        txManager.afterCommit(purgeLostFaceFiles(lost))
    }

  def getPersonFaces(personId: String, limit: Int = 50): List[Face] =
    txManager.asReadOnly {
      faceDao.getTopFaces(personId, limit)
    }

  def recycleFacesForAssets(assetIds: Set[String]): Unit =
    logger.trace(s"Recycling the faces of assets: ${Util.inBrief(assetIds)}")

    txManager.withTransaction {
      lockAssetPeople(assetIds): Unit
      dao.recycleFacesForAssets(assetIds)
    }

  def deleteAssetFaces(assetId: String): List[Face] =
    txManager.withTransaction {
      moveCoversOff(Set(assetId))
      recycleFacesForAssets(Set(assetId))
      val faces = faceDao.getAllAssetFaces(assetId)
      faceDao.deleteByQuery(new Query().add(FieldConst.Face.ASSET_ID -> assetId)): Unit
      faces
    }

  def restoreFacesForAssets(assetIds: Set[String]): Unit =
    logger.trace(s"Restoring the faces of assets: ${Util.inBrief(assetIds)}")

    txManager.withTransaction {
      lockAssetPeople(assetIds): Unit
      dao.restoreFacesForAssets(assetIds)
    }

  def getAssetFaces(assetId: String): List[Face] =
    txManager.asReadOnly {
      faceDao.getAssetFaces(assetId)
    }

  def getFacesOfAssets(assetIds: Set[String]): List[Face] =
    txManager.asReadOnly {
      faceDao.getFacesOfAssets(assetIds)
    }

  def getPeopleForAsset(assetId: String): List[Person] =
    txManager.asReadOnly {
      peopleOf(getAssetFaces(assetId))
    }

  def getAssetFacesWithPeople(assetId: String): List[(Face, Person)] =
    txManager.asReadOnly {
      val faces = faceDao.getAllAssetFaces(assetId)
      val peopleById = peopleOf(faces).map(person => person.persistedId -> person).toMap
      faces.map(face => face -> peopleById(face.personId.get))
    }

  def deletePeopleWithoutFaces(personIds: Set[String]): Set[String] = deleteFaceless(personIds, keepNamed = false)

  def deleteUnnamedPeopleWithoutFaces(personIds: Set[String]): Set[String] = deleteFaceless(personIds, keepNamed = true)

  private def deleteFaceless(personIds: Set[String], keepNamed: Boolean): Set[String] =
    txManager.withTransaction {
      lockLive(personIds): Unit
      val deleted = dao.deleteFaceless(personIds, keepNamed)
      if deleted.nonEmpty then logger.debug(s"Deleted people left without faces [${deleted.mkString(",")}]")
      deleted
    }

  def lockLive(personIds: Set[String]): Set[String] =
    txManager.withTransaction(dao.lockAndGetLive(personIds))

  def lockAssetPeople(assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      @tailrec
      def locked(): Set[String] =
        val (held, now) = txManager.undoingIf {
          val held = dao.lockAssetPeople(assetIds)
          (held, dao.getAssetPeople(assetIds))
        } { case (held, now) => !now.subsetOf(held) }

        if now.subsetOf(held) then held
        else
          logger.debug(s"Faces of assets (${Util.inBrief(assetIds)}) changed hands while their people were locked; locking again")
          locked()

      locked()
    }

  def purgeFaceFiles(faces: List[Face]): Unit =
    FileStoreService.deleteEach(faces) {
      face =>
        logger.trace(s"Removing the image of face [${face.persistedId}]")
        app.service.fileStore.purgeFaceById(face.persistedId)
    }

  def discardFaceFiles(faces: List[Face]): Unit = FileStoreService.deleteOrLog(purgeFaceFiles(faces))

  def purgeLostFaceFiles(faces: List[Face]): Unit =
    if faces.nonEmpty then app.service.purgePipeline.onceReleased(discardFaceFiles(faces))

  def moveCoversOff(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      coversMovedOff(assetIds): Unit
    }

  def moveCoversOffRecoverable(assetIds: Set[String]): Int =
    txManager.withTransaction {
      keepingCoversMovedOff(dao.coveredRecoverable().intersect(assetIds))(app.service.asset.lockRecoverableAmong)
    }

  def moveCoversOffInTrash(assetIds: Set[String]): Int =
    txManager.withTransaction {
      keepingCoversMovedOff(dao.coveredInTrash().intersect(assetIds))(app.service.asset.getAssetsToRestore)
    }

  private def keepingCoversMovedOff(covered: Set[String])(lock: Set[String] => List[Asset]): Int =
    val still = if covered.isEmpty then covered else lock(covered).map(_.persistedId).toSet
    dao.keepMovedCovers(coversMovedOff(still))
    still.size

  def takeMovedCovers(assetIds: Set[String]): List[PersonDao.MovedCover] =
    txManager.withTransaction {
      dao.takeMovedCovers(assetIds)
    }

  def restoreCovers(assetIds: Set[String], moved: List[PersonDao.MovedCover]): Unit =
    if assetIds.isEmpty then return

    txManager.withTransaction {
      val personIds = dao.lockAndGetLive(dao.getAssetPeople(assetIds) ++ moved.map(_.personId))
      val people = peopleByIds(personIds).map(person => person.persistedId -> person).toMap
      val faces =
        if moved.isEmpty then Map.empty[String, Face]
        else
          faceDao
            .query(Query.withIds(moved.map(_.faceId).toSet))
            .records
            .map(face => face.persistedId -> face)
            .toMap
      val givenBack = for
        move <- moved
        person <- people.get(move.personId)
        face <- faces.get(move.faceId)
        if person.coverFaceId.forall(move.givenFaceId.contains) && face.personId.contains(person.persistedId) &&
          !isInTheTrash(face)
      yield move
      for move <- givenBack do
        logger.debug(s"Cover of person [${move.personId}] is face [${move.faceId}] again, as its asset is back")
        updateById(move.personId, Map(FieldConst.Person.COVER_FACE_ID -> move.faceId))

      val back = givenBack.map(_.personId).toSet
      for
        person <- people.values
        if person.coverFaceId.isEmpty && !back.contains(person.persistedId)
        cover <- faceDao.getBestCoverCandidate(person.persistedId)
      do
        logger.debug(s"Person [${person.persistedId}], who has no cover, takes face [${cover.persistedId}] as an asset is back")
        updateById(person.persistedId, Map(FieldConst.Person.COVER_FACE_ID -> cover.persistedId))
    }

  private def coversMovedOff(assetIds: Set[String]): List[PersonDao.MovedCover] =
    if assetIds.isEmpty then return Nil

    lockAssetPeople(assetIds): Unit
    val moves = dao.coverMoves(assetIds)
    for move <- moves do
      logger.debug(
        s"Cover of person [${move.personId}] moves off face [${move.faceId}] to [${move.givenFaceId.getOrElse("none")}]")
    dao.moveCovers(moves)
    moves

  def getAllAssetFaces(assetId: String): List[Face] =
    txManager.asReadOnly {
      faceDao.getAllAssetFaces(assetId)
    }

  def getAssetFacesForDetail(assetId: String): List[(Face, Person)] =
    txManager.asReadOnly {
      getAssetFacesWithPeople(assetId)
        .filterNot { case (_, person) => person.isBadMatch }
        .sortBy { case (face, _) => (face.frameTimeMs.getOrElse(0L), face.x1) }
    }

  def getAssignable: List[Person] =
    txManager.asReadOnly {
      dao.getAssignable
    }

  def suggestedPeople(faceId: String): List[Person] =
    txManager.withFaceVectorReadOnly {
      suggestedFor(faceDao.getById(faceId))
    }

  private def suggestedFor(face: Face): List[Person] =
    val distanceThreshold = app.settings.library.faceRecognitionCosineDistanceThreshold
    val faceId = face.persistedId

    val features = faceDao.getFeatures(faceId).getOrElse(throw NotFoundException(s"Face [$faceId] not found"))
    val nearest = faceDao.searchNearestFacesOfOthers(features, face.personId.get, SUGGESTION_CANDIDATES, distanceThreshold)
    val personIds = nearest.map(_.personId.get).distinct.take(SUGGESTED_PEOPLE)
    val people = peopleByIds(personIds.toSet).map(person => person.persistedId -> person).toMap
    logger.trace(s"Face [$faceId]: ${personIds.size} suggested people among ${nearest.size} nearest Faces")
    personIds.map(people)

  def assignablePeople(faceId: Option[String]): AssignablePeople =
    txManager.withFaceVectorReadOnly {
      val face = faceId.map(faceDao.getById)
      val suggested = face.fold(List.empty[Person])(suggestedFor)
      val leftOut = suggested.map(_.persistedId).toSet ++ face.map(_.personId.get)
      AssignablePeople(suggested, getAssignable.filterNot(person => leftOut.contains(person.persistedId)))
    }

  def mergeSuggestions(personId: String): MergeSuggestions =
    txManager.withVectorSearch(MERGE_SUGGESTION_CANDIDATES) {
      val person = peopleByIds(Set(personId), FieldConst.Person.IS_DELETED -> false).headOption
        .getOrElse(throw NotFoundException.ofRow(NotFoundException.Row.Person, s"Person [$personId] not found"))
      val suggested =
        if person.isHidden || person.isBadMatch then Nil
        else faceDao.getAverageFaces(Set(personId)).get(personId).fold(Nil)(mergeSuggestionsFor(person, _))

      MergeSuggestions(compared(person), suggested.map(compared))
    }

  private def mergeSuggestionsFor(person: Person, averageFace: Array[Float]): List[Person] =
    val nearest = faceDao.searchNearestMergeableFaces(averageFace, person, MERGE_SUGGESTION_CANDIDATES)
    val candidates = faceDao.getAverageFaces(nearest.map(_.personId.get).toSet)
    val suggested = FaceRecognitionService.mergeSuggestions(
      averageFace,
      candidates,
      app.settings.library.faceSuggestionCosineDistanceThreshold,
      MERGE_SUGGESTIONS)
    logger.debug(s"Person [${person.persistedId}]: ${suggested.size} merge suggestions among ${candidates.size} people")

    val people = peopleByIds(suggested.toSet).map(other => other.persistedId -> other).toMap
    suggested.map(people)

  private def compared(person: Person): ComparedPerson =
    val best = getPersonFaces(person.persistedId, limit = FACES_COMPARED)
    ComparedPerson(person, best.filterNot(face => person.coverFaceId.contains(face.persistedId)).take(FACES_COMPARED - 1))

  def markAsDistinct(personId: String, otherId: String): Unit =
    if personId == otherId then throw ValidationException(C.Msg.Err.DISTINCT_FROM_THEMSELVES)

    val isNew = history.recording[Boolean](entryOfPair(HistoryAction.PeopleKeptApart, personId, otherId)) {
      val pair = Set(personId, otherId)
      (pair -- lockLive(pair)).foreach {
        gone => throw NotFoundException.ofRow(NotFoundException.Row.Person, s"Live person [$gone] not found")
      }
      dao.addDistinct(personId, otherId)
    }
    if isNew then logger.info(s"People [$personId] and [$otherId] are kept as different")

  def unmarkAsDistinct(personId: String, otherId: String): Unit =
    val isGone = history.recording[Boolean](entryOfPair(HistoryAction.PeopleNoLongerKeptApart, personId, otherId)) {
      dao.deleteDistinct(personId, otherId)
    }
    if isGone then logger.info(s"People [$personId] and [$otherId] are no longer kept as different")

  private def entryOfPair(action: HistoryAction, personId: String, otherId: String)(
      isChanged: Boolean): Option[LibraryHistoryEntry] =
    Option.when(isChanged)(history.entryNaming(action, List(personId, otherId).flatMap(dao.getById(_).name)*))

  def moveFace(faceId: String, target: FaceTarget): FaceMove =
    history.recording[FaceMove](entryOfMove(target)) {
      val sourceId = faceToCorrect(faceId).personId.get
      val targetId = target match
        case FaceTarget.ExistingPerson(personId) => personId
        case FaceTarget.Named(name) => personIdForName(name)
        case FaceTarget.Unknown => addPerson(Person()).persistedId
      if targetId == sourceId then throw ValidationException(C.Msg.Err.FACE_ALREADY_THEIRS)

      val liveIds = dao.lockAndGetLive(Set(sourceId, targetId))
      if !liveIds.contains(targetId) then throw NotFoundException.forUser("Selected person unavailable.")
      val (face, asset) = lockedFace(faceId, sourceId)
      val assetId = asset.persistedId
      val source = dao.getById(sourceId)
      val targetBefore = dao.getById(targetId)

      val rival: Option[Face] =
        if asset.assetType.mediaType != "video" then None
        else faceDao.getAllAssetFaces(assetId).filter(_.personId.contains(targetId)).sortBy(-_.quality).headOption

      rival match
        case Some(kept) if kept.quality >= face.quality =>
          logger.debug(s"Face [$faceId] loses to face [${kept.persistedId}] of person [$targetId] in video [$assetId]; deleted")
          faceDao.deleteById(face.persistedId)
          txManager.afterCommit(purgeLostFaceFiles(List(face)))
          val (sourceAfter, sourceDeleted) = settleAfterFaceLeft(face, source)
          FaceMove(face, sourceAfter, dao.getById(targetId), sourceDeleted)
        case _ =>
          val targetHadAsset = rival.isDefined || faceDao.hasFaceOfPerson(assetId, targetId)
          faceDao.updateById(face.persistedId, Map(FieldConst.Face.PERSON_ID -> targetId))

          val (sourceAfter, sourceDeleted) = settleAfterFaceLeft(face, source)

          rival.foreach {
            worse =>
              logger.debug(
                s"Face [${worse.persistedId}] of person [$targetId] loses to face [$faceId] in video [$assetId]; deleted")
              faceDao.deleteById(worse.persistedId)
              txManager.afterCommit(purgeLostFaceFiles(List(worse)))
              settleAfterFaceLeft(worse, targetBefore, successor = Some(face)): Unit
          }

          if !targetHadAsset then increment(targetId, FieldConst.Person.NUM_OF_FACES)
          if targetBefore.coverFaceId.isEmpty then updateById(targetId, Map(FieldConst.Person.COVER_FACE_ID -> face.persistedId))
          logger.debug(s"Moved face [$faceId] from person [$sourceId] to [$targetId]; source deleted: $sourceDeleted")
          FaceMove(face, sourceAfter, dao.getById(targetId), sourceDeleted)
    }

  private def entryOfMove(target: FaceTarget)(move: FaceMove): Option[LibraryHistoryEntry] =
    val (action, named) = target match
      case FaceTarget.Unknown => (HistoryAction.FaceMatchRemoved, List(move.source))
      case _ => (HistoryAction.FaceMoved, List(move.source, move.target))
    val change = changeOf(HistoryProperty.Person, move.source, move.target)
    Some(history.entryFor(action, move.face.assetId.toSet, named.flatMap(_.name), List(change)))

  def nameFacePerson(faceId: String, personId: String, name: String): FacePersonChange =
    txManager.withTransaction {
      dao.lockName(nameKey(name))
      val (face, person) = lockedNamelessFacePerson(faceId, personId, Set.empty)
      val named = updateName(person, name)
      logger.debug(s"Person [$personId] of face [$faceId] named [${named.name.get}], formerly [${person.name.get}]")
      FacePersonChange(face, person, named)
    }

  def mergeFacePerson(faceId: String, personId: String, destId: String): FacePersonChange =
    if destId == personId then throw ValidationException(C.Msg.Err.FACE_ALREADY_THEIRS)

    txManager.withTransaction {
      val (face, source) = lockedNamelessFacePerson(faceId, personId, Set(destId))
      val dest = dao.getById(destId)
      if !dest.isNamed then throw ValidationException(C.Msg.Err.MERGE_INTO_NAMELESS)

      logger.debug(s"Merging person [$personId] of face [$faceId] into [$destId]")
      FacePersonChange(face, source, merge(dest, source))
    }

  private def lockedNamelessFacePerson(faceId: String, personId: String, others: Set[String]): (Face, Person) =
    val ids = others + personId
    val notLive = ids -- dao.lockAndGetLive(ids)
    if notLive.nonEmpty then
      logger.debug(s"Correction of face [$faceId] refused: people [${notLive.mkString(",")}] are not live")
      throw NotFoundException.forUser(if notLive.contains(personId) then C.Msg.Err.PERSON_GONE else C.Msg.Err.MERGE_DEST_GONE)

    val (face, _) = lockedFace(faceId, personId)
    val person = dao.getById(personId)
    if person.isNamed then
      logger.debug(s"Person [$personId] of face [$faceId] has a name by now: [${person.name.get}]")
      throw IllegalOperationException(C.Msg.Err.FACE_PERSON_NAMED_SINCE)
    (face, person)

  private def lockedFace(faceId: String, personId: String): (Face, Asset) =
    val face = faceToCorrect(faceId)
    if !face.personId.contains(personId) then
      logger.debug(s"Face [$faceId] is no longer person [$personId]'s")
      throw NotFoundException.forUser(C.Msg.Err.FACE_GONE)
    val asset: Asset = app.service.asset.getById(face.assetId.get)
    if asset.isRecycled then throw IllegalOperationException(C.Msg.Err.FACE_OF_RECYCLED_ASSET)
    (face, asset)

  private def faceToCorrect(faceId: String): Face =
    try faceDao.getById(faceId)
    catch
      case _: NotFoundException =>
        logger.debug(s"Face [$faceId] to correct is gone")
        throw NotFoundException.forUser(C.Msg.Err.FACE_GONE)

  private def personIdForName(name: String): String =
    val normalized = validName(name)

    val key = nameKey(normalized)
    dao.lockName(key)
    dao.getLiveByNameKey(key) match
      case Some(holder) => holder.persistedId
      case None =>
        val created = addPerson(Person(name = Some(normalized)))
        logger.debug(s"Created person [${created.persistedId}] named [$normalized] for a moved face")
        created.persistedId

  private def settleAfterFaceLeft(face: Face, person: Person, successor: Option[Face] = None): (Person, Boolean) =
    val personId = person.persistedId
    if !faceDao.hasFaceOfPerson(face.assetId.get, personId) then increment(personId, FieldConst.Person.NUM_OF_FACES, -1)

    if person.coverFaceId.contains(face.persistedId) then
      val cover = successor.orElse(faceDao.getBestCoverCandidate(personId))
      updateById(personId, Map(FieldConst.Person.COVER_FACE_ID -> cover.map(_.persistedId)))

    val deleted = deletePeopleWithoutFaces(Set(personId)).nonEmpty
    (if deleted then person else dao.getById(personId), deleted)

  private def peopleOf(faces: List[Face]): List[Person] = peopleByIds(faces.map(_.personId.get).toSet)

  private def peopleByIds(personIds: Set[String], conditions: (String, Any)*): List[Person] =
    if personIds.isEmpty then Nil
    else dao.query(new Query(params = Map(FieldConst.ID -> Query.IN(personIds.toSet[Any]))).add(conditions*)).records

  def setFaceAsCover(personId: String, faceId: String): Person =
    history.recordingWith[Person, Option[LibraryHistoryEntry]]((_, entry) => entry) {
      dao.lockAndGetLive(Set(personId)): Unit
      val former = dao.getById(personId)

      val stored = faceDao.getById(faceId)
      if !stored.personId.contains(personId) then
        logger.debug(s"Refusing face [$faceId] of person [${stored.personId.get}] as the cover of person [$personId]")
        throw ValidationException(C.Msg.Err.COVER_FACE_NOT_THEIRS)

      if isInTheTrash(stored) then
        logger.debug(s"Refusing face [$faceId] as a cover: its asset [${stored.assetId.get}] is in the Trash")
        throw ValidationException(C.Msg.Err.COVER_FACE_IN_TRASH)

      logger.debug(s"Setting the cover of person [$personId] to face [$faceId]")
      updateById(personId, Map(FieldConst.Person.COVER_FACE_ID -> faceId))
      val entry = Option.unless(former.coverFaceId.contains(faceId))(
        history.entryFor(HistoryAction.CoverChosen, stored.assetId.toSet, former.name.toList))
      (dao.getById(personId), entry)
    }

  private def isInTheTrash(face: Face): Boolean =
    val recycled = new Query().add(FieldConst.ID -> face.assetId.get).add(FieldConst.Asset.IS_RECYCLED -> true)
    app.service.asset.queryAll(recycled).nonEmpty

  def updateName(person: Person, newName: String): Person =
    val name = validName(newName)

    txManager.withTransaction {
      dao.lockName(nameKey(name))
      recordingOf(person)(former => history.entryOfRename(HistoryAction.PersonNamed, former.name.get, name)) {
        logger.debug(s"Renaming person [${person.persistedId}] to [$name]")
        updateById(
          person.persistedId,
          Map(
            FieldConst.Person.NAME -> name,
            FieldConst.Person.NAME_KEY -> PersonService.nameKey(name),
            FieldConst.Person.IS_NAMED -> true
          ))

        person.copy(name = Some(name), isNamed = true)
      }
    }

  private def recordingOf(person: Person)(describe: Person => Option[LibraryHistoryEntry])(change: => Person): Person =
    history.recordingWith[Person, Option[Person]]((_, former) => former.flatMap(describe)) {
      val former = dao.lockAndGetLive(Set(person.persistedId)).headOption.map(dao.getById)
      (change, former)
    }

  private def validName(name: String): String =
    val (min, max) = (Api.Constraints.MIN_NAME_LENGTH, Api.Constraints.MAX_NAME_LENGTH)
    val normalized = Validators.validName(name, Api.Field.Person.NAME, maxLength = max, minLength = min)

    if isReservedName(normalized) then
      logger.debug(s"Refusing the reserved name [$normalized]")
      throw Validators.refusal(Api.Field.Person.NAME, C.Msg.Err.RESERVED_PERSON_NAME)
    normalized

  def getLiveByNameKey(name: String): Option[Person] =
    txManager.asReadOnly {
      dao.getLiveByNameKey(PersonService.nameKey(name))
    }

  def setVisibility(person: Person, isHidden: Boolean): Person =
    val action = if isHidden then HistoryAction.PersonHidden else HistoryAction.PersonShown
    recordingOf(person)(former => Option.when(former.isHidden != isHidden)(history.entryNaming(action, former.name.get))) {
      logger.debug(s"Setting person [${person.persistedId}] hidden to [$isHidden]")
      updateById(person.persistedId, Map(FieldConst.Person.IS_HIDDEN -> isHidden))
      person.copy(isHidden = isHidden)
    }

  def markAsBadMatch(person: Person): Person =
    recordingOf(person)(former => Some(history.entryNaming(HistoryAction.MarkedAsBadMatch, former.name.get))) {
      logger.debug(s"Marking person [${person.persistedId}] as a bad match")
      updateById(person.persistedId, Map(FieldConst.Person.IS_BAD_MATCH -> true))
      person.copy(isBadMatch = true)
    }

  def getAll: List[Person] =
    txManager.asReadOnly {
      dao.getAll.values.toList
    }

  def getInBuckets(buckets: Set[String]): List[Person] =
    txManager.asReadOnly {
      dao.getInBuckets(buckets)
    }

  def getListedInBuckets(buckets: Set[String], showTriaged: Boolean): ListedPeople =
    txManager.asReadOnly {
      val people = dao.getInBuckets(buckets)
      val listed = listedOf(people, CountedAssets.inBrowse(showTriaged))
      ListedPeople(listed, leftOffByTriage = people.nonEmpty && listed.isEmpty)
    }

  def getListedSearchable(counted: CountedAssets): List[ListedPerson] =
    txManager.asReadOnly {
      val searchable = new Query().add(
        FieldConst.Person.IS_NAMED -> true,
        FieldConst.Person.IS_HIDDEN -> false,
        FieldConst.Person.IS_DELETED -> false,
        FieldConst.Person.IS_BAD_MATCH -> false)
      listedOf(dao.query(searchable).records, counted)
    }

  private def listedOf(people: List[Person], counted: CountedAssets): List[ListedPerson] =
    val triagedCounts = if counted == CountedAssets.All then Map.empty[String, Int] else dao.getTriagedAssetCounts
    def triagedOf(person: Person): Int = triagedCounts.getOrElse(person.persistedId, 0)
    people
      .map {
        person =>
          val count = counted match
            case CountedAssets.All => person.numOfFaces
            case CountedAssets.Sorted => person.numOfFaces - triagedOf(person)
            case CountedAssets.Triaged => triagedOf(person)
          ListedPerson(person, count)
      }
      .filter(_.visibleCount > 0)

  def parseBuckets(csv: String): Set[String] =
    csv.split(",").map(_.trim).filter(_.nonEmpty).toSet
