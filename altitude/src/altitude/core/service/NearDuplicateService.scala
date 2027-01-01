package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec

import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.dao.AssetDao
import altitude.core.dao.NearDuplicateDao
import altitude.core.dao.NearDuplicateDao.ShownPair
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.LibraryChange
import altitude.core.models.NearDuplicateChoice
import altitude.core.models.NearDuplicateMerge
import altitude.core.models.NearDuplicateMerge.State
import altitude.core.models.NearDuplicatePage
import altitude.core.models.NearDuplicateSet
import altitude.core.models.PublicMetadata
import altitude.core.transactions.TransactionManager
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place

object NearDuplicateService:
  val SETS_PAGE: Int = 300

  private def matchesAmong(pairs: List[ShownPair]): Map[String, Set[String]] =
    pairs
      .flatMap(pair => List(pair.copy.assetId -> pair.other.assetId, pair.other.assetId -> pair.copy.assetId))
      .groupMapReduce(_._1)((_, otherId) => Set(otherId))(_ ++ _)

  private def connected(matches: Map[String, Set[String]]): List[Set[String]] =
    @tailrec def reached(from: Set[String], found: Set[String]): Set[String] =
      if from.isEmpty then found
      else
        val next = from.flatMap(matches) -- found
        reached(next, found ++ next)

    List.unfold(matches.keySet) {
      left =>
        left.headOption.map {
          assetId =>
            val group = reached(Set(assetId), Set(assetId))
            (group, left -- group)
        }
    }

  private def largestFirst(pixels: Long, sizeBytes: Long, assetId: String): (Long, Long, String) = (-pixels, -sizeBytes, assetId)

  private def withCamera(metadata: PublicMetadata)(
      detailOf: (PublicMetadata => Option[String]) => Option[String]): PublicMetadata =
    metadata.copy(
      deviceModel = detailOf(_.deviceModel),
      fNumber = detailOf(_.fNumber),
      focalLength = detailOf(_.focalLength),
      iso = detailOf(_.iso),
      exposureTime = detailOf(_.exposureTime)
    )

  private def merged(kept: Asset, copies: List[Asset]): Asset =
    val all = kept :: copies
    val sorted = copies.filterNot(_.isTriaged)
    val dated = all.find(_.originalCreatedAt.isDefined).getOrElse(kept)
    val positioned = all.find(asset => asset.latitude.isDefined && asset.longitude.isDefined).getOrElse(kept)
    kept.copy(
      folderId = (kept :: sorted ::: copies).map(_.folderId).find(_.nonEmpty).getOrElse(""),
      isTriaged = kept.isTriaged && sorted.isEmpty,
      originalCreatedAt = dated.originalCreatedAt,
      originalCreatedAtSource = dated.originalCreatedAtSource,
      latitude = positioned.latitude,
      longitude = positioned.longitude,
      publicMetadata = withCamera(kept.publicMetadata)(detail => all.flatMap(asset => detail(asset.publicMetadata)).headOption)
    )

  private def restacked(staying: List[Asset], merged: Map[String, Asset], trashed: List[Asset]): List[Asset] =
    def movedTo(assetId: String, from: Asset): Option[Place] = merged.get(assetId).map(Place.of).filter(_ != Place.of(from))
    def placeOf(asset: Asset): Place =
      movedTo(asset.persistedId, asset).orElse(asset.stackPrimaryId.flatMap(movedTo(_, asset))).getOrElse(Place.of(asset))

    val leaving = StackRule.settle(staying, Nil, asset => Some(placeOf(asset))).leaving
    val placed = staying.map {
      asset =>
        val place = placeOf(asset)
        merged
          .getOrElse(asset.persistedId, asset)
          .copy(
            folderId = place.folderId,
            isTriaged = place.isTriaged,
            sequenceId = if asset.isTriaged && !place.isTriaged then None else asset.sequenceId)
    }
    val settled = StackRule.unstacked(placed, leaving)
    val pointers = StackRule.settle(trashed, settled, _ => None).pointers
    settled.map(asset => asset.copy(stackPrimaryId = pointers.getOrElse(asset.persistedId, asset.stackPrimaryId)))

  private val mergedValues: List[State => Any] = List(
    placeIn,
    state => (state.originalCreatedAt, state.originalCreatedAtSource),
    state => (state.latitude, state.longitude),
    _.publicMetadata.deviceModel,
    _.publicMetadata.fNumber,
    _.publicMetadata.focalLength,
    _.publicMetadata.iso,
    _.publicMetadata.exposureTime
  )

  private def placeIn(state: State): Place = Place(state.folderId, state.isTriaged)

  private def isAsMerged(asset: Asset, before: State, after: State): Boolean =
    val now = State.of(asset)
    mergedValues.forall(value => value(before) == value(after) || value(now) == value(after))

  private def takenBack(asset: Asset, before: State, after: State): Asset =
    val now = State.of(asset)
    def former[A](value: State => A): A = if value(now) == value(after) then value(before) else value(now)
    val place = former(placeIn)
    val (createdAt, source) = former(state => (state.originalCreatedAt, state.originalCreatedAtSource))
    val (latitude, longitude) = former(state => (state.latitude, state.longitude))
    asset.copy(
      folderId = place.folderId,
      isTriaged = place.isTriaged,
      stackPrimaryId = if place == placeIn(now) then now.stackPrimaryId else former(_.stackPrimaryId),
      originalCreatedAt = createdAt,
      originalCreatedAtSource = source,
      latitude = latitude,
      longitude = longitude,
      publicMetadata = withCamera(asset.publicMetadata)(detail => former(state => detail(state.publicMetadata)))
    )

