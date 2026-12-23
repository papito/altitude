package altitude.core.integration

import altitude.test.LoggedLine
import altitude.test.TestContext
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderSpec
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.Face
import altitude.core.models.KeptFile
import altitude.core.models.Person
import altitude.core.models.RemovalHold
import altitude.core.models.RemovedGone
import altitude.core.models.Settings
import altitude.core.models.Stats
import altitude.core.pipeline.PipelineTypes.TDataAssetWithContext
import altitude.core.service.ExternalFolderService
import altitude.core.service.ImportPipelineService
import altitude.core.service.scan.DirectoryWalk.Found
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256
import altitude.core.util.Util

/**
 * What happens to an External folder's assets whose files are gone from its directory: they are removed with all that is made of
 * them, but only where that is certain, and otherwise kept, or held for an Admin to decide.
 */
@DoNotDiscover class ExternalFolderRemovalTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def people = testApp.service.person
  private def library = testApp.service.library

  /** The paths of the originals that the External folder remembers, whether or not they are there */
  private def remembered(archive: ExternalFolder): Set[String] = originalsOf(archive).values.toSet

  private def refusalOf(decision: => Any): String = intercept[IllegalOperationException](decision).msg

  /** The lines about a Removal hold that `work` logs at INFO or above */
  private def holdLines(work: => Any): Seq[String] = LoggedLine
    .during(work)
    .filter(line => line.level.isGreaterOrEqual(Level.INFO) && line.message.contains("Removal hold"))
    .map(line => s"${line.level} ${if (line.message.contains("no longer")) "ended" else "begun"}")

  test("A missing file's asset becomes recoverable after two confirming scans or Admin removal") {

    /**
     * Setup:
     *
     * An External folder with four assets. One of them, alone in its directory, is in an album and a Location and has a metadata
     * value, an Edit and the Faces of three people, each their cover: a named one, one with a Face on another asset too, and one
     * with no other. Its file is deleted. The second scan that finds it gone removes it; or, with a removal limit of 1, puts the
     * External folder on a Removal hold, and an Admin removes it.
     *
     * Assertions:
     *
     * The first scan that misses the file removes nothing: the asset is still in every search, and its original is unavailable.
     * Once removed, it is out of the Library at once: out of its album and Location, the stats, the Trash and every search, its
     * folder is not listed and its file is no longer remembered. It is a Recoverable asset: its row stays, in the Trash and
     * marked for purging, stamped with the time of its removal, beside where its file was (the External folder, the path, the
     * size and the volume) and the album and the Location it was in. None of it is handed to the purge queue: after a later purge
     * has gone through the queue, its row, metadata value, Edit, Faces with their images and Preview are all there. The people no
     * longer count it. The named one and the one with no other Face have no cover, the second has their other Face as cover, and
     * each move is kept. The unnamed Person with no other Face stays. The removal is logged at INFO, with the count and the
     * External folder.
     *
     * Edge cases:
     *
     * The other assets and their files are as they were. The album and the Location still exist, and the stats' repair finds
     * nothing to repair.
     */
    withClue("by a scan: ")(removedAndKept(isByAdmin = false))
    withClue("by an Admin: ")(withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "1")(removedAndKept(isByAdmin = true)))
  }

  private def removedAndKept(isByAdmin: Boolean): Unit = {
    val dir = directory()
    val archive = withImages(dir, List("Trips/tram.png", "a.png", "b.png", "c.png"))
    val List(tram, other) = List("Trips/tram.png", "a.png").map(assetAt(archive, _)): @unchecked
    workOn(tram)
    val shared = people.addPerson(Person())
    testContext.addTestFace(shared, tram, TestContext.unitVector(1), withFiles = true)
    val otherFace = testContext.addTestFace(shared, other, TestContext.unitVector(2), withFiles = true)
    val faces = people.getAssetFaces(tram.persistedId)
    def faceOf(person: Person): String = faces.find(_.personId == person.id).get.persistedId
    people.setFaceAsCover(shared.persistedId, faceOf(shared))
    val List(named, alone) =
      people.getAssetFacesWithPeople(tram.persistedId).map(_._2).filterNot(_.id == shared.id).sortBy(!_.isNamed): @unchecked
    val (album, location) = (
      testApp.service.album.getAlbumsOfAsset(tram.persistedId).head,
      testApp.service.location.getLocationsOfAsset(tram.persistedId).head)
    val (stats, work, made) = (storedStats, workOf(tram.persistedId), rowsMadeOf(tram.persistedId))

    Files.delete(dir.resolve("Trips/tram.png"))
    val onDisk = aged(dir)
    scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    workOf(tram.persistedId) shouldBe work
    assets.getById(tram.persistedId).isRecycled shouldBe false
    assets.originalOf(tram) shouldBe None
    storedStats shouldBe stats

    val before = Util.utcNow.toLocalDateTime
    val lines = LoggedLine.during {
      scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
      if (isByAdmin) {
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        val hold = externalFolders.removalHold(archive.persistedId).get
        externalFolders.removeGone(archive.persistedId, hold.bound) shouldBe RemovedGone(1, 0, Nil)
      }
    }
    val after = Util.utcNow.toLocalDateTime
    lines
      .filter(line => line.level == Level.INFO && line.message.startsWith("Removed 1 assets"))
      .map(_.message) should have size 1
    lines.exists(_.message.contains(archive.persistedId)) shouldBe true

    liveAssets should not contain tram.persistedId
    library.idsInTrash(Set(tram.persistedId)) shouldBe empty
    testApp.service.album.getAssetIds(album.persistedId) shouldBe empty
    testApp.service.location.getAssetIds(location.persistedId) shouldBe empty
    mirroredFolders(archive) shouldBe empty
    remembered(archive) shouldBe Set("a.png", "b.png", "c.png")
    storedStats shouldBe stats
      .updated(Stats.SORTED_ASSETS, stats(Stats.SORTED_ASSETS) - 1)
      .updated(Stats.SORTED_BYTES, stats(Stats.SORTED_BYTES) - tram.sizeBytes)
    keptOf(tram.persistedId) shouldBe Kept(
      isRecoverable = true,
      Some((archive.persistedId, "Trips/tram.png", tram.sizeBytes, None)),
      Set(album.persistedId, location.persistedId))
    val removedAt = testApp.txManager.asReadOnly(testApp.DAO.asset.getRecycledAt(Set(tram.persistedId)))(tram.persistedId)
    removedAt should ((be >= before).and(be <= after))

    afterThePurgeQueue()
    (keptOf(tram.persistedId).isRecoverable, rowsMadeOf(tram.persistedId)) shouldBe (true, made)
    testApp.service.fileStore.getPreviewById(tram.persistedId).data should not be empty
    for (face <- faces) testApp.service.fileStore.getDisplayFaceById(face.persistedId).data should not be empty
    List(named, alone, shared).map(person => people.getById(person.persistedId)).map(p => (p.coverFaceId, p.numOfFaces)) shouldBe
      List((None, 0), (None, 0), (otherFace.id, 1))
    coversMovedOf(named, alone, shared) shouldBe Set(
      (named.persistedId, faceOf(named), None),
      (alone.persistedId, faceOf(alone), None),
      (shared.persistedId, faceOf(shared), otherFace.id))

    testApp.service.album.getById(album.persistedId).name shouldBe album.name
    testApp.service.location.getById(location.persistedId).name shouldBe location.name
    testApp.service.stats.reconcile() shouldBe empty
    importsOf(archive) should have size 1
    contentsOf(dir) shouldBe onDisk
  }

  test("Each Recoverable asset retains its original path regardless of removal cause, and live assets have no recovery path") {

    /**
     * Setup:
     *
     * An External folder with six assets. A scan removes the asset of a file that is gone. With a removal limit of 2, two more
     * files go, and an Admin removes the assets on the Removal hold. The removal of another asset fails before it commits. Then
     * the External folder is deleted.
     *
     * Assertions:
     *
     * After each step every Recoverable asset of the Library has a row of where its file was, and every such row belongs to a
     * Recoverable asset: one, then three, and all six once the deletion has kept the three live assets too. The removal that
     * failed leaves its asset live, with no row.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 6))
    val all = numbered(1 to 6).map(path => path -> assetAt(archive, path)).toMap
    def ids(paths: Seq[String]): Set[String] = paths.map(all(_).persistedId).toSet
    def heldTo(expected: Set[String]): Unit = (unheld, recoverable) shouldBe ((Set(), Set()), expected)

    Files.delete(dir.resolve("1.png"))
    scanTwice(archive)
    heldTo(ids(List("1.png")))

    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "2") {
      for (path <- numbered(2 to 3)) Files.delete(dir.resolve(path))
      scanTwice(archive)
      val hold = externalFolders.removalHold(archive.persistedId).get
      externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe 2
    }
    heldTo(ids(numbered(1 to 3)))

    val refused = IllegalStateException("Refused by the test")
    intercept[IllegalStateException](library.removeExternalAssets(archive.persistedId)(ids(List("4.png")))(_ => throw refused))
    liveAssets should contain(all("4.png").persistedId)
    heldTo(ids(numbered(1 to 3)))

    externalFolders.remove(archive.persistedId) shouldBe 3
    heldTo(ids(numbered(1 to 6)))
  }

  test("The first scan after restart, resume or outage does not confirm a previously missed file is gone") {

    /**
     * Setup:
     *
     * External folders with four assets and a text file. The file of one asset and the text file are deleted, and a scan misses
     * both. Then the server is restarted, simulated by a new service; or the External folder is paused and resumed; or its
     * directory goes, a scan finds the External folder unavailable, and the directory comes back; or it is deleted, and minutes
     * later restored, which starts the first scan after that.
     *
     * Assertions:
     *
     * Minutes later the first scan after that misses both files and removes nothing: the asset is there, and both files are
     * remembered. The next scan, 90 seconds after it, removes the asset and forgets both files.
     *
     * Edge cases:
     *
     * Where nothing happened in between, the scan minutes later removes the asset and forgets both files.
     */
    for (gap <- List("nothing", "a stop", "a pause", "an outage", "a deletion and Restore")) withClue(s"$gap: ") {
      val dir = directory()
      for ((path, n) <- numbered(1 to 4).zipWithIndex) image(dir, path, size = 30 + n)
      textFile(dir, "notes.txt")
      val archive = external(dir, name = s"Archive, $gap")
      scanTwice(archive) shouldBe ScanResult.Scanned(5)
      val asset = assetAt(archive, "1.png")
      List("1.png", "notes.txt").foreach(path => Files.delete(dir.resolve(path)))
      scanAndSettle(archive)

      val id = archive.persistedId
      val service = gap match {
        case "a stop" => new ExternalFolderService(testApp)
        case "a pause" =>
          externalFolders.pause(id)
          externalFolders.resume(id)
          externalFolders
        case "an outage" =>
          val away = directory("away").resolve("all")
          Files.move(dir, away)
          scanAndSettle(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.Unavailable
          Files.move(away, dir)
          externalFolders
        case "a deletion and Restore" =>
          externalFolders.remove(id) shouldBe 4
          externalFolders
        case _ => externalFolders
      }
      // Whether the asset is in the Library, and how many of the two files are remembered
      def left: (Boolean, Int) =
        (liveAssets.contains(asset.persistedId), memory(archive).keySet.intersect(Set("1.png", "notes.txt")).size)

      testContext.letExternalFilesRest(Duration.ofMinutes(5))
      if (gap == "a deletion and Restore") {
        externalFolders.restore(id).restored should contain(asset.persistedId)
        settle(archive)
      } else scan(archive, service = service) shouldBe ScanResult.Scanned(0)
      left shouldBe (if (gap == "nothing") (false, 0) else (true, 2))
      testContext.letExternalFilesRest(Duration.ofSeconds(C.GONE_REST_SECONDS))
      scan(archive, service = service) shouldBe ScanResult.Scanned(0)
      left shouldBe (false, 0)
    }
  }

  test("After removal commits, cover reassignment can fail without reversing the removal") {

    /**
     * Setup:
     *
     * External folders with three assets each. A Person has a Face on one of them, which is their cover, and one on another, and
     * the file of the first is deleted. Two scans remove its asset, while the database allows or refuses the change of the
     * Person's cover.
     *
     * Assertions:
     *
     * Where the cover can move, the Person has their other Face as cover once the removal is done, and the move is kept. Where it
     * cannot, the removal still stands: the asset is a Recoverable asset with a row of where its file was, and the Person no
     * longer counts it, while their cover stays on its Face and no move is kept. That is logged at ERROR.
     */
    for (isRefused <- List(false, true)) withClue(s"refused: $isRefused: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 3))
      val List(asset, other) = numbered(1 to 2).map(assetAt(archive, _)).toList: @unchecked
      val person = people.addPerson(Person())
      val cover = testContext.addTestFace(person, asset, TestContext.unitVector(1))
      val otherFace = testContext.addTestFace(person, other, TestContext.unitVector(2))
      people.setFaceAsCover(person.persistedId, cover.persistedId)
      Files.delete(dir.resolve("1.png"))
      scanAndSettle(archive)

      val letGo = if (isRefused) refuse("UPDATE OF cover_face_id", "person", person.persistedId) else () => ()
      val lines =
        try LoggedLine.during(scanAndSettle(archive))
        finally letGo()
      keptOf(asset.persistedId).place.map(_._2) shouldBe Some("1.png")
      keptOf(asset.persistedId).isRecoverable shouldBe true
      val stored = people.getById(person.persistedId)
      stored.numOfFaces shouldBe 1
      val moved = coversMovedOf(person)
      if (isRefused) {
        (stored.coverFaceId, moved) shouldBe (cover.id, Set())
        lines.exists(line => line.level == Level.ERROR && line.message.contains("covers")) shouldBe true
      } else {
        (stored.coverFaceId, moved) shouldBe (otherFace.id, Set((person.persistedId, cover.persistedId, otherFace.id)))
        lines.filter(_.level == Level.ERROR) shouldBe empty
      }
    }
  }

  test("A removal inside a caller's transaction moves covers only after it commits") {

    /**
     * Setup:
     *
     * An External folder with three assets. A Person has their cover on a Face of the first and another Face on the second. The
     * first asset is removed inside a transaction that the caller opened.
     *
     * Assertions:
     *
     * Inside the caller's transaction the Person's cover is still on the first asset's Face and no move is kept. Once it has
     * committed, their cover is their other Face and the move is kept.
     */
    val archive = withImages(directory(), numbered(1 to 3))
    val List(asset, other) = numbered(1 to 2).map(assetAt(archive, _)).toList: @unchecked
    val person = people.addPerson(Person())
    val cover = testContext.addTestFace(person, asset, TestContext.unitVector(1))
    val otherFace = testContext.addTestFace(person, other, TestContext.unitVector(2))
    people.setFaceAsCover(person.persistedId, cover.persistedId)
    def coverAndMoves = (people.getById(person.persistedId).coverFaceId, coversMovedOf(person))

    testApp.txManager.withTransaction {
      library.removeExternalAssets(archive.persistedId)(Set(asset.persistedId))(_ => ()) shouldBe 1
      coverAndMoves shouldBe (cover.id, Set())
    }

    coverAndMoves shouldBe (otherFace.id, Set((person.persistedId, cover.persistedId, otherFace.id)))
  }

  test("Removal gives affected People their best remaining Face or no cover and preserves live assets' covers") {

    /**
     * Setup:
     *
     * An External folder with five assets. Three people have their cover on the first. One has Faces on the second, third and
     * fourth too, the best of them on the second and the next best on the fourth; one has a Face on the third; one has no other.
     * The first two assets are removed at once. Then the covers are asked to move off two live assets, as when a Restore commits
     * between a removal and the move of its covers.
     *
     * Assertions:
     *
     * Each Person has as cover their best Face on a remaining asset, or none, and each move is kept. The covers on the live
     * assets' Faces stay, with no move kept.
     */
    val archive = withImages(directory(), numbered(1 to 5))
    val List(one, two, three, four) = numbered(1 to 4).map(assetAt(archive, _)).toList: @unchecked
    val List(many, single, alone) = List.fill(3)(people.addPerson(Person())): @unchecked
    var faces = 0
    def faceOf(person: Person, asset: Asset, score: Double): Face = {
      faces += 1
      testContext.addTestFace(person, asset, TestContext.unitVector(faces), detectionScore = score, x1 = faces)
    }
    val covers = List(many, single, alone).map(person => person -> faceOf(person, one, 0.99))
    faceOf(many, two, 0.98)
    faceOf(many, three, 0.7)
    val best = faceOf(many, four, 0.8)
    val only = faceOf(single, three, 0.7)
    for ((person, cover) <- covers) people.setFaceAsCover(person.persistedId, cover.persistedId)
    def coverOf(person: Person): Option[String] = people.getById(person.persistedId).coverFaceId

    library.removeExternalAssets(archive.persistedId)(Set(one, two).map(_.persistedId))(_ => ()) shouldBe 2

    List(many, single, alone).map(coverOf) shouldBe List(best.id, only.id, None)
    val moved = covers
      .zip(List(best.id, only.id, None))
      .map { case ((person, cover), next) => (person.persistedId, cover.persistedId, next) }
      .toSet
    coversMovedOf(many, single, alone) shouldBe moved

    people.moveCoversOffRecoverable(Set(three, four).map(_.persistedId))
    (coverOf(many), coverOf(single)) shouldBe (best.id, only.id)
    coversMovedOf(many, single, alone) shouldBe moved
  }

  test("Removal waits for album or Location deletion and saves only the memberships that remain") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder with three assets, one of which is in two albums and at two Locations. One of the albums,
     * or of the Locations, is deleted, and the removal of the asset waits for the delete to commit.
     *
     * Assertions:
     *
     * The removal goes through, and keeps the memberships in the albums and Locations that are left.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (kind <- List("album", "Location")) withClue(s"$kind: ") {
      val archive = withImages(directory(), numbered(1 to 3))
      val id = assetAt(archive, "1.png").persistedId
      val albums = List.fill(2)(testApp.service.album.addAssetsToNewAlbum(s"Album ${BaseDao.genId}", Set(id))._1.persistedId)
      val locations = List.fill(2)(testApp.service.location.addLocation(s"Place ${BaseDao.genId}", 1, 2).persistedId)
      locations.foreach(testApp.service.location.addAssets(_, Set(id)))
      val gone = if (kind == "album") albums.head else locations.head

      def delete(): Unit =
        if (kind == "album") testApp.service.album.deleteById(gone): Unit else testApp.service.location.deleteById(gone): Unit
      contend(delete(), library.removeExternalAssets(archive.persistedId)(Set(id))(_ => ()) shouldBe 1)

      val kept = keptOf(id)
      (kept.isRecoverable, kept.memberships) shouldBe (true, (albums ++ locations).toSet - gone)
    }
  }

  test("A Removal hold applies above half the files or at the removal limit") {

    /**
     * Setup:
     *
     * External folders with 10 assets, where the files of 4, 5 or 6 are deleted at once, under the removal limit of 50. Then ones
     * with 12, where 3 or 4 are, under a limit of 4.
     *
     * Assertions:
     *
     * Of 10, 4 or 5 are removed, but none with 6 gone. Of 12 under the limit of 4, 3 are removed, but none with 4 gone. Where
     * none is removed the External folder is on a Removal hold, which is logged once, as a warning, and the missing files are
     * remembered as gone.
     */
    for (
      (count, gone, limit, isHeld) <- List(
        (10, 4, 50, false),
        (10, 5, 50, false),
        (10, 6, 50, true),
        (12, 3, 4, false),
        (12, 4, 4, true))
    )
      withClue(s"$gone of $count gone, limit $limit: ") {
        withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, limit.toString) {
          val dir = directory()
          val archive = withImages(dir, numbered(1 to count))
          numbered(1 to gone).foreach(path => Files.delete(dir.resolve(path)))
          val lines = holdLines {
            scanAndSettle(archive)
            statusOf(archive) shouldBe ExternalFolderStatus.Available
            for (_ <- 1 to 3) scanAndSettle(archive)
          }

          statusOf(archive) shouldBe (if (isHeld) ExternalFolderStatus.OnHold else ExternalFolderStatus.Available)
          lines shouldBe (if (isHeld) List("WARN begun") else Nil)
          remembered(archive) should have size (if (isHeld) count else count - gone)
          memory(archive).values.count(_._1 == State.Gone) shouldBe (if (isHeld) gone else 0)
          externalFolders.removalHold(archive.persistedId).map(hold => (hold.assets, hold.otherFiles, hold.changed)) shouldBe
            Option.when(isHeld)((gone, 0, 0))
        }
      }
  }

  test("Disconnecting and reconnecting a volume preserves its assets regardless of the mount point contents or elapsed time") {

    /**
     * Setup:
     *
     * An External folder with five assets, each with work done on it, and a text file. The directory is moved away, as a volume
     * is unmounted, and leaves nothing, an empty directory, one with a file that was written there without the volume, or one
     * with system files. The External folder is scanned for as long as a week.
     *
     * Assertions:
     *
     * No asset is removed or moved, and each keeps its work. Without the directory or with an empty one it is unavailable. With
     * anything in it the files are gone, so it is on a Removal hold. Once the volume is back the next scan finds it available,
     * with the files where they were, and reads none of them again. The hold ends by itself.
     *
     * Edge cases:
     *
     * An External folder that is paused meanwhile is unchanged after its resume.
     */
    for (left <- List("nothing", "an empty directory", "a stray file", "a file of the system")) withClue(s"$left is left: ") {
      val volume = directory().resolve("volume")
      Files.createDirectory(volume)
      textFile(volume, "notes.txt")
      for ((path, n) <- numbered(1 to 5, in = "DCIM/").zipWithIndex) image(volume, path, size = 30 + n)
      val archive = external(volume, name = s"Archive, $left")
      scanTwice(archive) shouldBe ScanResult.Scanned(6)
      val before = originalsOf(archive)
      before.keys.foreach(id => workOn(assets.getById(id)))
      val work = before.keys.map(id => id -> workOf(id)).toMap

      val away = directory("away").resolve("volume")
      Files.move(volume, away)
      if (left != "nothing") Files.createDirectory(volume)
      if (left == "a stray file") textFile(volume, "written-without-the-volume.txt")
      if (left == "a file of the system") written(volume, ".DS_Store", "x".getBytes)
      val isEmpty = !Files.exists(volume) || left == "an empty directory"
      val lines = holdLines {
        for (time <- List(Duration.ofMinutes(2), Duration.ofHours(2), Duration.ofDays(7), Duration.ofDays(1))) {
          scanAndSettle(archive)
          testContext.letExternalFilesRest(time)
        }
        statusOf(archive) shouldBe (if (isEmpty) ExternalFolderStatus.Unavailable else ExternalFolderStatus.OnHold)
        originalsOf(archive) shouldBe before
        liveAssets.intersect(before.keySet) shouldBe before.keySet
        externalFolders.pause(archive.persistedId)
        scanAndSettle(archive)
        externalFolders.resume(archive.persistedId)

        FileUtils.deleteDirectory(volume.toFile)
        Files.move(away, volume)
        scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
      }

      lines shouldBe (if (isEmpty) Nil else List("WARN begun", "INFO ended"))
      statusOf(archive) shouldBe ExternalFolderStatus.Available
      originalsOf(archive) shouldBe before
      before.values.map(path => memory(archive)(path)).toSet shouldBe Set((State.Indexed, 0))
      before.keys.map(id => id -> workOf(id)).toMap shouldBe work
      scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    }
  }

  test("Losing a volume mounted inside the directory preserves its assets regardless of count") {

    /**
     * Setup:
     *
     * An External folder with 12 assets, three of them in "usb", where a volume is mounted: the test writes what the scans would
     * note, since it cannot mount one. The volume goes, and its mount point stays, empty or with a stray file, or goes with it.
     *
     * Assertions:
     *
     * The three are held, though they are fewer than half and than the limit. Once the volume is back they are as they were.
     *
     * Edge cases:
     *
     * The same three in a directory that is not on a volume are removed, whether it is deleted or emptied.
     */
    for (isVolume <- List(true, false); left <- List("nothing", "an empty directory", "a stray file"))
      withClue(s"volume: $isVolume, $left is left: ") {
        val dir = directory()
        val archive = withImages(dir, numbered(1 to 9) ++ numbered(1 to 3, in = "usb/"))
        val before = originalsOf(archive)
        if (isVolume) testContext.noteVolume(archive, "usb")

        val away = directory("away").resolve("usb")
        Files.move(dir.resolve("usb"), away)
        if (left != "nothing") Files.createDirectory(dir.resolve("usb"))
        if (left == "a stray file") textFile(dir, "usb/written-without-the-volume.txt")
        for (_ <- 1 to 4) scanAndSettle(archive)
        statusOf(archive) shouldBe (if (isVolume) ExternalFolderStatus.OnHold else ExternalFolderStatus.Available)
        remembered(archive) should have size (if (isVolume) 12 else 9)

        if (isVolume) {
          FileUtils.deleteDirectory(dir.resolve("usb").toFile)
          Files.move(away, dir.resolve("usb"))
          scanAndSettle(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.Available
          originalsOf(archive) shouldBe before
        }
      }
  }

  test("Unmounting and remounting a real volume preserves assets at the External folder path or within it") {

    /**
     * Setup:
     *
     * A disk image, which macOS lets any account make and mount; elsewhere the test is cancelled. It holds four files, one of
     * which is deleted before the unmount, and is mounted at "usb" in the directory of an External folder with nine files of its
     * own; another External folder is at the mount point of a second image. Both are unmounted, and mounted again a week later.
     *
     * Assertions:
     *
     * The walk recognizes the files that are on the volume. While it is away the first External folder is on a Removal hold and
     * the second unavailable, and each has all its assets. Then both are available, with every asset's original where it was.
     *
     * Edge cases:
     *
     * A file deleted from the volume while it is there is removed as any other.
     */
    assume(System.getProperty("os.name").startsWith("Mac"))
    def run(command: String*): Unit = {
      val process = new ProcessBuilder(command*).redirectErrorStream(true).start()
      val output = new String(process.getInputStream.readAllBytes)
      withClue(output)(process.waitFor() shouldBe 0)
    }
    val images = directory("images")
    val List(dir, mounts) = List("shown", "mounts").map(directory(_)): @unchecked
    val List(nested, whole) = List(dir.resolve("usb"), mounts.resolve("whole")).map(Files.createDirectory(_)): @unchecked
    val volumes = List("nested" -> nested, "whole" -> whole)
    def mount(): Unit =
      for ((name, at) <- volumes)
        run("hdiutil", "attach", "-nobrowse", "-mountpoint", at.toString, images.resolve(s"$name.dmg").toString)
    def unmount(): Unit = for ((_, at) <- volumes) run("hdiutil", "detach", "-force", at.toString)

    for ((name, _) <- volumes)
      run("hdiutil", "create", "-size", "8m", "-fs", "HFS+", "-volname", name, images.resolve(s"$name.dmg").toString)
    mount()
    var isMounted = true
    try {
      val archive = withImages(dir, numbered(1 to 9) ++ numbered(1 to 4, in = "usb/"))
      val second = withImages(whole, numbered(1 to 4, in = "DCIM/"), size = 60)
      testContext.externalMemory(archive).map(_.volume).distinct.toSet shouldBe Set(None, Some("usb"))
      testContext.externalMemory(second).map(_.volume).distinct shouldBe List(None)
      val gone = assetAt(archive, "usb/4.png")
      Files.delete(nested.resolve("4.png"))
      for (_ <- 1 to 2) scanAndSettle(archive)
      keptOf(gone.persistedId).isRecoverable shouldBe true
      val before = originalsOf(archive) ++ originalsOf(second)

      unmount()
      isMounted = false
      for (_ <- 1 to 3; externalFolder <- List(archive, second)) scanAndSettle(externalFolder)
      testContext.letExternalFilesRest(Duration.ofDays(7))
      for (externalFolder <- List(archive, second)) scanAndSettle(externalFolder)
      (statusOf(archive), statusOf(second)) shouldBe (ExternalFolderStatus.OnHold, ExternalFolderStatus.Unavailable)
      originalsOf(archive) ++ originalsOf(second) shouldBe before

      mount()
      isMounted = true
      for (externalFolder <- List(archive, second)) scanAndSettle(externalFolder)
      (statusOf(archive), statusOf(second)) shouldBe (ExternalFolderStatus.Available, ExternalFolderStatus.Available)
      originalsOf(archive) ++ originalsOf(second) shouldBe before
      before.keys.foreach(id => assets.originalOf(assets.getById(id)) should not be empty)
    } finally if (isMounted) unmount()
  }

  test("An unlistable directory leaves its assets intact regardless of elapsed time") {

    /**
     * Setup:
     *
     * An External folder with three assets in "private" and one beside it. The server can then no longer list "private", as a
     * scan finds. After that the file beside it is deleted, and three more are put in its place.
     *
     * Assertions:
     *
     * After a week the three are there with their files still remembered, and the External folder is available, with a note. The
     * asset of the deleted file is removed. Once the directory can be listed, nothing has changed for the three.
     */
    assume(posixPermissions)
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3, in = "private/") :+ "beside.png")
    val before = originalsOf(archive)
    val beside = assetAt(archive, "beside.png")

    withPermissions("---------", dir.resolve("private")) {
      scanAndSettle(archive)
      Files.delete(dir.resolve("beside.png"))
      for (n <- 4 to 6) image(dir, s"$n.png", size = 60 + n)
      for (_ <- 1 to 3) scanAndSettle(archive)
      testContext.letExternalFilesRest(Duration.ofDays(7))
      scanAndSettle(archive)
      statusOf(archive) shouldBe ExternalFolderStatus.Available
      stored(archive).scanNote should not be empty
      for (path <- numbered(1 to 3, in = "private/")) memory(archive)(path) shouldBe (State.Indexed, 0)
      liveAssets should not contain beside.persistedId
    }

    scanAndSettle(archive)
    before.removed(beside.persistedId).toSet.subsetOf(originalsOf(archive).toSet) shouldBe true
  }

  test("A possible original prevents removal, and an unreadable one requires Admin approval") {

    /**
     * Setup:
     *
     * An External folder with four assets. The file of one is deleted, and a new one of its size is there. The server may not
     * read it, so it runs out of attempts; it becomes readable once the External folder is on hold.
     *
     * Assertions:
     *
     * For a day the asset is there, and the External folder available. Then it is on a Removal hold. Once the server may read the
     * file, which no change of the file signals, the next scan does, and where its content is different the Admin's removal goes
     * through.
     *
     * Edge cases:
     *
     * Where its content is the same, the asset has it as its original, and the hold has ended.
     */
    for (isSame <- List(false, true)) withClue(s"the same file: $isSame: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 4))
      val asset = assetAt(archive, "1.png")
      val content = Files.readAllBytes(dir.resolve("1.png"))
      Files.delete(dir.resolve("1.png"))
      val secret = if (isSame) written(dir, "secret.png", content) else image(dir, "secret.png", size = 30)

      withPermissions("---------", secret) {
        for (_ <- 1 to 6) scanAndSettle(archive)
        memory(archive)("secret.png") shouldBe (State.Parked, 3)
        (statusOf(archive), remembered(archive)) shouldBe (ExternalFolderStatus.Available, numbered(1 to 4).toSet)
        testContext.letExternalFilesRest(Duration.ofDays(1))
        scanAndSettle(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        liveAssets should contain(asset.persistedId)
      }

      scanAndSettle(archive)
      if (isSame) {
        (statusOf(archive), originalsOf(archive)(asset.persistedId)) shouldBe (ExternalFolderStatus.Available, "secret.png")
      } else {
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        val hold = externalFolders.removalHold(archive.persistedId).get
        externalFolders.removeGone(archive.persistedId, hold.bound) shouldBe RemovedGone(removed = 1, kept = 0, firstKept = Nil)
        keptOf(asset.persistedId).isRecoverable shouldBe true
        statusOf(archive) shouldBe ExternalFolderStatus.Available
      }
    }
  }

  test("The directory is checked again before removal, and a file found at any path keeps its asset") {

    /**
     * Setup:
     *
     * External folders with five assets. A first scan has found one file gone. While the next scan hands over a new file, after
     * its walk, the missing one comes back, at its path or at another one; or the directory goes; or the External folder is
     * paused, or edited to another path.
     *
     * Assertions:
     *
     * That scan removes nothing. The scans after it have the asset's original where it is, or find the External folder closed.
     *
     * Edge cases:
     *
     * Where nothing happens meanwhile, that same scan removes the asset.
     */
    for (meanwhile <- List("nothing", "back", "moved", "directory gone", "paused", "edited")) withClue(s"$meanwhile: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 5))
      val asset = assetAt(archive, "1.png")
      val away = directory("away")
      Files.move(dir.resolve("1.png"), away.resolve("1.png"))
      image(dir, "new.png", size = 70)
      scanAndSettle(archive)
      val repository = testContext.repository

      withPipeline(pipelineThat(asAdmin(repository) {
        meanwhile match {
          case "back" => Files.move(away.resolve("1.png"), dir.resolve("1.png")): Unit
          case "moved" => Files.move(away.resolve("1.png"), Files.createDirectory(dir.resolve("Trips")).resolve("1.png")): Unit
          case "directory gone" => Files.move(dir, away.resolve("all")): Unit
          case "paused" => externalFolders.pause(archive.persistedId)
          case "edited" => externalFolders.update(archive.persistedId, ExternalFolderSpec(s"Edited $dir", away.toString)): Unit
          case _ => ()
        }
      }))(scan(archive, _)) shouldBe ScanResult.Scanned(1)
      settle(archive)

      liveAssets.contains(asset.persistedId) shouldBe (meanwhile != "nothing")
      if (meanwhile == "back" || meanwhile == "moved") {
        testContext.letExternalFilesRest()
        scanTwice(archive)
        originalsOf(archive)(asset.persistedId) shouldBe (if (meanwhile == "back") "1.png" else "Trips/1.png")
      }
    }
  }

  test("A Removal hold preserves assets until every missing file returns, while scanning continues to index and follow files") {

    /**
     * Setup:
     *
     * An External folder with ten assets and a removal limit of 4. The files of four are gone, and it is on a Removal hold. Then
     * one more is deleted and one is moved, a new one is added, and the four come back: one as it was, one under another name,
     * one with its directory renamed, and at last the fourth.
     *
     * Assertions:
     *
     * The one that is deleted is held with the four, though it is only one. The moved one keeps its asset, and the new one is
     * imported. The files that come back are their assets' originals as before, one after another, and the hold lasts while any
     * file is gone, the deleted one included. Once the last is back it ends, with one line in the log.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "4") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 10))
      val before = originalsOf(archive)
      def idOf(path: String): String = before.find(_._2 == path).get._1
      val away = directory("away")
      def takeAway(path: String): Unit = Files.move(dir.resolve(path), away.resolve(path)): Unit
      numbered(1 to 4).foreach(takeAway)

      val lines = holdLines {
        scanTwice(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        takeAway("5.png")
        Files.move(dir.resolve("6.png"), dir.resolve("six.png"))
        image(dir, "new.png", size = 70)
        scanTwice(archive) shouldBe ScanResult.Scanned(1)
        memory(archive).filter(_._2._1 == State.Gone).keySet shouldBe numbered(1 to 5).toSet
        externalFolders.removalHold(archive.persistedId).map(hold => (hold.assets, hold.firstGone)) shouldBe
          Some((5, numbered(1 to 5).toList))
        originalsOf(archive)(idOf("6.png")) shouldBe "six.png"

        Files.move(away.resolve("1.png"), dir.resolve("1.png"))
        Files.move(away.resolve("2.png"), dir.resolve("two.png"))
        Files.move(away.resolve("3.png"), Files.createDirectory(dir.resolve("Renamed")).resolve("3.png"))
        scanTwice(archive)
        memory(archive)("1.png") shouldBe (State.Indexed, 0)
        List("2.png", "3.png").map(path => originalsOf(archive)(idOf(path))) shouldBe List("two.png", "Renamed/3.png")
        (statusOf(archive), memory(archive).count(_._2._1 == State.Gone)) shouldBe (ExternalFolderStatus.OnHold, 2)

        Files.move(away.resolve("4.png"), dir.resolve("4.png"))
        scanTwice(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        Files.move(away.resolve("5.png"), dir.resolve("5.png"))
        scanAndSettle(archive)
        statusOf(archive) shouldBe ExternalFolderStatus.Available
      }
      lines shouldBe List("WARN begun", "INFO ended")
      before.keySet.subsetOf(liveAssets) shouldBe true
      externalFolders.removalHold(archive.persistedId) shouldBe None
      scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
    }
  }

  test("Approval rechecks the displayed Removal hold and affects only files the Admin saw") {

    /**
     * Setup:
     *
     * An External folder with eight assets and three text files, with a removal limit of 3. The files of three assets and a text
     * file are gone, and held. The Admin asks to remove what was shown after something has changed on the disk that no scan has
     * seen: a file is back at its path; one is back under another name; one more is gone.
     *
     * Assertions:
     *
     * With a file back at its path nothing is removed, and the Admin is told to look again. Shown again, the one that is nowhere
     * is removed with the text file. The one that is back under another name stays on hold, as that file was not read yet, and
     * the result says so. The one that went meanwhile is not removed with them, as it was not shown. The next scan gives the
     * first its file, which ends the hold, and removes the second, as it is only one.
     *
     * Edge cases:
     *
     * The text file is no longer remembered either. Asking again for what was already removed removes nothing. Where every file
     * is back by the time the Admin asks, nothing is removed, and the hold ends at once.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "3") {
      val dir = directory()
      for (n <- 1 to 3) textFile(dir, s"$n.txt", text = "x" * n)
      for ((path, n) <- numbered(1 to 8).zipWithIndex) image(dir, path, size = 30 + n)
      val archive = external(dir)
      scanTwice(archive) shouldBe ScanResult.Scanned(11)
      val before = originalsOf(archive).map(_.swap)
      val away = directory("away")
      for (path <- numbered(1 to 3) :+ "1.txt") Files.move(dir.resolve(path), away.resolve(path))
      scanTwice(archive)
      def shown: RemovalHold = externalFolders.removalHold(archive.persistedId).get
      def remove(hold: RemovalHold): RemovedGone = externalFolders.removeGone(archive.persistedId, hold.bound)
      val first = shown
      (first.assets, first.otherFiles, first.changed, first.firstGone) shouldBe
        (3, 1, 0, List("1.png", "1.txt", "2.png", "3.png"))

      Files.move(away.resolve("1.png"), dir.resolve("1.png"))
      refusalOf(remove(first)) shouldBe E.EXTERNAL_HOLD_CHANGED
      before.values.toSet.subsetOf(liveAssets) shouldBe true
      memory(archive)("1.png") shouldBe (State.Indexed, 0)

      val (second, asset3) = (shown, assets.getById(before("3.png")))
      (second.assets, second.otherFiles) shouldBe (2, 1)
      Files.move(away.resolve("2.png"), dir.resolve("two.png"))
      Files.delete(dir.resolve("4.png"))
      remove(second) shouldBe RemovedGone(1, 1, List(KeptFile("2.png", C.KEPT_UNREAD.format("two.png"))))
      keptOf(asset3.persistedId).isRecoverable shouldBe true
      (statusOf(archive), shown.assets, shown.otherFiles) shouldBe (ExternalFolderStatus.OnHold, 1, 0)
      memory(archive).keySet should contain noneOf ("3.png", "1.txt")
      liveAssets shouldBe before.values.toSet - before("3.png")
      refusalOf(remove(second)) shouldBe E.EXTERNAL_HOLD_CHANGED

      testContext.letExternalFilesRest()
      scanTwice(archive)
      originalsOf(archive)(before("2.png")) shouldBe "two.png"
      (statusOf(archive), externalFolders.removalHold(archive.persistedId)) shouldBe (ExternalFolderStatus.Available, None)
      liveAssets shouldBe before.values.toSet - before("3.png") - before("4.png")

      for (n <- 5 to 7) Files.move(dir.resolve(s"$n.png"), away.resolve(s"$n.png"))
      scanTwice(archive)
      val third = shown
      for (n <- 5 to 7) Files.move(away.resolve(s"$n.png"), dir.resolve(s"$n.png"))
      refusalOf(remove(third)) shouldBe E.EXTERNAL_HOLD_CHANGED
      (statusOf(archive), externalFolders.removalHold(archive.persistedId)) shouldBe (ExternalFolderStatus.Available, None)
      liveAssets shouldBe before.values.toSet - before("3.png") - before("4.png")
    }
  }

  test("Admin removal is refused while the directory is unavailable, the External folder is paused or a scan is active") {

    /**
     * Setup:
     *
     * An External folder with six assets, four of whose files are gone, on a Removal hold. Its directory is moved away; it is
     * paused; a scan of it hands over a file; and the removal is requested with an ID that no External folder has, and from
     * another Library.
     *
     * Assertions:
     *
     * Each time the removal is refused with the reason, and no asset is removed. It goes through once none of these applies.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 6))
    numbered(1 to 4).foreach(path => Files.delete(dir.resolve(path)))
    scanTwice(archive)
    val shown = externalFolders.removalHold(archive.persistedId).get
    def remove(): Int = externalFolders.removeGone(archive.persistedId, shown.bound).removed

    val away = directory("away").resolve("all")
    Files.move(dir, away)
    refusalOf(remove()) shouldBe E.EXTERNAL_FOLDER_UNAVAILABLE.format(C.PATH_MISSING)
    Files.createDirectory(dir)
    refusalOf(remove()) shouldBe E.EXTERNAL_FOLDER_UNAVAILABLE.format(C.DIRECTORY_EMPTIED)
    Files.delete(dir)
    Files.move(away, dir)

    externalFolders.pause(archive.persistedId)
    refusalOf(remove()) shouldBe E.EXTERNAL_FOLDER_PAUSED
    externalFolders.resume(archive.persistedId)

    image(dir, "new.png", size = 70)
    scanAndSettle(archive)
    val repository = testContext.repository
    var meanwhile = ""
    withPipeline(pipelineThat(asAdmin(repository) { meanwhile = refusalOf(remove()) }))(scan(archive, _))
    meanwhile shouldBe E.EXTERNAL_FOLDER_SCANNING
    settle(archive)

    intercept[NotFoundException](externalFolders.removeGone(java.util.UUID.randomUUID.toString, shown.bound))
    switchContextRepo(addLibrary())
    intercept[NotFoundException](remove())
    intercept[NotFoundException](externalFolders.removalHold(archive.persistedId))
    switchContextRepo(repository)
    originalsOf(archive) should have size 7

    remove() shouldBe 4
    originalsOf(archive) should have size 3
  }

  test("A replacement drive's files trigger a hold, and the original drive's return preserves its assets") {

    /**
     * Setup:
     *
     * An External folder on a symbolic link to a drive with five photos. The link then leads to another drive, as after a
     * restart, with other photos at the same paths and two of its own.
     *
     * Assertions:
     *
     * The scans find the five originals changed, and the External folder goes on a Removal hold. The checksums that their assets
     * were made from are kept. The other drive's own two are imported. Once the link leads back, the five are their assets'
     * originals again, with no Import, and the two are gone: fewer than half, so their assets are removed.
     *
     * Edge cases:
     *
     * Where an Admin accepts the changed files as they are, the hold ends, and they stay remembered as changed, for later scans
     * to process. An approval of what was shown before another one changed is refused. An Admin's removal takes none of them.
     */
    val (drive, other) = (directory("drive"), directory("other"))
    val paths = numbered(1 to 5, in = "DCIM/")
    for ((path, n) <- paths.zipWithIndex) image(drive, path, size = 40 + n)
    for ((path, n) <- (paths ++ List("own/1.png", "own/2.png")).zipWithIndex) image(other, path, size = 60 + n)
    val link = directory("links").resolve("drive")
    def leadTo(target: Path): Unit = {
      Files.deleteIfExists(link)
      symbolicLink(link, target): Unit
    }
    leadTo(drive)
    val archive = external(link)
    scanTwice(archive) shouldBe ScanResult.Scanned(5)
    val before = originalsOf(archive)
    def checksums =
      testContext.externalMemory(archive).filter(_.relPath.startsWith("DCIM")).map(file => (file.assetId, file.checksum))
    val known = checksums

    leadTo(other)
    val lines = holdLines(for (_ <- 1 to 3) scanAndSettle(archive))
    lines shouldBe List("WARN begun")
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    memory(archive).filter(_._1.startsWith("DCIM")).values.toSet shouldBe Set((State.Changed, 0))
    checksums shouldBe known
    val shown = externalFolders.removalHold(archive.persistedId).get
    (shown.assets, shown.otherFiles, shown.changed) shouldBe (0, 0, 5)
    refusalOf(externalFolders.removeGone(archive.persistedId, shown.bound)) shouldBe E.EXTERNAL_HOLD_CHANGED
    before.keySet.subsetOf(liveAssets) shouldBe true

    leadTo(drive)
    holdLines(scanTwice(archive)) shouldBe List("INFO ended")
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    originalsOf(archive) shouldBe before
    memory(archive) shouldBe paths.map(_ -> (State.Indexed, 0)).toMap
    importsOf(archive) should have size 2

    leadTo(other)
    scanTwice(archive)
    val stale = externalFolders.removalHold(archive.persistedId).get
    image(other, "DCIM/1.png", size = 90)
    scanTwice(archive)
    refusalOf(externalFolders.acceptChanges(archive.persistedId, stale.bound)) shouldBe E.EXTERNAL_HOLD_CHANGED
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    externalFolders.acceptChanges(archive.persistedId, externalFolders.removalHold(archive.persistedId).get.bound)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    scanAndSettle(archive)
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    for ((id, path) <- before) {
      originalsOf(archive)(id) shouldBe path
      assets.getById(id).isRecycled shouldBe false
    }
  }

  test("Editing the path checks the new directory for missing files and keeps the Removal hold") {

    /**
     * Setup:
     *
     * An External folder with five assets and a removal limit of 1. A first scan has found one file gone. The path is then edited
     * to another directory, which has copies of the other four.
     *
     * Assertions:
     *
     * The next scan does not put the External folder on a Removal hold, as it is the first that misses the file there. The file
     * is then copied there too, and is its asset's original again.
     *
     * Edge cases:
     *
     * With the file deleted there, the External folder is on a Removal hold. It stays there after an edit of the path back to the
     * first directory, which lacks the file too, and after further scans, until the file is back there as well. The same goes for
     * a file that had changed before it was deleted.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "1") {
      val (dir, other) = (directory("first"), directory("second"))
      val archive = withImages(dir, numbered(1 to 5))
      val before = originalsOf(archive)
      def copy(from: Path, to: Path, n: Int): Unit =
        Files.copy(from.resolve(s"$n.png"), to.resolve(s"$n.png"), StandardCopyOption.COPY_ATTRIBUTES): Unit
      def editTo(path: Path): Unit =
        externalFolders.update(archive.persistedId, ExternalFolderSpec(s"Edited ${path.getFileName}", path.toString)): Unit
      for (n <- 2 to 5) copy(dir, other, n)
      val away = directory("away")
      Files.move(dir.resolve("1.png"), away.resolve("1.png"))
      scanAndSettle(archive)

      editTo(other)
      scanAndSettle(archive)
      (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.Available, before)
      copy(away, other, 1)
      scanTwice(archive) shouldBe ScanResult.Scanned(0)
      (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.Available, before)

      Files.delete(other.resolve("1.png"))
      scanTwice(archive)
      statusOf(archive) shouldBe ExternalFolderStatus.OnHold
      editTo(dir)
      statusOf(archive) shouldBe ExternalFolderStatus.OnHold
      scanTwice(archive)
      (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.OnHold, before)
      copy(away, dir, 1)
      scanAndSettle(archive)
      (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.Available, before)

      image(dir, "1.png", size = 70)
      scanTwice(archive)
      Files.delete(dir.resolve("1.png"))
      scanTwice(archive)
      editTo(other)
      scanAndSettle(archive)
      (statusOf(archive), originalsOf(archive)) shouldBe (ExternalFolderStatus.OnHold, before)
      memory(archive)("1.png") shouldBe (State.Changed, 0)
    }
  }

  test("A file already read by the pipeline neither blocks removal nor serves as a possible original location") {

    /**
     * Setup:
     *
     * An External folder with three assets and a new file of the size of one of them, which a first scan has found. The next scan
     * hands the new one to a pipeline that passes it on only when the test says so. The file of the asset of that size is then
     * deleted.
     *
     * Assertions:
     *
     * While the new file is still in the pipeline, the scans remove the asset whose file is gone: the new one was read, and its
     * content is different. It is imported once it is passed on.
     *
     * Edge cases:
     *
     * The same with a copy of the asset's file in place of the new one: the asset stays where it was, and is not removed, until
     * the pipeline has reported that the file is a duplicate. The next scan then gives it the copy.
     */
    for (isCopy <- List(false, true)) withClue(s"a copy: $isCopy: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 3))
      val asset = assetAt(archive, "1.png")
      if (isCopy) Files.copy(dir.resolve("1.png"), dir.resolve("new.png")) else image(dir, "new.png", size = 30)
      scanAndSettle(archive)
      val passOn = new CountDownLatch(1)
      val slow = new ImportPipelineService(testApp) {
        override def addToQueue(element: TDataAssetWithContext): Future[Unit] = {
          val passing = new Thread(() => { passOn.await(); testApp.service.importPipeline.addToQueue(element): Unit })
          passing.setDaemon(true)
          passing.start()
          Future.unit
        }
      }

      withPipeline(slow) {
        pipeline =>
          scan(archive, pipeline) shouldBe ScanResult.Scanned(1)
          Files.delete(dir.resolve("1.png"))
          for (_ <- 1 to 3) {
            scan(archive) shouldBe ScanResult.Scanned(0)
            testContext.letExternalFilesRest()
          }
          memory(archive)("new.png") shouldBe (State.Seen, 0)
          liveAssets.contains(asset.persistedId) shouldBe isCopy
          if (isCopy) originalsOf(archive)(asset.persistedId) shouldBe "1.png"
          passOn.countDown()
          settle(archive)
      }
      if (isCopy) {
        memory(archive)("new.png") shouldBe (State.Duplicate, 0)
        scanAndSettle(archive)
        originalsOf(archive)(asset.persistedId) shouldBe "new.png"
      }
      memory(archive) shouldBe List("2.png", "3.png", "new.png").map(_ -> (State.Indexed, 0)).toMap
    }
  }

  test("Stopping a scan before it can describe a file prevents removal") {

    /**
     * Setup:
     *
     * An External folder with five assets, where a first scan, by the service of a server that is about to stop, found one file
     * gone and a new one. That service scans it again, and is stopped as it reads the new file.
     *
     * Assertions:
     *
     * The scan removes nothing, though the file has been gone for long enough. The app's own service then removes the asset.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 5))
    val asset = assetAt(archive, "1.png")
    lazy val stopping: ExternalFolderService = new ExternalFolderService(testApp) {
      override def describe(externalFolder: ExternalFolder, file: Found): altitude.core.models.AssetWithData = {
        stopping.stop()
        super.describe(externalFolder, file)
      }
    }
    Files.delete(dir.resolve("1.png"))
    image(dir, "new.png", size = 70)
    // This scan reads no file yet. With no gap after it, the service's next scan would remove the asset but for the stop
    scan(archive, service = stopping) shouldBe ScanResult.Scanned(0)
    testContext.letExternalFilesRest()

    scan(archive, service = stopping)
    // The pipeline tells the app's own service what became of the file
    eventually(importsOf(archive).map(_.isInProgress) shouldBe List(false, false))
    liveAssets should contain(asset.persistedId)
    scanAndSettle(archive)
    liveAssets should not contain asset.persistedId
  }

  test("Removal serializes in either order with recycling or purging other assets of the same People") {

    /**
     * Setup:
     *
     * On PostgreSQL, two people each with a Face on an asset of an External folder and on two assets of the Library's own, one of
     * them in the Trash. The External asset is removed, while its transaction is held open by the other operation or holds it up:
     * the recycle of the Library's live asset, and the purge of the one in the Trash, to its end.
     *
     * Assertions:
     *
     * Both go through in either order, with no deadlock. Each Person keeps the remaining Faces, counted correctly.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (kind <- List("recycle", "purge"); isRemovalFirst <- List(true, false))
      withClue(s"$kind, removal first: $isRemovalFirst: ") {
        val dir = directory()
        val archive = withImages(dir, numbered(1 to 3))
        val asset = assetAt(archive, "1.png")
        val List(live, recycled) = List.fill(2)(testContext.persistAsset(user = Some(admin))): @unchecked
        val both = List.fill(2)(people.addPerson(Person()))
        for ((person, n) <- both.zipWithIndex; (on, m) <- List(asset, live, recycled).zipWithIndex)
          testContext.addTestFace(person, on, TestContext.unitVector(10 * n + m))
        library.recycleAssets(Set(recycled.persistedId)): Unit

        def removal(): Unit = library.removeExternalAssets(archive.persistedId)(Set(asset.persistedId))(_ => ()) shouldBe 1
        def other(): Unit = kind match {
          case "recycle" => library.recycleAssets(Set(live.persistedId)).recycled shouldBe Set(live.persistedId)
          case _ =>
            testApp.service.person.moveCoversOff(Set(recycled.persistedId))
            update("UPDATE asset SET is_purged = TRUE WHERE id = ?", recycled.persistedId)
            library.deletePurgedAsset(recycled.persistedId)
        }
        if (isRemovalFirst) contend(removal(), other()) else contend(other(), removal())

        keptOf(asset.persistedId).isRecoverable shouldBe true
        for (person <- both) people.getById(person.persistedId).numOfFaces shouldBe (if (kind == "recycle") 0 else 1)
      }
  }

  test("Removal and Removal hold decisions wait for a path edit and leave the old directory alone") {

    /**
     * Setup:
     *
     * On PostgreSQL, an External folder with five assets, whose directory is copied to another one. A first scan has then found
     * one file gone from the first directory, and a new one there. Once the next scan has read the new one, an Admin edits the
     * path to the second directory, and the edit is not committed until the scan waits for it: to remove the asset, or with a
     * removal limit of 1 to put the External folder on a Removal hold.
     *
     * Assertions:
     *
     * No asset is removed, and there is no hold: all five files are in the directory that the External folder is on now.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (limit <- List("50", "1"))
      withClue(s"limit $limit: ")(withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, limit)(scansUnderAnEdit()))
  }

  private def scansUnderAnEdit(): Unit = {
    val (dir, other) = (directory("first"), directory("second"))
    val archive = withImages(dir, numbered(1 to 5))
    val before = originalsOf(archive)
    FileUtils.copyDirectory(dir.toFile, other.toFile)
    Files.delete(dir.resolve("1.png"))
    image(dir, "new.png", size = 70)
    scanAndSettle(archive)

    val repository = testContext.repository
    val (edited, committed) = (new CountDownLatch(1), new CountDownLatch(1))
    var (editing, editor) = (Option.empty[Thread], Option.empty[AnyRef])
    // Keeps the file, whose import would wait for the edit too
    val keeping = new ImportPipelineService(testApp) {
      override def addToQueue(element: TDataAssetWithContext): Future[Unit] = {
        val (thread, _) = onAnotherThread(asAdmin(repository)(testApp.txManager.withTransaction {
          externalFolders.update(archive.persistedId, ExternalFolderSpec(s"Edited $other", other.toString)): Unit
          editor = Some(backendPid())
          edited.countDown()
          holdUntil(committed)
        }))
        editing = Some(thread)
        edited.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
        Future.unit
      }
    }

    withPipeline(keeping) {
      pipeline =>
        val scanning = externalFolders.scan(archive.persistedId, pipeline)
        try eventually((scanning.isCompleted || editor.exists(backendsWaitingOn(_) > 0)) shouldBe true)
        finally committed.countDown()
        Await.result(scanning, 60.seconds)
    }
    editing.foreach(joined)
    (stored(archive).path, stored(archive).heldUpTo) shouldBe (other.toRealPath().toString, None)
    before.keySet.subsetOf(liveAssets) shouldBe true
    originalsOf(archive) shouldBe before
  }

  test("Scanning and removing assets leave the External directory's files untouched") {

    /**
     * Setup:
     *
     * An External folder on a directory with files in several directories, copies and a text file. They are indexed; some are
     * renamed, a directory is moved, one is moved over another and two swap names; one is deleted; then more are deleted than may
     * be removed without asking, and an Admin removes them.
     *
     * Assertions:
     *
     * After the scans of each step, every file and directory has the name, size, modified time and bytes that the user left it
     * with. The assets that are left are those whose files are.
     */
    val dir = directory()
    val paths = numbered(1 to 6) ++ numbered(1 to 6, in = "Trips/Lisbon/") ++ numbered(1 to 3, in = "Pets/")
    for ((path, n) <- paths.zipWithIndex) image(dir, path, size = 30 + n)
    Files.copy(dir.resolve("1.png"), dir.resolve("Pets/copy.png"))
    textFile(dir, "Trips/notes.txt")
    val archive = external(dir)

    def after(step: String)(change: => Unit): Unit = withClue(s"$step: ") {
      change
      val left = aged(dir)
      for (_ <- 1 to 3) scanAndSettle(archive)
      contentsOf(dir) shouldBe left
    }
    def move(from: String, to: String): Unit = {
      Files.createDirectories(dir.resolve(to).getParent)
      Files.move(dir.resolve(from), dir.resolve(to)): Unit
    }

    after("indexed")(())
    originalsOf(archive) should have size 15
    after("moved") {
      move("1.png", "one.png")
      move("Trips", "2026/Travel")
      move("2.png", "meanwhile")
      move("3.png", "2.png")
      move("meanwhile", "3.png")
    }
    after("moved over another") {
      Files.delete(dir.resolve("4.png"))
      move("5.png", "4.png")
    }
    originalsOf(archive) should have size 14
    after("deleted")(Files.delete(dir.resolve("6.png")))
    originalsOf(archive) should have size 13
    after("held") {
      FileUtils.deleteDirectory(dir.resolve("2026").toFile)
      Files.delete(dir.resolve("Pets/2.png"))
    }
    statusOf(archive) shouldBe ExternalFolderStatus.OnHold
    originalsOf(archive) should have size 13
    after("decided") {
      val hold = externalFolders.removalHold(archive.persistedId).get
      externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe 7
    }

    originalsOf(archive).values.toSet shouldBe
      Set("one.png", "2.png", "3.png", "4.png", "Pets/1.png", "Pets/3.png")
    for ((id, path) <- originalsOf(archive)) assets.getById(id).checksum shouldBe Sha256.hex(dir.resolve(path))
    mirroredFolders(archive) shouldBe Set("Pets")
  }
}
