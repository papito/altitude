package altitude.core.integration

import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.nio.file.Files
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.AssetWork
import altitude.core.models.BatchCounts
import altitude.core.models.CountedAssets
import altitude.core.models.EditRecipe
import altitude.core.models.Face
import altitude.core.models.FieldType
import altitude.core.models.Folder
import altitude.core.models.Person
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskState
import altitude.core.models.UserMetadata
import altitude.core.models.UserMetadataField
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.service.EditRenderService
import altitude.core.service.PersonService.FaceTarget
import altitude.core.util.BoundingBox
import altitude.core.util.GroupBy
import altitude.core.util.Query
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SortDirection

/**
 * What a Recoverable asset is while its file may still come back: out of every read of the Library, as if it were gone, while
 * what the Library holds of it is kept for its return.
 */
@DoNotDiscover class RecoverableAssetTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories
  with WholeSearches {

  private def library = testApp.service.library
  private def people = testApp.service.person
  private def search = testApp.service.search

  /** The view a read is of: the assets it may show are those out of the Trash, in the Trash, or in Triage */
  private enum View {
    case Browse, Trash, Triage
  }

  /** A read of the Library, of one view: the IDs of the assets it shows, or how many it counts */
  sealed private trait Read {
    def name: String
    def view: View
  }

  private case class Shows(name: String, view: View = View.Browse)(val ids: () => Set[String]) extends Read

  private case class Counts(name: String, view: View = View.Browse)(val count: () => Long) extends Read

  /** A read by the ID of an asset or of one of its Faces, which throws `NotFoundException` for an unknown ID */
  private case class ById(name: String)(val read: Held => Any)

  /** What a write does with a Recoverable asset that it is handed */
  private enum Handles {

    /** It names the asset or its Face, and refuses the ID as unknown (`NotFoundException`) */
    case Refuses

    /** It takes a set, or finds what to write by the asset, and returns what it does when there is nothing to write */
    case LeavesOut(answer: Any)
  }

  /** A write that a Recoverable asset could reach, by its ID, its Face's or in a set, and what it does with one */
  private case class Write(name: String, handles: Handles)(val write: () => Any)

  /**
   * An External asset with what only it has: its folder, album and Location, the named Person whose Face on it is their only one,
   * that Face, and the word of its file name
   */
  private case class Held(asset: Asset, word: String, album: String, location: String, person: String, face: String) {
    def id: String = asset.persistedId
  }

  private val byFilename = List(SearchSort(FieldConst.Asset.FILENAME, SortDirection.ASC))
  private val world = BoundingBox(-85, -180, 85, 180)

  private def browse: SearchQuery = new SearchQuery(params = BROWSE, rpp = 50)
  private def trash: SearchQuery = new SearchQuery(params = TRASH, rpp = 50)
  private def idsOf(assets: List[Asset]): Set[String] = assets.map(_.persistedId).toSet

  /** Every folder of the tree, below the root too */
  private def flattened(folder: Folder): List[Folder] = folder :: folder.children.flatMap(flattened)

  /** The cover each of the people has now, by the Person */
  private def coversOf(personIds: List[String]): Map[String, Option[String]] =
    personIds.map(personId => personId -> people.getById(personId).coverFaceId).toMap

  /**
   * The rows of the repository that name any of the IDs, by table, with the stats, as text: what a write of an asset, of its
   * Faces or of their people could change, a row it adds for them included
   */
  private def rowsNaming(ids: Set[String]): Map[String, List[String]] =
    testContext.rowsOf(testContext.repository).map {
      (table, rows) => table -> (if table == "stats" then rows else rows.filter(row => ids.exists(row.contains)))
    }

  /** The asset of the ID as stored, read whatever it is, a Recoverable asset too */
  private def storedAsset(id: String): Asset = assets.queryAll(new Query().add(FieldConst.ID -> id)).records.head

  /** The Person who has the Face now, read by hand-written SQL, as no read of the app may show a Recoverable asset's Face */
  private def personOf(face: Face): String =
    testApp.txManager.asReadOnly(query("SELECT person_id FROM face WHERE id = ?", face.persistedId)).head("person_id").toString

  /**
   * Every read that could show a Recoverable asset, by what it shows of the `external` assets, or of the Trash. A read of what
   * belongs to one asset alone (its folder, album, Location, Person, cover, word or place on the map) shows each asset for which
   * it finds anything. A new read of a list, a count or a search of the Library goes here.
   */
  private def reads(external: List[Held], allIds: Set[String]): List[Read] = {
    def whose(found: Set[String], of: Held => String): Set[String] =
      external.filter(held => found.contains(of(held))).map(_.id).toSet
    def showing(query: Held => SearchQuery): Set[String] =
      external.filter(held => idsOf(testApp.service.librarySearch.search(query(held)).records).contains(held.id)).map(_.id).toSet
    def grouped(by: GroupBy): Set[String] = {
      val query = new SearchQuery(params = BROWSE, rpp = 50, searchSort = byFilename, grouping = Some(SearchGrouping(by)))
      idsOf(testApp.service.librarySearch.searchGrouped(query).assets)
    }
    List[Read](
      Shows("Browse's results")(() => idsOf(testApp.service.librarySearch.search(browse).records)),
      Counts("Browse's count")(() => testApp.service.librarySearch.count(browse).toLong),
      Counts("Browse's capped count")(() => testApp.service.librarySearch.cappedCount(browse).toLong),
      Counts("the stats of sorted assets")(() => testApp.service.stats.getStats.getSortedAssetCount),
      Shows("a search of each one's folder")(
        () => showing(held => new SearchQuery(params = BROWSE, rpp = 50, folderIds = Set(held.asset.folderId)))),
      Shows("a search of each one's album")(
        () => showing(held => new SearchQuery(params = BROWSE, rpp = 50, albumIds = Set(held.album)))),
      Shows("a search of each one's Location") {
        () => showing(held => new SearchQuery(params = BROWSE, rpp = 50, locationIds = Set(held.location)))
      },
      Shows("a search of each one's Person")(
        () => showing(held => new SearchQuery(params = BROWSE, rpp = 50, personIds = Set(held.person)))),
      Shows("a search of each one's word")(
        () => showing(held => new SearchQuery(params = BROWSE, rpp = 50, text = Some(held.word)))),
      Shows("the map's cells")(() => testApp.service.librarySearch.mapCells(browse, world, zoom = 2).cells.map(_.assetId).toSet),
      Shows("the map's Locations") {
        () =>
          whose(
            testApp.service.librarySearch.mapCells(browse, world, zoom = 2).locations.filter(_.count > 0).map(_.id).toSet,
            _.location)
      },
      Counts("the map's bounds")(() => testApp.service.librarySearch.mapBounds(browse).fold(0L)(_.count.toLong)),
      Shows("the folder tree's counts") {
        () =>
          whose(flattened(testApp.service.folder.getTree()).filter(_.numOfAssets > 0).map(_.persistedId).toSet, _.asset.folderId)
      },
      Shows("the folders a search offers") {
        () => whose(search.folderOptions("", CountedAssets.Sorted).map(_.id).toSet, _.asset.folderId)
      },
      Shows("the albums' counts") {
        () => whose(testApp.service.album.getAll.filter(_.numOfAssets > 0).map(_.persistedId).toSet, _.album)
      },
      Shows("the Locations' counts") {
        () => whose(testApp.service.location.getListed().filter(_.numOfAssets > 0).map(_.persistedId).toSet, _.location)
      },
      Shows("the Locations a search offers") {
        () => whose(search.locationOptions("", CountedAssets.Sorted).map(_.id).toSet, _.location)
      },
      Shows("the People tab") {
        () =>
          whose(
            people.getListedInBuckets(Const.PeopleBucket.ALL, showTriaged = false).people.map(_.person.persistedId).toSet,
            _.person)
      },
      Shows("the people a search offers") {
        () => whose(search.peopleOptions("", CountedAssets.Sorted).map(_.person.persistedId).toSet, _.person)
      },
      Shows("the people's covers")(() => whose(people.getAll.flatMap(_.coverFaceId).toSet, _.face)),
      Shows("the Faces a cover is chosen among") {
        () => whose(external.flatMap(held => people.getPersonFaces(held.person)).map(_.persistedId).toSet, _.face)
      },
      Shows("a Curation set of picked assets") {
        () => testApp.service.curation.selectionSet(allIds).toList.flatMap(_.frames).map(_.asset.persistedId).toSet
      },
      Shows("Triage's results", View.Triage) {
        () => idsOf(testApp.service.librarySearch.search(new SearchQuery(params = SearchQuery.TRIAGE_VIEW, rpp = 50)).records)
      },
      Counts("Triage's summary", View.Triage)(() => testApp.service.triage.triageSummary().total.toLong),
      Shows("Curation's queue", View.Triage)(() => testApp.service.curation.queue().map(_.coverId).toSet),
      Shows("the Trash's results", View.Trash)(() => idsOf(testApp.service.librarySearch.search(trash).records)),
      Counts("the Trash's count", View.Trash)(() => testApp.service.librarySearch.count(trash).toLong),
      Counts("the stats of the Trash", View.Trash)(() => testApp.service.stats.getStats.getRecycledAssetCount),
      Shows("Select all in the Trash", View.Trash)(() => search.matchingIds(trash)),
      Counts("the count of a purge of the Trash's search", View.Trash)(
        () => testApp.service.purge.countPurge(trash).count.toLong),
      Shows("the picked assets in the Trash", View.Trash)(() => testApp.service.asset.getIdsInTrash(allIds)),
      Shows("what a purge of picked assets takes", View.Trash)(() => idsOf(assets.getAssetsToPurge(Some(allIds)))),
      Shows("what emptying the Trash takes", View.Trash)(() => idsOf(assets.getAssetsToPurge(None))),
      Shows("what a restore takes", View.Trash)(() => idsOf(assets.getAssetsToRestore(allIds)))
    ) ++ GroupBy.values.map(by => Shows(s"Browse grouped by $by")(() => grouped(by))) // A new grouping too
  }

  /** Every read by the ID of an asset that could show a Recoverable asset, its Preview, Edit and Faces included */
  private val byId: List[ById] = List(
    ById("the asset")(held => assets.getById(held.id)),
    ById("its Asset detail")(held => assets.detailOf(held.id)),
    ById("its Edit")(held => testApp.service.assetEdit.get(held.id)),
    ById("its Edit's status")(held => testApp.service.assetEdit.status(held.id)),
    ById("its Display image")(held => testApp.service.assetEdit.editedImage(held.id, 1, Const.DataStore.DISPLAY)),
    ById("its edited Preview")(held => testApp.service.assetEdit.editedImage(held.id, 1, Const.DataStore.PREVIEW)),
    ById("its Preview")(held => assets.requireNotMarkedForPurging(held.id)),
    ById("its Face, and so its Face's crop")(held => people.getFaceById(held.face)),
    ById("the people suggested for its Face")(held => people.assignablePeople(Some(held.face))),
    ById("a restore of it")(held => library.restoreRecycledAssets(Set(held.id)))
  )

  test("Reads by ID, lists, counts and searches exclude Recoverable assets and their Faces") {

    /**
     * Setup:
     *
     * An External folder with three images in directories of their own. Each asset is in an album and a Location of its own, has
     * a metadata value, an Edit that is rendered and a Face of a named and of an unnamed Person who are on no other asset, and is
     * on the map at a place of its own. Beside them an asset of the Library's own is in the Trash. Then the file of one is
     * deleted and two scans remove its asset, which is a Recoverable asset.
     *
     * Assertions:
     *
     * Before the removal each read of Browse shows the three External assets, and each read by ID finds each. After it each read
     * of Browse shows the other two alone: the results, grouped or not, the counts and the stats, a search of an asset's folder,
     * album, Location, Person or a word of its name, the map's cells, Locations and bounds, the counts of the folder tree, the
     * albums, the Locations and the People tab, the options a search offers, the people's covers, the Faces a cover is chosen
     * among, and a Curation set of picked assets. Each read by its ID refuses it as unknown (`NotFoundException`): the asset, its
     * Asset detail, its Edit and that Edit's status, its edited images, its Preview, its Face and its Face's crop, the people
     * suggested for that Face, and a restore of it; while the other two are still found.
     *
     * Edge cases:
     *
     * Every read of the Trash shows the Library's own asset alone, before and after: the results, the counts and the stats,
     * Select all, a purge's count, the picked assets in the Trash, and what a purge, the emptying of the Trash and a restore
     * take. The reads of Triage and Curation's queue show no External asset, as none is ever triaged or in a Sequence.
     */
    val dir = directory()
    val archive = withImages(dir, List("Trams/tram.png", "Buses/bus.png", "Ferries/ferry.png"))
    val own = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    library.recycleAssets(Set(own.persistedId)): Unit

    def held(path: String, word: String, latitude: Double, longitude: Double): Held = {
      val asset = assetAt(archive, path)
      workOn(asset)
      testContext.setAssetCoordinates(asset.persistedId, latitude, longitude)
      // Rendered now, so that its edited images are there to ask for
      testApp.service.editRender.render(asset.persistedId): Unit
      val (face, person) = people.getAssetFacesWithPeople(asset.persistedId).find(_._2.isNamed).get
      Held(
        assets.getById(asset.persistedId),
        word,
        album = testApp.service.album.getAlbumsOfAsset(asset.persistedId).head.persistedId,
        location = testApp.service.location.getLocationsOfAsset(asset.persistedId).head.persistedId,
        person = person.persistedId,
        face = face.persistedId
      )
    }
    val kept = List(held("Trams/tram.png", "tram", 48.85, 2.35), held("Buses/bus.png", "bus", 35.68, 139.69))
    val gone = held("Ferries/ferry.png", "ferry", -33.86, 151.2)
    val external = gone :: kept
    val allIds = external.map(_.id).toSet + own.persistedId

    def readsShow(browsed: List[Held]): Unit =
      for (read <- reads(external, allIds)) withClue(s"${read.name}: ") {
        val shown = read.view match {
          case View.Browse => browsed.map(_.id).toSet
          case View.Trash => Set(own.persistedId)
          case View.Triage => Set.empty[String]
        }
        read match {
          case shows: Shows => shows.ids() shouldBe shown
          case counts: Counts => counts.count() shouldBe shown.size
        }
      }

    readsShow(external)
    for (read <- byId; one <- external)
      withClue(s"${read.name} of the ${one.word}: ")(noException should be thrownBy read.read(one))

    Files.delete(dir.resolve("Ferries/ferry.png"))
    scanTwice(archive)
    recoverable shouldBe Set(gone.id)

    readsShow(kept)
    for (read <- byId) {
      withClue(s"${read.name} of the Recoverable asset: ")(a[NotFoundException] should be thrownBy read.read(gone))
      for (one <- kept) withClue(s"${read.name} of the ${one.word}: ")(noException should be thrownBy read.read(one))
    }
  }

  test("External folder deletion counts live assets, and purge confirmation counts retained details of Recoverable assets") {

    /**
     * Setup:
     *
     * An External folder with three assets, two of them in an album and a Location of their own each, with an Edit and the Faces
     * of a named and an unnamed Person. The file of one of those two is deleted and two scans remove its asset, which is a
     * Recoverable asset. Then the album of the Recoverable asset is deleted, and the delete is undone.
     *
     * Assertions:
     *
     * Before the removal the Delete dialog of the External folder counts the three assets, two in an album, two at a Location,
     * two edited and two named people. After it, the dialog counts the two live assets and the work on one of them. The
     * confirmation of a purge of the Recoverable asset counts the asset, in the album and at the Location it was in, though it is
     * in neither any more, edited and with its named Person; with the other two, that is all that was counted before the removal.
     *
     * Edge cases:
     *
     * Once its album is deleted, the Recoverable asset counts in no album, and once the delete is undone it counts in it again.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val List(kept, gone, plain) = numbered(1 to 3).map(assetAt(archive, _)).toList: @unchecked
    List(kept, gone).foreach(workOn)
    val goneAlbum = testApp.service.album.getAlbumsOfAsset(gone.persistedId).head.persistedId
    def workOfAssets(assetIds: String*): AssetWork = testApp.txManager.asReadOnly(testApp.DAO.asset.getWork(assetIds.toSet))
    def deleteDialog: AssetWork = externalFolders.workOf(archive.persistedId)

    deleteDialog shouldBe AssetWork(assets = 3, inAlbums = 2, atLocations = 2, edited = 2, people = 2)

    Files.delete(dir.resolve("2.png"))
    scanTwice(archive)
    recoverable shouldBe Set(gone.persistedId)

    deleteDialog shouldBe AssetWork(assets = 2, inAlbums = 1, atLocations = 1, edited = 1, people = 1)
    workOfAssets(gone.persistedId) shouldBe AssetWork(assets = 1, inAlbums = 1, atLocations = 1, edited = 1, people = 1)
    workOfAssets(gone.persistedId, kept.persistedId, plain.persistedId) shouldBe
      AssetWork(assets = 3, inAlbums = 2, atLocations = 2, edited = 2, people = 2)

    val deletion = testApp.service.album.delete(goneAlbum)
    workOfAssets(gone.persistedId) shouldBe AssetWork(assets = 1, inAlbums = 0, atLocations = 1, edited = 1, people = 1)
    testApp.service.album.undoDelete(deletion.album, deletion.assetIds) shouldBe (Set(gone.persistedId), true)
    workOfAssets(gone.persistedId) shouldBe AssetWork(assets = 1, inAlbums = 1, atLocations = 1, edited = 1, people = 1)
  }

  test("Startup requeues pending purges and skips Recoverable assets") {

    /**
     * Setup:
     *
     * An External folder with three assets. The file of one is deleted and two scans remove its asset, which is a Recoverable
     * asset. An asset of the Library's own is in the Trash and marked for purging, as a stop before the purge queue took it
     * leaves one. Then the start's job queues again what is marked for purging.
     *
     * Assertions:
     *
     * It queues one asset, the Library's own, which the purge queue purges. Once what was handed to the queue has gone through
     * it, the Recoverable asset is still one, and no line at WARN names it: it was never handed to the queue.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val gone = assetAt(archive, "1.png")
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe Set(gone.persistedId)
    val own = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    library.recycleAssets(Set(own.persistedId)): Unit
    assets.updateById(own.persistedId, Map(FieldConst.Asset.IS_PURGED -> true)): Unit

    val ofLibrary = s"Repo: ${testContext.repository.name}"
    val lines = LoggedLine.during {
      testApp.service.purge.requeuePurgePending()
      eventually(isPurged(own) shouldBe true)
      afterThePurgeQueue()
    }

    lines.map(_.message).filter(_.endsWith(ofLibrary)) shouldBe List(
      s"Queueing again 1 assets that are marked for purging. $ofLibrary")
    keptOf(gone.persistedId).isRecoverable shouldBe true
    lines.filter(line => line.level == Level.WARN && line.message.contains(gone.persistedId)) shouldBe empty
  }

  test("A Recoverable asset handed to the purge queue keeps its row, Preview, edited images, Face images and covers") {

    /**
     * Setup:
     *
     * An External folder with five assets. Two of them have a metadata value, a rendered Edit and the Faces of a named and an
     * unnamed Person, whose only Faces and covers they are. The file of the first is deleted and two scans remove its asset: the
     * covers move off its Faces, each move kept. Then the file of the second is deleted and two scans remove its asset while the
     * database refuses to change the named Person's cover, as a failure leaves it: both covers stay on its Faces, and no move is
     * kept. Both Recoverable assets are handed straight to the purge queue, as no caller does, and then an asset of the Library's
     * own goes through the queue after them.
     *
     * Assertions:
     *
     * The queue drops each before anything of it goes, with a line at WARN. Each is still a Recoverable asset with its Faces,
     * Edit and metadata value, and the store still has its Preview, its edited Preview and Display image, and the image of each
     * of its Faces. No cover moves: the people of the first asset still have none, with their moves kept, and those of the second
     * still have their Faces on it, with no move kept.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 5))
    val removed = numbered(1 to 2).map(assetAt(archive, _)).toList
    val List(moved, left) = removed: @unchecked
    for (asset <- removed) {
      workOn(asset)
      // Rendered now, so that its edited images are in the store
      testApp.service.editRender.render(asset.persistedId): Unit
    }
    val facesOf = removed.map(asset => asset.persistedId -> people.getAssetFacesWithPeople(asset.persistedId)).toMap
    val everyone = facesOf.values.flatten.map(_._2.persistedId).toList

    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    val named = facesOf(left.persistedId).map(_._2).find(_.isNamed).get
    val allowMovingCover = refuse("UPDATE OF cover_face_id", "person", named.persistedId)
    try {
      Files.delete(dir.resolve("2.png"))
      scanTwice(archive)
    } finally allowMovingCover()
    recoverable shouldBe removed.map(_.persistedId).toSet

    val (covers, kept) = (coversOf(everyone), coversMovedOf(everyone.map(people.getById)*))
    covers shouldBe facesOf(moved.persistedId).map((_, person) => person.persistedId -> None).toMap ++
      facesOf(left.persistedId).map((face, person) => person.persistedId -> face.id).toMap
    kept.map(_._1) shouldBe facesOf(moved.persistedId).map(_._2.persistedId).toSet
    val made = removed.map(asset => asset.persistedId -> rowsMadeOf(asset.persistedId)).toMap
    def faceIdsOf(asset: Asset): List[String] = facesOf(asset.persistedId).map(_._1.persistedId)
    for (asset <- removed) missingFiles(asset.persistedId, faceIdsOf(asset)) shouldBe empty

    val context = PipelineContext(testContext.repository, account = None)
    val lines = LoggedLine.during {
      testApp.service.purgePipeline.enqueue(removed.map((_, context)))
      afterThePurgeQueue()
    }

    for ((asset, name) <- removed.zip(List("the first", "the second"))) withClue(s"$name: ") {
      val id = asset.persistedId
      lines.count(line => line.level == Level.WARN && line.message.contains(id)) shouldBe 1
      (keptOf(id).isRecoverable, rowsMadeOf(id)) shouldBe (true, made(id))
      missingFiles(id, faceIdsOf(asset)) shouldBe empty
    }
    coversOf(everyone) shouldBe covers
    coversMovedOf(everyone.map(people.getById)*) shouldBe kept
  }

  test("A purge handed a Recoverable asset counts it as settled and ends its Background task") {

    /**
     * Setup:
     *
     * An External folder with three assets. The file of one is deleted and two scans remove its asset. Two assets of the
     * Library's own are recycled and marked for purging. A listener collects the reports of the Library's purging tasks. The
     * Recoverable asset is handed to the purge queue with the other two, which no real caller does.
     *
     * Assertions:
     *
     * The three are reported as one purge task with no label, which ends as finished with three of three assets done. By then the
     * Library's own two are gone, and the Recoverable asset is still Recoverable.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val gone = assetAt(archive, "1.png")
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe Set(gone.persistedId)
    val own = List.fill(2)(testContext.insertAsset(testContext.makeAsset(user = Some(admin))))
    library.recycleAssets(idsOf(own)): Unit
    own.foreach(asset => assets.updateById(asset.persistedId, Map(FieldConst.Asset.IS_PURGED -> true)))
    val reports = reportsOf(TaskPhase.Purging)

    val context = PipelineContext(testContext.repository, account = None)
    testApp.service.purgePipeline.enqueue((gone :: own).map((_, context)))

    eventually(reports().lastOption.map(_.state) shouldBe Some(TaskState.Finished))
    val last = reports().last
    reports().map(report => (report.id, report.taskClass, report.label)).distinct shouldBe List((last.id, TaskClass.Purge, None))
    (last.done, last.total) shouldBe (3, Some(3))
    own.map(isPurged) shouldBe List(true, true)
    recoverable shouldBe Set(gone.persistedId)
  }

  test("Purge refuses Recoverable, live and already deleted assets and leaves their rows alone") {

    /**
     * Setup:
     *
     * An External folder with three assets. One has a metadata value, an Edit and the Faces of a named and an unnamed Person,
     * whose only Faces they are; its file is deleted and two scans remove it, a Recoverable asset. Another stays in the Library.
     * An asset of the Library's own has been purged, and its row is gone.
     *
     * Assertions:
     *
     * The purge's delete refuses each as no asset to purge (`NotFoundException`) and deletes nothing: the Recoverable asset is
     * still one, with its Faces, Edit and metadata value, and both its people are there, the unnamed one too, though no Face
     * counts for them; the live asset is still in the Library.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val List(gone, live) = numbered(1 to 2).map(assetAt(archive, _)).toList: @unchecked
    workOn(gone)
    val itsPeople = people.getAssetFacesWithPeople(gone.persistedId).map(_._2.persistedId)
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe Set(gone.persistedId)
    val made = rowsMadeOf(gone.persistedId)
    val purged = testContext.insertAsset(testContext.makeAsset(user = Some(admin)))
    library.recycleAssets(Set(purged.persistedId)): Unit
    testApp.service.purge.purgeSelectedAssets(Set(purged.persistedId)) shouldBe 1
    eventually(isPurged(purged) shouldBe true)

    for ((name, asset) <- List("a Recoverable asset" -> gone, "a live asset" -> live, "an asset purged already" -> purged))
      withClue(s"$name: ")(a[NotFoundException] should be thrownBy testApp.service.purge.deletePurgedAsset(asset.persistedId))

    (keptOf(gone.persistedId).isRecoverable, rowsMadeOf(gone.persistedId)) shouldBe (true, made)
    itsPeople.map(people.getById(_).persistedId) shouldBe itsPeople
    liveAssets should contain(live.persistedId)
  }

  test("Writes reject a Recoverable asset or its Face by ID and skip them in broader operations") {

    /**
     * Setup:
     *
     * An External folder with two images in directories of their own, each with an album, a Location, a metadata value, an Edit
     * and the Faces of a named and of an unnamed Person who are on no other asset. The first one's Edit is rendered and then
     * reverted to the original, which is not rendered yet. Its file is deleted and two scans remove its asset, which is a
     * Recoverable asset. Beside it are a folder, an album, a Location and a metadata field of the Library's own.
     *
     * Assertions:
     *
     * Each write that names the asset or one of its Faces refuses it as unknown (`NotFoundException`): a restore from the Trash,
     * a rename, an Edit, a Curation resolve, a metadata value added or deleted and its metadata written; its Face moved to
     * another Person, removed or made a cover, and the Person of its unnamed Face named or merged into a named one. Each write
     * whose set could include it leaves it out, and returns what it does when there is nothing to write: a Move, out of the Trash
     * too and into a new folder, a recycle, a sort, a purge, the Trash emptied, a restore and a purge of the Trash's search, an
     * add to an album and to a Location and a removal from those it was in, a Curation recycling, a removal and a placement of
     * its External folder's assets, and the render of its Edit, which finds no asset to store it for. After each, no row that
     * names the asset, its Faces or their people has changed or been added, and the stats are unchanged.
     */
    val renders = testApp.service.editRender
    // No render of the queue's writes between two reads of the rows: the test renders what it needs itself
    renders.debounce = 1.hour
    try {
      val dir = directory()
      val archive = withImages(dir, List("Ferries/ferry.png", "Trams/tram.png"))
      val List(gone, kept) = List("Ferries/ferry.png", "Trams/tram.png").map(assetAt(archive, _)): @unchecked
      List(gone, kept).foreach(workOn)
      val id = gone.persistedId
      renders.render(id): Unit
      // Revert to original, rendered once the asset is a Recoverable one
      testApp.service.assetEdit.save(id, 1, EditRecipe.Identity, admin): Unit
      val faces = people.getAssetFacesWithPeople(id)
      val Some((named, namedPerson)) = faces.find(_._2.isNamed): @unchecked
      val Some((unnamed, unnamedPerson)) = faces.find(!_._2.isNamed): @unchecked
      val Some((_, other)) = people.getAssetFacesWithPeople(kept.persistedId).find(_._2.isNamed): @unchecked
      val album = testApp.service.album.getAlbumsOfAsset(id).head.persistedId
      val location = testApp.service.location.getLocationsOfAsset(id).head.persistedId
      val value = testApp.service.metadata.getMetadata(id).data.values.flatten.head.persistedId

      Files.delete(dir.resolve("Ferries/ferry.png"))
      scanTwice(archive)
      recoverable shouldBe Set(id)

      val ids = Set(id)
      val metadata = testApp.service.metadata
      val curation = testApp.service.curation
      val trips = testApp.service.folder.add("Trips")
      val ownAlbum = testApp.service.album.add("Trips")
      val ownLocation = testApp.service.location.addLocation("Lisbon", 38.72, -9.14)
      val field = metadata.addField(UserMetadataField(name = "Mood", fieldType = FieldType.KEYWORD)).persistedId
      val none = BatchCounts(taken = 0)
      import Handles.*
      val writes = List(
        Write("a restore from the Trash", Refuses)(() => library.restoreRecycledAssets(ids)),
        Write("a rename", Refuses)(() => assets.rename(id, "renamed.png")),
        Write("an Edit", Refuses)(() => testApp.service.assetEdit.save(id, 2, EditRecipe.Identity.copy(exposure = 2), admin)),
        Write("a Curation resolve", Refuses)(() => curation.resolve(ids, Set.empty, None)),
        Write("a metadata value added", Refuses)(() => metadata.addMetadataValue(id, field, "calm")),
        Write("a metadata value deleted", Refuses)(() => metadata.deleteMetadataValue(id, value)),
        Write("its metadata written", Refuses)(() => metadata.setMetadata(id, UserMetadata(Map(field -> Set("calm"))))),
        Write("its Face moved to another Person", Refuses) {
          () => people.moveFace(named.persistedId, FaceTarget.ExistingPerson(other.persistedId))
        },
        Write("its Face removed", Refuses)(() => people.removeFace(named.persistedId)),
        Write("its Face made a cover", Refuses)(() => people.setFaceAsCover(namedPerson.persistedId, named.persistedId)),
        Write("the Person of its unnamed Face named", Refuses) {
          () => people.nameFacePerson(unnamed.persistedId, unnamedPerson.persistedId, "Somebody")
        },
        Write("the Person of its unnamed Face merged", Refuses) {
          () => people.mergeFacePerson(unnamed.persistedId, unnamedPerson.persistedId, other.persistedId)
        },
        Write("a Move", LeavesOut(none))(() => library.moveAssetsToFolder(ids, trips.persistedId).counts),
        Write("a Move out of the Trash", LeavesOut(none)) {
          () => library.moveAssetsToFolder(ids, trips.persistedId, isRecycled = Some(true)).counts
        },
        Write("a Move into a new folder", LeavesOut(none)) {
          () => library.moveAssetsToNewFolder(ids, "New", trips.persistedId, fromTriage = false, isRecycled = None)._2.counts
        },
        Write("a recycle", LeavesOut(none))(() => library.recycleAssets(ids).counts),
        Write("a sort out of Triage", LeavesOut(0))(() => testApp.service.triage.sortAssets(ids).numOfAssets),
        Write("a purge", LeavesOut(0))(() => testApp.service.purge.purgeSelectedAssets(ids)),
        Write("the Trash emptied", LeavesOut(()))(() => testApp.service.purge.purgeRecycleBin()),
        Write("a restore of the Trash's search", LeavesOut(none))(() => library.restoreMatching(trash, None)),
        Write("a purge of the Trash's search", LeavesOut(0))(
          () => testApp.service.purge.purgeMatching(trash, None, testApp.service.purge.countPurge(trash).bound)),
        Write("an add to an album", LeavesOut(Set.empty[String]))(
          () => testApp.service.album.addAssets(ownAlbum.persistedId, ids).assetIds),
        Write("a removal from the album it was in", LeavesOut(Set.empty[String]))(
          () => testApp.service.album.removeAssets(album, ids).assetIds),
        Write("an add to a Location", LeavesOut(Set.empty[String]))(
          () => testApp.service.location.addAssets(ownLocation.persistedId, ids).assetIds),
        Write("a removal from the Location it was in", LeavesOut(Set.empty[String]))(
          () => testApp.service.location.removeAssets(location, ids).assetIds),
        Write("a Curation recycling", LeavesOut(Set.empty[String]))(() => curation.recycle(ids).recycled),
        Write("a removal of its External folder's assets", LeavesOut(0)) {
          () => testApp.service.externalAsset.removeExternalAssets(archive.persistedId)(ids)(_ => ())
        },
        Write("a placement of its External folder's assets", LeavesOut(())) {
          () => testApp.service.externalAsset.placeExternalAssets(archive, Map(id -> "Trams/ferry.png"), Set(List("Trams")))
        },
        Write("the render of its Edit", LeavesOut(EditRenderService.Outcome.Gone))(() => renders.render(id))
      )

      val itsIds = Set(id) ++ faces.flatMap((face, person) => List(face.persistedId, person.persistedId))
      val before = rowsNaming(itsIds)
      for (write <- writes) withClue(s"${write.name}: ") {
        write.handles match {
          case Refuses => a[NotFoundException] should be thrownBy write.write()
          case LeavesOut(answer) => write.write() shouldBe answer
        }
        rowsNaming(itsIds) shouldBe before
      }
      keptOf(id).isRecoverable shouldBe true
    } finally renders.debounce = EditRenderService.DEBOUNCE
  }

  test("Renaming or deleting an importer updates Recoverable and live assets alike") {

    /**
     * Setup:
     *
     * An Admin of their own adds an External folder with two images, whose assets are theirs. The file of one is deleted and two
     * scans remove its asset, which is a Recoverable asset. Then the suite's Admin renames that Admin, and deletes them.
     *
     * Assertions:
     *
     * The rename rewrites the importer record of both assets, and the delete moves both to the Admin who deleted the account, as
     * it answers. The Recoverable asset stays one throughout, so it cannot come back later as an asset of a deleted account.
     */
    val owner = testContext.persistAdmin()
    val dir = directory()
    val archive = RequestContext.account.withValue(Some(owner))(withImages(dir, numbered(1 to 2)))
    val theirs = numbered(1 to 2).map(assetAt(archive, _).persistedId).toList
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe Set(theirs.head)
    theirs.map(storedAsset(_).ownerUserId) shouldBe List.fill(2)(owner.persistedId)

    val users = testApp.service.user
    val form = users.openForEdit(owner.persistedId)
    users.update(admin.persistedId, form.account.copy(name = "Renamed Owner"), Map.empty, form.state): Unit
    theirs.map(storedAsset(_).originalOwner.name) shouldBe List.fill(2)("Renamed Owner")

    users.delete(admin.persistedId, owner.persistedId) shouldBe 2
    theirs.map(storedAsset(_).ownerUserId) shouldBe List.fill(2)(admin.persistedId)
    recoverable shouldBe Set(theirs.head)
  }

  test("A Recoverable asset's Face follows a Person through a merge and returns with that Person") {

    /**
     * Setup:
     *
     * An External folder with two assets, each with the Faces of a named and of an unnamed Person who are on no other asset,
     * whose covers they are. The file of the first is deleted and two scans remove its asset, which is a Recoverable asset. Then
     * its named Person is merged into the second asset's.
     *
     * Assertions:
     *
     * Its Face is the second asset's Person's, as the Face of an asset in the Trash would be. That Person counts the second asset
     * alone, and keeps their cover on it. The first asset is still a Recoverable asset, with both its Faces.
     *
     * Edge cases:
     *
     * Its unnamed Person, who was not merged, still has their Face on it.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 2))
    val List(gone, kept) = numbered(1 to 2).map(assetAt(archive, _)).toList: @unchecked
    List(gone, kept).foreach(workOn)
    def facesOf(asset: Asset): Map[Boolean, (Face, Person)] =
      people.getAssetFacesWithPeople(asset.persistedId).map(faced => faced._2.isNamed -> faced).toMap
    val (face, source) = facesOf(gone)(true)
    val (unnamedFace, unnamed) = facesOf(gone)(false)
    val (keptFace, dest) = facesOf(kept)(true)
    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    recoverable shouldBe Set(gone.persistedId)

    val merged = people.merge(dest = dest, source = source)

    (personOf(face), personOf(unnamedFace)) shouldBe (dest.persistedId, unnamed.persistedId)
    (merged.numOfFaces, merged.coverFaceId) shouldBe (1, keptFace.id)
    (keptOf(gone.persistedId).isRecoverable, rowsMadeOf(gone.persistedId).head) shouldBe (true, 2)
  }
}