class NearDuplicateService(
    txManager: TransactionManager,
    settings: SettingsService,
    assetDao: AssetDao,
    dao: NearDuplicateDao,
    assetService: AssetService,
    folderService: FolderService,
    statsService: StatsService,
    albumService: AlbumService,
    locationService: LocationService,
    customFieldValueService: CustomFieldValueService,
    libraryService: LibraryService,
    sequenceService: SequenceService,
    triageService: TriageService,
    history: LibraryHistoryService):
  import NearDuplicateService.*

  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def sets(after: Option[NearDuplicateSet.Position] = None, limit: Int = SETS_PAGE): NearDuplicatePage =
    txManager.asReadOnly {
      val pairs = shownPairs
      val matches = matchesAmong(pairs)
      val positions = pairs
        .flatMap(_.copies)
        .map(copy => copy.assetId -> NearDuplicateSet.Position(copy.importedAt, copy.assetId))
        .toMap
      val latestFirst = Ordering[NearDuplicateSet.Position].reverse
      val all = connected(matches)
      val rest = all
        .map(assetIds => assetIds.map(positions).max -> assetIds)
        .filter((position, _) => after.forall(latestFirst.gt(position, _)))
        .sortBy(_._1)(using latestFirst)
      val listed = rest.take(limit)
      val copies = dao.getCopies(listed.flatMap(_._2).toSet).map(copy => copy.assetId -> copy).toMap
      NearDuplicatePage(
        listed.map {
          (_, assetIds) =>
            NearDuplicateSet(
              assetIds.toList.map(copies).sortBy(copy => largestFirst(copy.pixels, copy.sizeBytes, copy.assetId)),
              matches.view.filterKeys(assetIds).toMap)
        },
        next = Option.when(rest.size > limit)(listed.last._1),
        total = all.size
      )
    }

  def allSets: List[NearDuplicateSet] = sets(limit = Int.MaxValue).sets

  def count: Int = connected(matchesAmong(txManager.asReadOnly(shownPairs))).size

  def dismiss(sets: List[Set[String]]): LibraryChange.DismissDuplicates =
    txManager.withTransaction {
      history.recordingChange {
        triageService.requireTriage()
        val assetIds = sets.flatten.toSet
        val locked = assetDao.lockCompleted(assetIds)
        val unavailable = assetIds -- locked.map(_.persistedId)
        if unavailable.nonEmpty then throw NotFoundException.selectedAssets(unavailable)
        AssetRules.requireRecycle(locked)
        val marked = sets.map(dao.dismiss).filter(_.nonEmpty)
        val markedIds = assetsOf(marked.flatten.toSet)
        LibraryChange.DismissDuplicates(
          marked,
          versionOf = locked.map(asset => asset.persistedId -> asset.version).filter((assetId, _) => markedIds(assetId)).toMap)
      }
    }

  /** A photo with another version since leaves its pairs dismissed: their scores are of the former picture */
  private[service] def undoDismiss(dismissal: LibraryChange.DismissDuplicates): (Set[String], Boolean) =
    txManager.withTransaction {
      triageService.requireTriage()
      val asMarked = assetDao
        .lockCompleted(dismissal.versionOf.keySet)
        .filter(asset => dismissal.versionOf(asset.persistedId) == asset.version && AssetRules.mayRecycle(asset))
        .map(_.persistedId)
        .toSet
      val pairs = dismissal.sets.flatten.toSet
      val cleared = dao.undismiss(pairs.filter((assetId, otherId) => asMarked(assetId) && asMarked(otherId)))
      (dismissal.versionOf.keySet -- assetsOf(pairs -- cleared), cleared.nonEmpty)
    }

  private def assetsOf(pairs: Set[(String, String)]): Set[String] =
    pairs.flatMap((assetId, otherId) => Set(assetId, otherId))

  def accept(sets: List[NearDuplicateChoice]): NearDuplicateMerge =
    val keptIds = sets.map(_.keepId).toSet
    val trashIds = sets.flatMap(_.trashIds).toSet
    val isEachInOneSet = (keptIds ++ trashIds).size == sets.map(_.trashIds.size + 1).sum

    txManager.withTransaction {
      history.recording[NearDuplicateMerge](merge => history.entryOf(merge.change)) {
        triageService.requireTriage()
        folderService.lockTree()
        val locked = assetService.lockLiveStacks(keptIds ++ trashIds)
        val shown = shownPairs.map(_.copies.map(_.assetId).toSet).toSet
        def isShown(set: NearDuplicateChoice): Boolean =
          set.trashIds.nonEmpty && set.trashIds.forall(assetId => shown(Set(set.keepId, assetId)))
        if !isEachInOneSet || !sets.forall(isShown) then throw IllegalOperationException(Const.Msg.Err.DUPLICATES_CHANGED)

        statsService.lockAll()
        val lockedIds = locked.map(_.persistedId).toSet
        val albumsOf = inverted(albumService.lockMemberships(lockedIds)).withDefaultValue(Set.empty)
        val locationsOf = inverted(locationService.lockMemberships(lockedIds)).withDefaultValue(Set.empty)

        val byId = locked.map(asset => asset.persistedId -> asset).toMap
        val copiesOf = sets.map {
          set =>
            val copies = set.trashIds.toList.map(byId)
            set.keepId -> copies.sortBy(copy => largestFirst(copy.width.toLong * copy.height, copy.sizeBytes, copy.persistedId))
        }.toMap
        val copyIdsOf = copiesOf.view.mapValues(_.map(_.persistedId)).toMap

        val (trashed, staying) = locked.partition(asset => trashIds(asset.persistedId))
        val mergedById = copiesOf.map((keptId, copies) => keptId -> merged(byId(keptId), copies))
        val lacking = customFieldValueService.getLacking(copyIdsOf)
        val written = staying.zip(restacked(staying, mergedById, trashed))
        val changed = written.filter(_ != _)
        AssetRules.requireRecycle(changed.collect {
          case (before, after) if Place.of(before) != Place.of(after) && !keptIds(before.persistedId) => before
        })
        val sorted = changed.filter((before, after) => before.isTriaged && !after.isTriaged).map(_._2)
        write(written, withOtherValues = lacking)
        val recycled = libraryService.recycleFrames(trashIds)

        val missingAlbums = copyIdsOf.map((keptId, copyIds) => keptId -> (copyIds.flatMap(albumsOf).toSet -- albumsOf(keptId)))
        val albums = albumService.addToEach(inverted(missingAlbums))
        val missingLocation = copyIdsOf
          .filter((keptId, _) => locationsOf(keptId).isEmpty)
          .map((keptId, copyIds) => keptId -> copyIds.flatMap(locationsOf).take(1).toSet)
        val locations = locationService.addToEach(inverted(missingLocation))
        val fields = customFieldValueService.copyMissing(copyIdsOf)

        val foldersIntoBrowse = folderService.enterBrowse(sorted.map(_.folderId).toSet)
        val inBrowse = written.map(_._2).filterNot(_.isTriaged).map(_.persistedId).toSet
        val locationsIntoBrowse = locationService.enterBrowse(locationService.getMemberships(inBrowse).keySet)

        logger.info(s"Accepted ${sets.size} Duplicate set(s): ${recycled.recycled.size} copies moved to Trash")
        NearDuplicateMerge(
          keptIds,
          recycle = recycled.change,
          states = changed.map {
            (before, after) => before.persistedId -> (NearDuplicateMerge.State.of(before), NearDuplicateMerge.State.of(after))
          }.toMap,
          albums,
          locations,
          fields,
          foldersIntoBrowse,
          locationsIntoBrowse,
          copyLocations = trashIds.flatMap(locationsOf)
        )
      }
    }

  private[service] def undoAccept(merge: NearDuplicateMerge): (Set[String], Boolean) =
    txManager.withTransaction {
      assetDao.lockSequences()
      folderService.lockTree()
      triageService.requireTriage()
      triageService.endTriageIfOffAfterCommit()

      val formerPrimaries = merge.states.values.flatMap((before, _) => before.stackPrimaryId)
      val live = assetService
        .getAssetsToMove(merge.assetIds ++ merge.states.keySet ++ formerPrimaries, isRecycled = None)
        .filterNot(_.isRecycled)
      val merged = live.filter {
        asset =>
          val assetId = asset.persistedId
          merge.assetIds(assetId) && !merge.recycle.assetIds(assetId) && AssetRules.mayRecycle(asset)
      }
      val mergedIds = merged.map(_.persistedId).toSet

      statsService.lockAll()
      albumService.lockMemberships(mergedIds): Unit
      val lockedLocations = locationService.lockToReturn(merge.locationsIntoBrowse ++ merge.copyLocations)

      val withOtherValues = customFieldValueService.getUndoable(merge.fields, mergedIds)
      val written = live.map(asset => asset.persistedId -> asset).toMap
      val former = live.map {
        asset =>
          val states = merge.states.get(asset.persistedId).filter(_ => mergedIds(asset.persistedId))
          states.fold(asset)(takenBack(asset, _, _))
      }
      val (moving, staying) = former.partition(asset => Place.of(asset) != Place.of(written(asset.persistedId)))
      val sequenceOf = merge.states
        .collect {
          case (assetId, (before, after)) if before.sequenceId != after.sequenceId => before.sequenceId.map(assetId -> _)
        }
        .flatten
        .toMap
      val stamps = sequenceService.stampsOf(sequenceOf, moving)
      val back = StackRule
        .unstacked(moving, StackRule.returning(moving, staying, Place.of))
        .map(asset => asset.copy(sequenceId = stamps.get(asset.persistedId).orElse(asset.sequenceId)))
      val pointers = StackRule.settle(moving, staying, asset => Some(Place.of(asset))).pointers
      val settled =
        back ++ staying.map(asset => asset.copy(stackPrimaryId = pointers.getOrElse(asset.persistedId, asset.stackPrimaryId)))
      write(settled.map(asset => written(asset.persistedId) -> asset), withOtherValues)

      val restored = libraryService.undoRecycle(merge.recycle.assetIds, merge.recycle.recycledAt).restored
      val outOfAlbums = albumService.removeFromEach(merge.albums.view.mapValues(_ & mergedIds).toMap)
      val outOfLocations = locationService.removeFromEach(merge.locations.view.mapValues(_ & mergedIds).toMap)
      val (withFormerValues, isAnyValueBack) = customFieldValueService.undoCopies(merge.fields, mergedIds)

      def isOutOfAll(added: Map[String, Set[String]], removed: Map[String, Set[String]])(assetId: String): Boolean =
        added.forall((id, assetIds) => !assetIds(assetId) || removed(id)(assetId))
      val copiedTo = merge.fields.flatMap(_.assetIds).toSet
      val whollyBack = merged
        .filter(asset => merge.states.get(asset.persistedId).forall(isAsMerged(asset, _, _)))
        .map(_.persistedId)
        .filter(isOutOfAll(merge.albums, outOfAlbums))
        .filter(isOutOfAll(merge.locations, outOfLocations))
        .filter(assetId => !copiedTo(assetId) || withFormerValues(assetId))

      val folders = folderService.returnToTriage(merge.foldersIntoBrowse)
      val locations = locationService.returnLockedToTriage(merge.locationsIntoBrowse, lockedLocations)
      val isOtherUndone = former.exists(asset => asset != written(asset.persistedId)) || isAnyValueBack ||
        (outOfAlbums.values ++ outOfLocations.values).exists(_.nonEmpty) || folders.nonEmpty || locations.nonEmpty
      (restored ++ whollyBack, isOtherUndone)
    }

  private def write(written: List[(Asset, Asset)], withOtherValues: Set[String]): Unit =
    val (rewritten, repointed) = written.partition {
      (before, after) => withOtherValues(before.persistedId) || before.copy(stackPrimaryId = after.stackPrimaryId) != after
    }
    assetDao.setMerged(rewritten.map(_._2))
    assetDao.setStackPrimaries(repointed.filter(_ != _).map((_, after) => after.persistedId -> after.stackPrimaryId).toMap): Unit
    statsService.transition(before = rewritten.map(_._1), after = rewritten.map(_._2))

  private def inverted(of: Map[String, Set[String]]): Map[String, Set[String]] =
    of.toList.flatMap((key, values) => values.map(_ -> key)).groupMap(_._1)(_._2).view.mapValues(_.toSet).toMap

  private def shownPairs: List[ShownPair] =
    val library = settings.library
    if !library.has(Feature.Triage) then Nil
    else
      dao.getShown(library.duplicateMaxDifference).filter {
        pair =>
          pair.copies.forall(AssetRules.mayRecycle) &&
          (library.duplicateMatchRaw || pair.copy.assetType.isRaw == pair.other.assetType.isRaw)
      }
