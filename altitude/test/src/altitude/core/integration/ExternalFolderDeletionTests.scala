package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestContext
import altitude.test.TestResources
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.apache.commons.io.FileUtils
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.ExternalFolderClosedException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.CountedAssets
import altitude.core.models.EditRecipe
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Folder
import altitude.core.models.ImportOutcome
import altitude.core.models.Person
import altitude.core.models.PurgeNowTarget
import altitude.core.models.Repository
import altitude.core.models.Stats
import altitude.core.models.WatchFolderSpec
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.Place
import altitude.core.service.scan.RealPaths
import altitude.core.service.scan.ScanResult
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSource
import altitude.core.util.SearchText
import altitude.core.util.Sha256
import altitude.core.util.Util

/**
 * What becomes of an External folder that an Admin deletes: it is gone from the Library at once, whatever is under way, with
 * every asset it shows kept as a Recoverable asset until its Recovery window ends or an Admin purges it now, and its directory
 * stays as it is. And what its directory is through all of its life: never written to.
 */
@DoNotDiscover class ExternalFolderDeletionTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories
  with WholeSearches {

  private def folders = testApp.service.folder
  private def library = testApp.service.library
  private def people = testApp.service.person

  /** How many rows of the External folder are left: its own, its folders, its assets and what it remembers of its files */
  private def rowsLeft(archive: ExternalFolder): List[Int] = testApp.txManager.asReadOnly {
    def count(table: String, column: String): Int =
      query(s"SELECT COUNT(*) AS n FROM $table WHERE $column = ?", archive.persistedId).head("n").toString.toInt
    count("external_folder", "id") :: List("folder", "asset", "external_file").map(count(_, "external_folder_id"))
  }

  /** Waits until nothing of the External folder is left */
  private def isGone(archive: ExternalFolder): Unit = eventually(rowsLeft(archive) shouldBe List(0, 0, 0, 0))

  /** The names of the folders at the top level that the explorer lists */
  private def topLevel: Set[String] = folders.getTree().children.map(_.name).toSet

  /** The rounds of a service as a start of the server runs them: the first at once, which this waits for, and no other */
  private def start(service: ExternalFolderService = new ExternalFolderService(testApp)): Unit =
    Await.result(service.start((_: FiniteDuration, _: () => Unit) => Cancellable.alreadyCancelled), 60.seconds)

  /** Purge now of the deleted External folder, as an Admin confirmed it: the IDs of the assets it purged */
  private def purgedNow(archive: ExternalFolder): Set[String] = confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId))

  /** What the deletion of the External folder and its Purge now leave in the database, with nothing after them */
  private def deletedAndPurgedNow(archive: ExternalFolder): Unit = {
    testApp.DAO.externalFolder.setRemoved(archive.persistedId, Util.utcNow) shouldBe 1
    testApp.DAO.externalFolder.setPurged(archive.persistedId) shouldBe 1
    folders.recycleExternal(archive.persistedId)
  }

  /**
   * Has the database refuse to delete the asset's row, so that an External folder that is removed waits for it, as it does for a
   * purge that takes a while; what is returned lets it go
   */
  private def keeping(asset: Asset): () => Unit = refuse("DELETE", "asset", asset.persistedId)

  test("A deleted External folder is gone from the Library at once, its assets kept whole, and its directory is as it was") {

    /**
     * Setup:
     *
     * An External folder with six images, one of which has all that the Library holds of an asset, and a Face of somebody who is
     * on an asset of the Library's own too; a text file; and a copy of an image. It is deleted while it is available, on a
     * Removal hold, unavailable as its directory is gone, or paused. Then an Admin purges it now.
     *
     * Assertions:
     *
     * The deletion says how many assets went. At once no list, tree or choice of folders has the External folder, none of its
     * assets is live or in the Trash, the asset has left its album and the stats are those of the Library's own asset. Nothing
     * can be looked up by its ID. A folder of its name can be added.
     *
     * Each of its assets is a Recoverable asset, removed at the time the External folder was, with where its file was as the
     * External folder remembers it, which it still does as it did. The asset keeps its album and Location aside, its Faces, its
     * Edit, its metadata value and the files of the store, and the covers of the people on it have moved off it.
     *
     * Once it is purged now and the purge is done, no row of it is left. The Person stays with one Face. Its Imports stay in the
     * history under its name, with the path they went to. Every file and directory is as it was.
     *
     * Edge cases:
     *
     * Another External folder on the same directory can be added then, under the same name. It indexes the files as new ones.
     */
    for (state <- List("available", "on hold", "unavailable", "paused")) withClue(s"$state: ") {
      val dir = directory()
      val away = directory("away").resolve("dir")
      val archive = withImages(dir, numbered(1 to 4) ++ numbered(1 to 2, in = "Trips/"))
      Files.copy(dir.resolve("2.png"), dir.resolve("copy.png"))
      textFile(dir, "notes.txt")
      scanTwice(archive)
      val own = testContext.persistAsset(user = Some(admin))
      val asset = assetAt(archive, "Trips/1.png")
      workOn(asset)
      val shared = people.addPerson(Person(name = Some(s"Shared $state")))
      for ((on, n) <- List(asset, own).zipWithIndex) testContext.addTestFace(shared, on, TestContext.unitVector(40 + n))
      val album = testApp.service.album.getAlbumsOfAsset(asset.persistedId).head
      val location = testApp.service.location.getLocationsOfAsset(asset.persistedId).head
      val (name, all) = (nameOf(archive), originalsOf(archive).keySet)
      state match {
        case "on hold" =>
          for (path <- numbered(1 to 4) :+ "Trips/2.png") Files.delete(dir.resolve(path))
          scanTwice(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        case "unavailable" =>
          Files.move(dir, away)
          scan(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.Unavailable
        case "paused" => externalFolders.pause(archive.persistedId)
        case _ => ()
      }
      val place = if (state == "unavailable") away else dir
      val onDisk = aged(place)
      val opened = importsOf(archive).map(_.id.get)
      val remembered = testContext.externalMemory(archive)
      val places =
        remembered.flatMap(file => file.assetId.map(_ -> (archive.persistedId, file.relPath, file.sizeBytes, file.volume))).toMap
      val faces = people.getAssetFacesWithPeople(asset.persistedId)
      val covers = faces.collect {
        case (face, person) if person.coverFaceId == face.id => (person.persistedId, face.persistedId)
      }
      val (made, missing) = (rowsMadeOf(asset.persistedId), missingFiles(asset.persistedId, faces.map(_._1.persistedId)))

      externalFolders.remove(archive.persistedId) shouldBe 6
      (externalFolders.all(), externalFolders.statuses()) shouldBe (Nil, Map())
      intercept[NotFoundException](externalFolders.getById(archive.persistedId))
      topLevel should not contain name
      testApp.service.search.folderOptions("", CountedAssets.Sorted).map(_.name) should not contain name
      liveAssets shouldBe Set(own.persistedId)
      library.idsInTrash(all) shouldBe empty
      testApp.service.album.getAssetIds(album.persistedId) shouldBe empty
      assets.originalOf(asset) shouldBe None
      storedStats(Stats.SORTED_ASSETS) + storedStats(Stats.TRIAGE_ASSETS) shouldBe 1
      storedStats(Stats.RECYCLED_ASSETS) shouldBe 0
      people.getById(shared.persistedId).numOfFaces shouldBe 1

      val removedAt = testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(archive.persistedId)).get.removedAt
      testApp.txManager.asReadOnly(testApp.DAO.asset.getRecycledAt(all)).values.toSet shouldBe removedAt.toSet
      all.map(id => id -> keptOf(id)).toMap shouldBe all.map {
        id =>
          val memberships = if (id == asset.persistedId) Set(album.persistedId, location.persistedId) else Set.empty[String]
          id -> Kept(isRecoverable = true, place = places.get(id), memberships = memberships)
      }.toMap
      testContext.externalMemory(archive) shouldBe remembered
      (rowsMadeOf(asset.persistedId), missingFiles(asset.persistedId, faces.map(_._1.persistedId))) shouldBe (made, missing)
      coversMovedOf(faces.map(_._2)*).map((person, face, _) => (person, face)) shouldBe covers.toSet
      folders.deleteSpent(): Unit
      folders.add(name).isExternal shouldBe false

      purgedNow(archive) shouldBe all
      isGone(archive)
      people.getById(shared.persistedId).numOfFaces shouldBe 1
      intercept[NotFoundException](assets.getPreview(asset.persistedId))
      for (anImport <- opened.map(imports.getById))
        (anImport.name, anImport.externalFolderId, anImport.destFolderId, anImport.destPath, anImport.isInProgress) shouldBe
          (Some(name), None, None, Some(name), false)
      imports.history(50).entries.map(_.anImport.persistedId) should contain allElementsOf opened
      contentsOf(place) shouldBe onDisk

      if (state == "available") {
        folders.rename(folders.getTree().children.find(_.name == name).get.persistedId, "Own")
        val anew = external(dir, name)
        scanTwice(anew) shouldBe ScanResult.Scanned(8)
        originalsOf(anew).keySet.intersect(all) shouldBe empty
        originalsOf(anew) should have size 6
        contentsOf(dir) shouldBe onDisk
        externalFolders.remove(anew.persistedId) shouldBe 6
        purgedNow(anew) should have size 6
        isGone(anew)
      }
      library.recycleAssets(Set(own.persistedId)): Unit
      library.purgeRecycleBin()
    }
  }

  test("A deleted External folder's folders are in no tree, list, picker or count of folders, nor in what the Trash shows") {

    /**
     * Setup:
     *
     * A folder of the Library's own with an asset, and an External folder with images at its top, in "Trips" and in
     * "Trips/Lisbon". Each read of folders is asked before and after the External folder is deleted: the folder tree with the
     * triaged assets and without, the folders below the root, the counts of assets by folder, the folders offered to search in,
     * the filter chip of each of the External folder's folders, the folders that Search text "Lisbon" names, and the folders of
     * the assets that the Trash shows.
     *
     * Assertions:
     *
     * Before, each read but the Trash's has folders of the External folder; after, none has any. The root has one child left, and
     * the tree counts the Library's own asset alone.
     *
     * Edge cases:
     *
     * The Trash shows none of them before either, as no External asset is ever in it.
     */
    val search = testApp.service.search
    val root = testContext.repository.rootFolderId
    val own = folders.add("Own")
    testContext.persistAsset(folder = Some(own), user = Some(admin)): Unit
    val archive = withImages(directory(), List("1.png", "Trips/2.png", "Trips/Lisbon/3.png"))
    val theirs = folders.getAll.filter(_.externalFolderId == archive.id).map(_.persistedId).toSet
    theirs should have size 3

    def flattened(folder: Folder): List[Folder] = folder :: folder.children.flatMap(flattened)
    val reads = List[(String, () => Iterable[String])](
      "tree" -> (() => flattened(folders.getTree()).map(_.persistedId)),
      "tree with the triaged" -> (() => flattened(folders.getTree(showTriaged = true)).map(_.persistedId)),
      "folders below the root" -> (() => folders.getChildrenRecursive(root).map(_.persistedId)),
      "counts by folder" -> (() => search.countByFolder(CountedAssets.All).keys),
      "folders to search in" -> (() => search.folderOptions("", CountedAssets.All).map(_.id)),
      "filter chips" -> (() => theirs.flatMap(id => search.filterNames(Some(id), Nil, Nil).folder.map(_.id))),
      "Search text" -> (
        () =>
          search
            .resolveText(SearchText.parse("Lisbon").value)
            .groups
            .flatMap(_.alternatives)
            .flatMap(_.ids.getOrElse(SearchSource.Folder, Set.empty))),
      "the Trash" -> (() => library.search(new SearchQuery(params = TRASH, rpp = 50)).records.map(_.folderId))
    )
    def shown: Map[String, Set[String]] = reads.map((read, ids) => read -> ids().toSet.intersect(theirs)).toMap

    shown.filter(_._2.isEmpty).keySet shouldBe Set("the Trash")
    folders.getById(root).numOfChildren shouldBe 2
    externalFolders.remove(archive.persistedId) shouldBe 3
    shown shouldBe reads.map((read, _) => read -> Set.empty[String]).toMap
    (folders.getById(root).numOfChildren, folders.getTree().numOfAssets) shouldBe (1, 1)
  }

  test("A deleted External folder is finished only once its Recovery window has ended or it was purged now, with assets or none") {

    /**
     * Setup:
     *
     * An External folder with two images, or one with none, is deleted. A start's round of scans, the step that finishes deleted
     * External folders and the daily job run; then 29 days pass and the daily job runs again. Then 2 more days pass, so that its
     * Recovery window has ended, and the daily job runs; or an Admin purges it now instead.
     *
     * Assertions:
     *
     * Until then its row, its top folder, its Recoverable assets and what it remembers of their files stay, and the round says so
     * at DEBUG alone, with how many Recoverable assets wait. After either, nothing of it is left once the purge queue has taken
     * its assets.
     */
    for (withAssets <- List(true, false); ending <- List("by the clock", "purged now"))
      withClue(s"with assets: $withAssets, $ending: ") {
        val archive = if (withAssets) withImages(directory(), numbered(1 to 2)) else external(directory(), s"Empty, $ending")
        val ids = originalsOf(archive).keySet
        externalFolders.remove(archive.persistedId) shouldBe ids.size
        def isKept(): Unit = (rowsLeft(archive), recoverable.intersect(ids)) shouldBe (List(1, 1, ids.size, ids.size), ids)

        val lines = LoggedLine.during(start()).filter(_.message.contains(archive.persistedId))
        lines.filter(_.level.isGreaterOrEqual(Level.INFO)) shouldBe empty
        lines
          .map(_.message)
          .exists(_.matches(s".* its Recovery window to end at .*, with ${ids.size} Recoverable assets")) shouldBe
          true
        externalFolders.finishRemovals()
        externalFolders.endRecoveryWindows()
        isKept()
        letDaysPass(29)
        externalFolders.endRecoveryWindows()
        isKept()
        if (ending == "by the clock") {
          letDaysPass(2)
          externalFolders.endRecoveryWindows()
        } else purgedNow(archive) shouldBe ids
        isGone(archive)
      }
  }

  test("Nothing is done with an External folder that was deleted and is in its Recovery window, and its name and path are free") {

    /**
     * Setup:
     *
     * An External folder with three assets and an Import, on a Removal hold. It is deleted, and its Recovery window is open.
     *
     * Assertions:
     *
     * An edit of it, a pause, a resume, "Scan now", both decisions on the hold, a read of it or of its hold and a second deletion
     * find nothing, and change nothing. A scan is blocked, as it was removed.
     *
     * Another External folder can be added on its path, and a folder of its name. A Watch folder cannot be added there yet, which
     * says why, since nothing may delete the files until the External folder is gone. It can once that one and the other, deleted
     * too, are purged now.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val (id, name) = (archive.persistedId, nameOf(archive))
    for (path <- numbered(1 to 2)) Files.delete(dir.resolve(path))
    scanTwice(archive)
    val shown = externalFolders.removalHold(id).get.bound

    def watch(): Unit = testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", dir.toString)): Unit
    externalFolders.remove(id) shouldBe 3
    val rows = testContext.rowsOf(testContext.repository)
    val refused = List[(String, () => Any)](
      "update" -> (() => externalFolders.update(id, ExternalFolderSpec("Another", directory().toString))),
      "pause" -> (() => externalFolders.pause(id)),
      "resume" -> (() => externalFolders.resume(id)),
      "scanNow" -> (() => externalFolders.scanNow(id)),
      "removeGone" -> (() => externalFolders.removeGone(id, shown)),
      "acceptChanges" -> (() => externalFolders.acceptChanges(id, shown)),
      "removalHold" -> (() => externalFolders.removalHold(id)),
      "holdInDetail" -> (() => externalFolders.holdInDetail(id)),
      "overview" -> (() => externalFolders.overview(id)),
      "workOf" -> (() => externalFolders.workOf(id)),
      "retryFailed" -> (() => externalFolders.retryFailed(id)),
      "getById" -> (() => externalFolders.getById(id)),
      "remove" -> (() => externalFolders.remove(id))
    )
    for ((operation, call) <- refused) withClue(s"$operation: ")(intercept[NotFoundException](call()))
    scan(archive) shouldBe ScanResult.Blocked(ExternalFolderService.REMOVED)
    testContext.rowsOf(testContext.repository) shouldBe rows

    refusal(watch()).keySet shouldBe Set("path")
    folders.add(name).isExternal shouldBe false
    val anew = external(dir, "Another")
    externalFolders.all().map(_.id) shouldBe List(anew.id)
    externalFolders.remove(anew.persistedId) shouldBe 0
    externalFolders.all() shouldBe Nil

    purgedNow(archive) should have size 3
    purgedNow(anew) shouldBe empty
    for (deleted <- List(archive, anew)) isGone(deleted)
    watch()
  }

  test("A Watch folder at a deleted External folder's directory is told until when that can be restored, or that it is purged") {

    /**
     * Setup:
     *
     * An External folder, deleted, in four states: with an asset, in its Recovery window; with none, deleted in another Library
     * and in its window too; with an asset, its window ended by the clock and the daily job not having run; and with an asset,
     * purged now by an Admin while the database refuses to delete the asset, so that its rows are still there.
     *
     * Assertions:
     *
     * A Watch folder at its directory, or inside it, is refused under its path. The words name the External folder as deleted,
     * with its path where the Watch folder is inside it, and its Library where that is another one. While it can be restored they
     * give the instant its window ends, which the form shows as a day, and point to Purge now in the External folder history;
     * once it cannot, they say that it is being purged, to try again in a while.
     */
    val E = Const.Msg.Err
    def watch(at: Path): Unit = testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", at.toString)): Unit
    // Until when it can be restored, as the instant that the form shows as a day
    def restorable(archive: ExternalFolder, of: Repository): String = {
      val deleted = asAdmin(of)(testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(archive.persistedId))).get
      E.EXTERNAL_PATH_RESTORABLE.format(
        Util.instantOf(deleted.removedAt.get.plusDays(testApp.settings.current.externalFolderRecoveryDays)))
    }

    for (state <- List("in its window", "of another Library", "with its window ended", "purged now")) withClue(s"$state: ") {
      val dir = directory()
      val inside = Files.createDirectory(dir.resolve("inside"))
      val (archive, of) = state match {
        case "of another Library" =>
          // Which the add makes the context's
          val other = addLibrary()
          switchContextRepo(testContext.repository)
          val theirs = asAdmin(other) {
            val theirs = external(dir, "Theirs")
            externalFolders.remove(theirs.persistedId) shouldBe 0
            theirs
          }
          (theirs, other)
        case _ =>
          val ours = withImages(dir, numbered(1 to 1))
          (ours, testContext.repository)
      }
      val isOurs = of == testContext.repository
      val (name, library) = if (isOurs) (nameOf(archive), "") else ("Theirs", E.SERVER_PATH_OTHER_LIBRARY.format(of.name))
      val letGo = Option.when(state == "purged now")(keeping(assetAt(archive, "1.png")))
      if (isOurs) externalFolders.remove(archive.persistedId) shouldBe 1
      try {
        state match {
          case "with its window ended" => letDaysPass(31)
          case "purged now" => purgedNow(archive) should have size 1
          case _ =>
        }
        val isRestorable = List("in its window", "of another Library").contains(state)
        val follows = if (isRestorable) restorable(archive, of) else E.EXTERNAL_PATH_BEING_PURGED
        refusal(watch(dir)) shouldBe Map("path" -> (E.EXTERNAL_PATH_DELETED_SAME.format(name, library) + follows))
        refusal(watch(inside)) shouldBe Map("path" -> (E.EXTERNAL_PATH_DELETED_INSIDE.format(name, dir, library) + follows))
      } finally letGo.foreach(_())
      forgetExternalFolders()
    }
  }

  test("An asset that cannot be purged has its removed External folder wait, which holds up no other, until a later start") {

    /**
     * Setup:
     *
     * Two External folders with three assets each, and a third with none. The database refuses to delete one asset of the first.
     * All three are deleted, and an Admin purges each now.
     *
     * Assertions:
     *
     * The second and the third are gone with the last of their assets, with no round of scans. The first keeps its own row, its
     * folders' and the asset's, which a round logs at INFO with the number of assets. Once the database lets the asset go, the
     * startup's step that queues the purges again has the rest deleted.
     */
    val first = withImages(directory(), numbered(1 to 3), size = 30)
    val second = withImages(directory(), numbered(1 to 3), size = 50)
    val third = external(directory(), "Empty")
    val letGo = keeping(assetAt(first, "2.png"))
    try {
      for (externalFolder <- List(first, second, third)) {
        externalFolders.remove(externalFolder.persistedId): Unit
        purgedNow(externalFolder): Unit
      }
      rowsLeft(third) shouldBe List(0, 0, 0, 0)
      isGone(second)
      eventually(rowsLeft(first)(2) shouldBe 1)
      rowsLeft(first).take(3) shouldBe List(1, 1, 1)
      val lines = LoggedLine.during(start())
      lines.exists {
        line => line.level == Level.INFO && line.message.contains(first.persistedId) && line.message.contains("1 of its assets")
      } shouldBe true
      lines.filter(_.level.isGreaterOrEqual(Level.WARN)) shouldBe empty
      rowsLeft(first).take(3) shouldBe List(1, 1, 1)
    } finally letGo()

    library.requeuePurgePending()
    isGone(first)
  }

  test("A deletion that a stop cut off after its Purge now, at any point, is finished by the next start") {

    /**
     * Setup:
     *
     * An External folder with three assets, whose deletion and Purge now have committed as the server stops: before any of its
     * assets was purged, or with all of them purged and the rest of its rows still there. One more has the Import of a scan in
     * progress then.
     *
     * Assertions:
     *
     * The steps of a start delete what is left of each, the Import first failed as any that a stop cut off. A round leaves one
     * alone that has an Import in progress.
     */
    for (stoppedAt <- List("before the purge", "before the last step", "with an Import in progress"))
      withClue(s"$stoppedAt: ") {
        val dir = directory()
        val archive = withImages(dir, numbered(1 to 3))
        val (name, ids) = (nameOf(archive), originalsOf(archive).keySet)
        val inProgress = Option.when(stoppedAt == "with an Import in progress") {
          image(dir, "new.png", size = 80)
          testContext.offeredExternal(archive, "new.png")._1
        }
        val onDisk = contentsOf(dir)
        testApp.txManager.withTransaction {
          deletedAndPurgedNow(archive)
          for (id <- ids)
            if (stoppedAt == "before the purge")
              update("UPDATE asset SET is_recycled = ?, is_purged = ? WHERE id = ?", true, true, id)
            else update("DELETE FROM asset WHERE id = ?", id)
        }

        if (inProgress.isDefined) {
          LoggedLine.during(start()).filter(_.level == Level.ERROR) shouldBe empty
          rowsLeft(archive).head shouldBe 1
          imports.failInterrupted()
        }
        library.requeuePurgePending()
        start()
        isGone(archive)
        inProgress.foreach(anImport => imports.getById(anImport.persistedId).destPath shouldBe Some(name))
        contentsOf(dir) shouldBe onDisk
      }
  }

  test("A scan that is under way as its External folder is deleted ends there, at whatever step, and leaves no live asset") {

    /**
     * Setup:
     *
     * An External folder with six images. One was rewritten with other metadata and one deleted, and a new one came, as a first
     * scan has found, and one was renamed since. The next scan would refresh the asset of the first, import the new one and
     * follow the last, and a scan 90 seconds after it remove the asset of the second: the scans are by a service of the test's
     * own, whose first walk counts anew, as one after a start does. The External folder is deleted as the first scan checks the
     * path, before its walk; as it reads the rewritten file, the renamed one and the new one; as it hands over the new one; and
     * as the second walks the directory again for the removal. Once the scan is over, an Admin purges it now.
     *
     * Assertions:
     *
     * The scan ends, and no asset is live then: every asset of the External folder is a Recoverable asset, those it had before
     * the scan among them. The file that was handed over fails as the External folder was removed, unless it had been imported
     * before; a scan that hands over none has opened no Import. Once the purge is done, no row is left of the External folder and
     * none of an asset, every Import is closed, nothing is logged at ERROR, and the directory is as it was.
     */
    val watched = directory("watched")
    testApp.service.watchFolder.add(WatchFolderSpec("Phone sync", watched.toString)): Unit
    val repository = testContext.repository

    for (step <- List("path", "retagged.png", "renamed.png", "new.png", "handed over", "walked again"))
      withClue(s"$step: ") {
        val dir = directory()
        val archive = withImages(dir, numbered(1 to 4) ++ List("retagged.png", "old name.png"))
        val tagged = dir.resolve("retagged.png")
        Files.write(tagged, IntegrationTestUtil.pngWithTextChunk(Files.readAllBytes(tagged), "Comment", "tagged"))
        Files.delete(dir.resolve("1.png"))
        image(dir, "new.png", size = 80)
        scanAndSettle(archive)
        Files.move(dir.resolve("old name.png"), dir.resolve("renamed.png"))
        val onDisk = contentsOf(dir)
        val before = originalsOf(archive).keySet

        val isDone = new AtomicBoolean(false)
        def removeOnce(): Unit =
          if (isDone.compareAndSet(false, true)) asAdmin(repository)(externalFolders.remove(archive.persistedId)): Unit
        val asked = new AtomicInteger(0)
        val places = RealPaths(
          directory => {
            // Once by the walk of each scan, and once by that before the removal, which the second scan makes
            val turn = if (directory == watched) asked.incrementAndGet() else 0
            if (step == "path" && turn == 1 || step == "walked again" && turn == 3) removeOnce()
            Place.of(directory)
          },
          limit = THREAD_WAIT_SECONDS.seconds
        )
        val service = new ExternalFolderService(testApp) {
          override protected def realPaths: RealPaths = places
          override def describe(externalFolder: ExternalFolder, file: Found): AssetWithData = {
            if (file.relPath == step) removeOnce()
            super.describe(externalFolder, file)
          }
        }

        val lines = LoggedLine.during {
          withPipeline(pipelineThat(if (step == "handed over") removeOnce())) {
            pipeline =>
              if (step == "walked again") {
                scan(archive, pipeline, service): Unit
                testContext.letExternalFilesRest()
              }
              scan(archive, pipeline, service)
          }: Unit
          isDone.get shouldBe true
          eventually {
            testContext.imports.filter(_.isInProgress) shouldBe empty
            allAssets.map(_.persistedId).toSet shouldBe recoverable
          }
          liveAssets shouldBe empty
          recoverable should contain allElementsOf before
          rowsLeft(archive).head shouldBe 1
          val failed = ("new.png", ImportOutcome.Failed, Some(E.EXTERNAL_FOLDER_REMOVED))
          val possible = step match {
            case "handed over" => List(List(failed))
            // It had been handed over by then, and the pipeline may have been through with it
            case "walked again" => List(List(failed), List(("new.png", ImportOutcome.Imported, None)))
            case _ => List(Nil)
          }
          possible should contain(recorded(archive).drop(6))
          purgedNow(archive): Unit
          start()
          isGone(archive)
        }
        lines.filter(_.level == Level.ERROR) shouldBe empty
        allAssets shouldBe empty
        testContext.imports.filter(_.isInProgress) shouldBe empty
        contentsOf(dir) shouldBe onDisk
      }
  }

  test("A completion and the deletion of its External folder take turns, whichever is first, and no live asset is left") {

    /**
     * Setup:
     *
     * An External folder with two assets and a file that has gone through the pipeline up to its completion. Its deletion comes
     * while the completion is open, or the other way round (`contend`). Then an Admin purges it now.
     *
     * Assertions:
     *
     * A completion that was first commits, and the deletion takes its asset along. One that comes second waits for the deletion,
     * and then fails as the External folder was removed. Either way every asset the deletion took is a Recoverable asset, and no
     * other is left once the file's Import is closed. Once the purge is done, no asset and no row of the External folder is left.
     */
    for (isRemovalFirst <- List(true, false)) withClue(s"removal first: $isRemovalFirst: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 2))
      image(dir, "new.png", size = 80)
      val (opened, elements) = testContext.offeredExternal(archive, "new.png")
      val element = elements.head._1
      val persisted = library.persistAndIndex(element.asset)
      var removed = 0
      def remove(): Unit = removed = externalFolders.remove(archive.persistedId)
      def complete(): Unit = library.completeImport(persisted, element.origin): Unit

      if (isRemovalFirst) {
        val closed = intercept[ExternalFolderClosedException](contend(remove(), complete()))
        closed.getMessage shouldBe E.EXTERNAL_FOLDER_REMOVED
        imports.getById(opened.persistedId).isInProgress shouldBe true
        imports.settleDropped(element.origin.get.importFileId, persisted, Some(closed))
        library.discardImport(persisted)
      } else contend(complete(), remove())

      removed shouldBe (if (isRemovalFirst) 2 else 3)
      (allAssets.map(_.persistedId).toSet, recoverable.size) shouldBe (recoverable, removed)
      purgedNow(archive) should have size removed
      start()
      isGone(archive)
      allAssets shouldBe empty
    }
  }

  test("An edit, a pause and a resume that come while the External folder is being deleted find it gone") {

    /**
     * Setup:
     *
     * External folders with an asset each. An edit of the path, a pause or a resume comes while the deletion's transaction is
     * open, and waits for it (`contend`). Then the other way round: the deletion comes while one of them is open. Then an Admin
     * purges it now.
     *
     * Assertions:
     *
     * One that waited finds nothing to write to. A deletion that waited goes through all the same, and keeps the asset as a
     * Recoverable asset. No folder is in the tree, and once it is purged now nothing of it is left.
     */
    for (write <- List("edit", "pause", "resume"); isRemovalFirst <- List(true, false))
      withClue(s"$write, removal first: $isRemovalFirst: ") {
        val archive = withImages(directory(), List("a.png"))
        val (name, other) = (nameOf(archive), directory("other"))
        val asset = assetAt(archive, "a.png")
        var removed = 0
        def remove(): Unit = removed = externalFolders.remove(archive.persistedId)
        def change(): Unit = write match {
          case "edit" =>
            externalFolders.update(archive.persistedId, ExternalFolderSpec(s"$name, edited", other.toString)): Unit
          case "pause" => externalFolders.pause(archive.persistedId)
          case _ => externalFolders.resume(archive.persistedId)
        }

        if (isRemovalFirst) intercept[NotFoundException](contend(remove(), change())): Unit
        else contend(change(), remove())
        removed shouldBe 1
        (liveAssets, keptOf(asset.persistedId).isRecoverable) shouldBe (Set(), true)
        topLevel shouldBe empty
        purgedNow(archive) shouldBe Set(asset.persistedId)
        isGone(archive)
      }
  }

  test("The Admin who owns a deleted External folder can be demoted, deactivated and deleted in its Recovery window") {

    /**
     * Setup:
     *
     * External folders with three assets each, of an Admin each, that the suite's Admin deletes. Then the owner is demoted,
     * deactivated or deleted, while the Recovery window is open. Then the suite's Admin purges it now.
     *
     * Assertions:
     *
     * Each of the account's changes goes through. What is left of the deleted Admin's External folder is the deleting one's. Once
     * the purge is done, no row is left of any.
     */
    val users = testApp.service.user
    for ((change, n) <- List("demoted", "deactivated", "deleted").zipWithIndex) withClue(s"$change: ") {
      val owner = testContext.persistAdmin()
      val archive =
        RequestContext.account.withValue(Some(owner))(withImages(directory(), numbered(1 to 3), size = 30 + 10 * n))
      externalFolders.remove(archive.persistedId) shouldBe 3
      change match {
        case "demoted" => demote(admin, owner)
        case "deactivated" => users.deactivate(admin.persistedId, owner.persistedId): Unit
        case _ =>
          users.delete(admin.persistedId, owner.persistedId): Unit
          testApp.txManager
            .asReadOnly(query("SELECT account_id FROM external_folder WHERE id = ?", archive.persistedId))
            .map(_("account_id")) shouldBe List(admin.persistedId)
      }
      rowsLeft(archive).take(3) shouldBe List(1, 1, 3)
      purgedNow(archive) should have size 3
      isGone(archive)
    }
  }

  test("A deletion, and the delete of what is left after it, take turns with the delete of the owner's account") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder of another Admin with three assets and an Import that they delivered. Its deletion, or
     * the delete of its rows once it was purged now and its assets are purged, comes while the delete of that Admin's account is
     * open, or holds that up (`contend`). A deletion is then purged now.
     *
     * Assertions:
     *
     * Both go through in either order, with no deadlock. The account is gone, and so is the External folder. Its Import is still
     * in the history, of no account and no External folder.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (kind <- List("removal", "last step"); isAccountFirst <- List(true, false))
      withClue(s"$kind, account first: $isAccountFirst: ") {
        val owner = testContext.persistAdmin()
        val archive = RequestContext.account.withValue(Some(owner))(withImages(directory(), numbered(1 to 3)))
        val opened = importsOf(archive).map(_.persistedId)
        if (kind == "last step")
          testApp.txManager.withTransaction {
            deletedAndPurgedNow(archive)
            update("DELETE FROM asset WHERE external_folder_id = ?", archive.persistedId)
          }
        def account(): Unit = testApp.service.user.delete(admin.persistedId, owner.persistedId): Unit
        def folder(): Unit =
          if (kind == "removal") externalFolders.remove(archive.persistedId) shouldBe 3
          else externalFolders.finishRemovals()

        val lines = LoggedLine.during(if (isAccountFirst) contend(account(), folder()) else contend(folder(), account()))
        lines.filter(_.level == Level.ERROR) shouldBe empty
        if (kind == "removal") purgedNow(archive) should have size 3
        isGone(archive)
        intercept[NotFoundException](testApp.service.user.getById(owner.persistedId))
        opened.map(imports.getById).map(anImport => (anImport.accountId, anImport.externalFolderId)) shouldBe List((None, None))
      }
  }

  test("The delete of what is left of a deleted External folder waits for the tree's turn, with no row of it locked yet") {

    /**
     * Setup:
     *
     * On PostgreSQL, a deleted External folder that was purged now and of which no asset is left. A transaction holds the tree's
     * turn, as a sweep of the spent folders does, which deletes such folders too. The delete of what is left of the External
     * folder starts, and then another transaction locks the External folder's row, as an account's delete does (`whileHolding`).
     *
     * Assertions:
     *
     * The delete waits for the turn, and the lock of the row does not wait for the delete. Once the turn is free the External
     * folder is gone, and nothing is logged at ERROR.
     *
     * Edge cases:
     *
     * A delete that took no turn would write the folders that the sweep writes, in an order of its own. One that locked its row
     * first would hold up whoever has the turn and needs the row: a deadlock.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val archive = withImages(directory(), List("Trips/1.png"))
    testApp.txManager.withTransaction {
      deletedAndPurgedNow(archive)
      update("DELETE FROM asset WHERE external_folder_id = ?", archive.persistedId)
    }

    val lines = LoggedLine.during {
      whileHolding(folders.lockTree())(
        () => externalFolders.finishRemovals(),
        ends(testApp.txManager.withTransaction(testApp.DAO.externalFolder.lock(archive.persistedId)): Unit))
    }
    lines.filter(_.level == Level.ERROR) shouldBe empty
    isGone(archive)
  }

  // -- The directory -----------------------------------------------------------------------------------------------------------

  /** Sets what the server may do with the directory and everything in it */
  private def setWritable(dir: Path, isWritable: Boolean): Unit = {
    val paths = Using.resource(Files.walk(dir))(_.iterator.asScala.filterNot(Files.isSymbolicLink).toList)
    // From the bottom up, or from the top down where the directories are to be opened again
    for (path <- if (isWritable) paths else paths.reverse) {
      val mode = (Files.isDirectory(path), isWritable) match {
        case (true, true) => "rwxr-xr-x"
        case (true, false) => "r-xr-xr-x"
        case (false, true) => "rw-r--r--"
        case (false, false) => "r--r--r--"
      }
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))
    }
  }

  /**
   * Takes an External folder on a directory through all that becomes of one, each time by what a user does to the files, and
   * after the scans of each step compares the directory with a copy that was taken before them: every file's name, size, modified
   * time and bytes, and every directory's modified time. With `isLocked` the server may write to neither the files nor the
   * directories while it scans.
   */
  private def throughItsLife(isLocked: Boolean): Unit = {
    var dir = directory("life")
    val safe = directory("safe")

    /** Whether the directory is as the copy of it says */
    def isAsTaken(dir: Path, taken: Path): Unit = contentsOf(dir).map((path, one) => path -> one._2) shouldBe
      contentsOf(taken).map((path, one) => path -> one._2)

    def after(step: String, scans: Int = 3)(change: => Any)(work: => Any): Unit = withClue(s"$step: ") {
      if (isLocked) setWritable(dir, isWritable = true)
      change: Unit
      val taken = Files.createTempDirectory(safe, "taken")
      FileUtils.copyDirectory(dir.toFile, taken.toFile)
      if (isLocked) setWritable(dir, isWritable = false)
      val before = contentsOf(dir)
      work: Unit
      for (_ <- 1 to scans) scanAndSettle(archive)
      contentsOf(dir) shouldBe before
      isAsTaken(dir, taken)
    }
    def move(from: String, to: String): Unit = {
      Files.createDirectories(dir.resolve(to).getParent)
      Files.move(dir.resolve(from), dir.resolve(to)): Unit
    }
    lazy val archive = external(dir, if (isLocked) "Locked" else "Open")

    try {
      after("indexed") {
        for ((path, n) <- (numbered(1 to 6) ++ numbered(1 to 6, in = "Trips/Lisbon/")).zipWithIndex)
          image(dir, path, size = 30 + n)
        written(dir, "People/bullock.jpg", Files.readAllBytes(TestResources.importFile("people/bullock.jpg")))
        Files.copy(dir.resolve("1.png"), dir.resolve("copy.png"))
        textFile(dir, "Trips/notes.txt")
        written(dir, "Trips/empty.png", Array.emptyByteArray)
        symbolicLink(dir.resolve("link.png"), dir.resolve("1.png"))
      }(())
      assume(!isLocked || !Files.isWritable(dir))
      originalsOf(archive) should have size 13
      val portrait = assetAt(archive, "People/bullock.jpg")
      people.getAllAssetFaces(portrait.persistedId) should have size 1

      after("worked on", scans = 1)(()) {
        workOn(portrait)
        testApp.service.assetEdit.autoStraighten(portrait.persistedId, EditRecipe.Identity): Unit
        eventually {
          val state = testApp.service.assetEdit.status(portrait.persistedId)
          state.renderedVersion shouldBe Some(state.editVersion)
        }
      }
      after("rewritten") {
        image(dir, "2.png", size = 70)
        val tagged = dir.resolve("3.png")
        Files.write(tagged, IntegrationTestUtil.pngWithTextChunk(Files.readAllBytes(tagged), "Comment", "tagged"))
      }(())
      for (path <- List("2.png", "3.png")) assetAt(archive, path).checksum shouldBe Sha256.hex(dir.resolve(path))
      after("moved") {
        move("4.png", "four.png")
        move("Trips", "2026/Travel")
      }(())
      (originalsOf(archive).values.toSet should contain).allOf("four.png", "2026/Travel/Lisbon/1.png")
      val five = Files.readAllBytes(dir.resolve("5.png"))
      after("removed")(Files.delete(dir.resolve("5.png")))(())
      (originalsOf(archive).size, statusOf(archive)) shouldBe (12, ExternalFolderStatus.Available)

      val kept = directory("kept")
      after("held") {
        FileUtils.copyDirectory(dir.resolve("2026").toFile, kept.toFile)
        FileUtils.deleteDirectory(dir.resolve("2026").toFile)
        Files.delete(dir.resolve("6.png"))
      }(())
      (originalsOf(archive).size, statusOf(archive)) shouldBe (12, ExternalFolderStatus.OnHold)
      after("decided")(()) {
        val hold = externalFolders.removalHold(archive.persistedId).get
        externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe 7
      }
      after("back again")(FileUtils.copyDirectory(kept.toFile, dir.resolve("2026").toFile))(())
      (originalsOf(archive).size, statusOf(archive)) shouldBe (11, ExternalFolderStatus.Available)

      val (first, before) = (dir, originalsOf(archive))
      val firstOnDisk = contentsOf(first)
      val wrong = directory("wrong")
      image(wrong, "1.png", size = 90)
      dir = wrong
      after("led to a wrong path")(())(editTo(archive, wrong))
      (originalsOf(archive), statusOf(archive)) shouldBe (before, ExternalFolderStatus.OnHold)
      dir = directory("relocated")
      after("relocated")(FileUtils.copyDirectory(first.toFile, dir.toFile, false))(editTo(archive, dir))
      (originalsOf(archive), statusOf(archive)) shouldBe (before, ExternalFolderStatus.Available)
      contentsOf(first) shouldBe firstOnDisk

      after("deleted", scans = 1)(()) {
        externalFolders.remove(archive.persistedId) shouldBe 11
        // A scan's removal and the Admin's took eight assets before. The six whose files came back came back with them, and
        // the other two stay Recoverable assets, with the eleven that the deletion kept
        allAssets.map(_.persistedId).toSet shouldBe recoverable
      }
      (recoverable.size, liveAssets) shouldBe (13, Set())
      after("restored")(()) {
        externalFolders.restore(archive.persistedId).restored should have size 11
        settle(archive)
      }
      (recoverable.size, liveAssets.size, statusOf(archive)) shouldBe (2, 11, ExternalFolderStatus.Available)
      after("back once more")(written(dir, "5.png", five))(())
      (recoverable.size, liveAssets.size) shouldBe (1, 12)
      after("deleted again", scans = 1)(())(externalFolders.remove(archive.persistedId) shouldBe 12)
      (recoverable.size, liveAssets) shouldBe (13, Set())
      after("purged now", scans = 0)(())(purgedNow(archive) should have size 13)
      isGone(archive)
      contentsOf(first) shouldBe firstOnDisk
    } finally if (isLocked) for (one <- Using.resource(Files.list(tempRoot))(_.iterator.asScala.toList)) setWritable(one, true)
  }

  test("Every file of the directory is as it was through the whole life of an External folder, but for what the user does") {

    /**
     * Setup:
     *
     * An External folder on a directory with images in several directories, one of them a portrait, a copy of one, a text file,
     * an empty file and a symbolic link. It is indexed. The portrait's asset is worked on and has an Edit that is rendered and
     * straightened. Then files are rewritten, moved and deleted, first one and then most of them, so that the External folder is
     * on a Removal hold until an Admin decides. The files come back, the path is edited to a wrong directory and then to a copy
     * of the right one whose files all have new times. The External folder is deleted and restored, a file whose asset a scan
     * removed comes back, and in the end the External folder is deleted again and purged now.
     *
     * Assertions:
     *
     * At each step the assets are those that the directory calls for: the files that come back bring back the assets that were
     * removed with them. The deletion of the External folder keeps its assets as Recoverable assets, beside those that were
     * removed before and did not come back, its Restore brings back those that it kept, and its Purge now purges them all. After
     * each step, every file of the directory has the name, the size, the modified time and the bytes that it has in a copy that
     * was taken before it. So has the directory that the External folder was led away from.
     */
    throughItsLife(isLocked = false)
  }

  test("An External folder goes through its whole life on a directory that the server cannot write to") {

    /**
     * Setup:
     *
     * As for the directory that the server may write to, but that it may write to none of the files and directories while it
     * scans or works on the assets.
     *
     * Assertions:
     *
     * All of it goes as it does there, and the directory is as it was.
     */
    assume(posixPermissions)
    throughItsLife(isLocked = true)
  }
}
