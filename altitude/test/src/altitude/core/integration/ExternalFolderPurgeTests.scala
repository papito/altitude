package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.IntegrationTestUtil.pngWithTextChunk
import altitude.test.LoggedLine
import altitude.test.StatementCall
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.apache.commons.io.FileUtils
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.models.Asset
import altitude.core.models.AssetWork
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.Settings
import altitude.core.service.ExternalFolderService
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256

/**
 * The end of the Recovery windows: a Recoverable asset whose window has ended by the clock is purged, by the daily job and by a
 * start once its scans have walked, where nothing tells that its file may still be in the directory unseen; and sooner by an
 * Admin's Purge now, as they confirmed it. Only the tests write to the directories, and the clock is moved by moving the times
 * stored back.
 */
@DoNotDiscover class ExternalFolderPurgeTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def library = testApp.service.library
  private def people = testApp.service.person
  private val Day = 24 * 60 * 60L

  /** The column set to its value moved by so many seconds, later where they are more than none, as the engine writes a time */
  private def shifted(column: String, seconds: Long): String = testApp.dataSourceType match {
    case Const.DbEngineName.SQLITE =>
      s"$column = rtrim(rtrim(strftime('%Y-%m-%d %H:%M:%f', $column, '$seconds seconds'), '0'), '.')"
    case _ => s"$column = $column + INTERVAL '$seconds seconds'"
  }

  /**
   * Has so many days pass for what the Library keeps of its Recoverable assets and what its External folders remember: each asset
   * was removed so much earlier, and all that the scans have stamped is so much longer ago, but when each walked the directory
   * last. So a window that is shorter has ended, and a scan has walked since.
   */
  private def letDaysPass(days: Int): Unit = {
    testApp.txManager.withTransaction {
      update(
        s"UPDATE asset SET ${shifted("recycled_at", -days * Day)} WHERE repository_id = ? AND is_recoverable = TRUE",
        testContext.repository.persistedId)
    }
    testContext.letExternalFilesRest(java.time.Duration.ofDays(days))
  }

  /** The images of the External folder of [[withRemoved]], the first two in a directory of their own */
  private val paths = numbered(1 to 2, in = "usb/") ++ numbered(3 to 6)

  /**
   * An External folder with [[paths]], whose first file is then deleted and two scans remove its asset: the directory, the
   * External folder, the asset, a Recoverable asset now, and what its file had
   */
  private def withRemoved(): (Path, ExternalFolder, Asset, Array[Byte]) = {
    val dir = directory()
    val archive = withImages(dir, paths)
    val gone = assetAt(archive, "usb/1.png")
    val bytes = Files.readAllBytes(dir.resolve("usb/1.png"))
    Files.delete(dir.resolve("usb/1.png"))
    scanTwice(archive)
    keptOf(gone.persistedId).isRecoverable shouldBe true
    (dir, archive, gone, bytes)
  }

  /** An upload of the content, with which a file of an External folder that has it is a copy */
  private def uploadOf(bytes: Array[Byte]): Asset =
    testContext.insertAsset(testContext.makeAsset(user = Some(admin)).copy(checksum = Sha256.hex(bytes)))

  /** Purges the asset from the Trash, and waits until its row is gone */
  private def purgedNow(asset: Asset): Unit = {
    library.recycleAssets(Set(asset.persistedId)): Unit
    library.purgeSelectedAssets(Set(asset.persistedId)) shouldBe 1
    eventually(isPurged(asset) shouldBe true)
  }

  /** What the log says of so many assets of the External folder whose windows end */
  private def purging(archive: ExternalFolder, assets: Int): String =
    s"Purging $assets Recoverable assets of External folder [${archive.persistedId}], whose Recovery windows have ended"

  /** What the log says of one asset of the External folder whose window has ended and that stays, for the reason */
  private def stays(archive: ExternalFolder, reason: String): String =
    s"1 Recoverable assets of External folder [${archive.persistedId}] stay so after their windows: $reason: 1"

  /** The asset is purged by the time the purge queue has taken what was handed to it, and nothing is left of what was kept */
  private def purged(asset: Asset): Unit = {
    afterThePurgeQueue()
    isPurged(asset) shouldBe true
    unheld shouldBe (Set(), Set())
  }

  /**
   * A server's start, by an instance of the service of its own, whose scans have had no walk yet: its startup round, with rounds
   * after it put off for good, and what follows that. The lines logged meanwhile.
   */
  private def started(archive: ExternalFolder): Seq[LoggedLine] = LoggedLine.during {
    val service = new ExternalFolderService(testApp)
    Await.result(service.start((_, _) => Cancellable.alreadyCancelled), 60.seconds)
    eventually(testContext.isExternalFolderWorking(archive.persistedId, service) shouldBe false)
  }

  test("The daily job purges a Recoverable asset whose window has ended, and none while its file may be there unseen") {

    /**
     * Setup:
     *
     * For each case, an External folder with six images, two in "usb", whose first is deleted and removed by two scans. 31 days
     * pass, longer than the window of 30. The case then holds the window open: the External folder is paused, its directory is
     * moved away, most of its files are moved away, which puts it on a Removal hold, or its path is edited to a copy. Or its last
     * walk is before the end of the window, a file of the asset's name is found and not read, or a copy of the asset's file,
     * which an upload of its content kept from bringing it back, is to be read again once the upload is purged, and so is a file
     * of its name and picture with other metadata, which an upload of that content kept so. Or the asset's file was on a volume
     * that no remembered file is on, a new directory cannot be listed, or all its other assets are removed and the directory then
     * has no entry. The daily job runs; then the case ends, and the job runs again.
     *
     * Assertions:
     *
     * With no case, the first run purges the asset, and the log says so. In each case it stays a Recoverable asset with all that
     * was kept of it, the log says why, and the run after the case purges it; the other assets stay.
     *
     * Edge cases:
     *
     * A resume is a gap in the scans, after which the window ends only once a scan has walked. The volume that had the file holds
     * nothing up once a remembered file is on it that was there before the removal, even where it was found again since, as after
     * a remount. Where the server can read a directory whatever its permissions say, as root, the case of one that cannot be
     * listed is left out.
     */
    // The case: it holds the window open, has it checked that the window stays so for the reason, and ends
    type Case = (Path, ExternalFolder, Asset, Array[Byte], String => Unit) => Unit
    def movedAway(dir: Path, relPaths: Seq[String]): Path = {
      val away = directory("away")
      for (path <- relPaths) FileUtils.moveFile(dir.resolve(path).toFile, away.resolve(path).toFile)
      away
    }
    def movedBack(away: Path, dir: Path, relPaths: Seq[String]): Unit =
      for (path <- relPaths) FileUtils.moveFile(away.resolve(path).toFile, dir.resolve(path).toFile)

    val closedCase: (String, Case) = (
      "with a directory that cannot be listed",
      (dir, archive, _, _, held) => {
        val closed = Files.createDirectory(dir.resolve("private"))
        textFile(closed, "a.txt")
        withPermissions("---------", closed) {
          scanAndSettle(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.Available
          held("InClosedDirectory")
        }
        scanAndSettle(archive)
      })
    val cases = List[(String, Case)](
      ("nothing", (_, _, _, _, _) => ()),
      (
        "paused",
        (_, archive, _, _, held) => {
          externalFolders.pause(archive.persistedId)
          held("Paused")
          externalFolders.resume(archive.persistedId)
          held("NotWalkedSince")
          scanAndSettle(archive)
        }),
      (
        "unavailable",
        (dir, archive, _, _, held) => {
          val away = directory("away").resolve("all")
          Files.move(dir, away)
          scan(archive) shouldBe ScanResult.Blocked(C.PATH_MISSING)
          held("Unavailable")
          Files.move(away, dir)
          scanAndSettle(archive)
        }),
      (
        "on a Removal hold",
        (dir, archive, _, _, held) => {
          val most = numbered(3 to 6)
          val away = movedAway(dir, most)
          scanTwice(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.OnHold
          held("OnHold")
          movedBack(away, dir, most)
          scanTwice(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.Available
        }),
      (
        "on a path not proven",
        (dir, archive, _, _, held) => {
          val copy = directory("copy")
          FileUtils.copyDirectory(dir.toFile, copy.toFile)
          editTo(archive, copy)
          stored(archive).isPathUnproven shouldBe true
          held("PathUnproven")
          scanTwice(archive)
          stored(archive).isPathUnproven shouldBe false
        }),
      (
        "not walked since the end",
        (_, archive, _, _, held) => {
          testApp.txManager.withTransaction {
            update(s"UPDATE external_folder SET ${shifted("last_scan_at", -2 * Day)} WHERE id = ?", archive.persistedId)
          }
          held("NotWalkedSince")
          scanAndSettle(archive)
        }),
      (
        "with a file of its name not read",
        (dir, archive, _, _, held) => {
          image(dir, "other/1.png", size = 77)
          scan(archive)
          settle(archive)
          held("Unread")
          testContext.letExternalFilesRest()
          scanTwice(archive)
          memory(archive)("other/1.png")._1 shouldBe State.Indexed
        }),
      (
        "with its volume away",
        (_, archive, gone, _, held) => {
          testApp.txManager.withTransaction {
            update("UPDATE recoverable_asset SET volume = 'usb' WHERE asset_id = ?", gone.persistedId)
          }
          held("VolumeAway")
          testContext.noteVolume(archive, "usb")
          testApp.txManager.withTransaction {
            update(s"UPDATE external_file SET ${shifted("found_at", 31 * Day)} WHERE volume = 'usb'")
          }
        }),
      (
        "with a copy of its file to be read again",
        (dir, archive, gone, bytes, held) => {
          val upload = uploadOf(bytes)
          written(dir, "copy.png", bytes)
          scanTwice(archive)
          (memory(archive)("copy.png")._1, keptOf(gone.persistedId).isRecoverable) shouldBe (State.Duplicate, true)
          purgedNow(upload)
          held("ToBeReadAgain")
          Files.delete(dir.resolve("copy.png"))
          scanTwice(archive)
        }),
      (
        "with a file of its name and picture to be read again",
        (dir, archive, gone, bytes, held) => {
          val retagged = pngWithTextChunk(bytes, "Comment", "tagged")
          val upload = uploadOf(retagged)
          written(dir, "other/1.png", retagged)
          scanTwice(archive)
          (memory(archive)("other/1.png")._1, keptOf(gone.persistedId).isRecoverable) shouldBe (State.Duplicate, true)
          purgedNow(upload)
          held("ToBeReadAgain")
          Files.delete(dir.resolve("other/1.png"))
          scanTwice(archive)
        }),
      (
        "with an emptied directory",
        (dir, archive, _, _, held) => {
          textFile(dir, "note.txt")
          scanTwice(archive)
          FileUtils.deleteDirectory(dir.resolve("usb").toFile)
          for (path <- numbered(3 to 6)) Files.delete(dir.resolve(path))
          scanTwice(archive)
          val hold = externalFolders.removalHold(archive.persistedId).get
          externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe 5
          Files.delete(dir.resolve("note.txt"))
          scan(archive) shouldBe ScanResult.Blocked(C.DIRECTORY_EMPTIED)
          held("Unavailable")
          textFile(dir, "note.txt")
          scanAndSettle(archive)
        })
    ) ++ Option.when(unreadableFiles)(closedCase)

    for ((name, holdOpen) <- cases) withClue(s"$name: ") {
      val (dir, archive, gone, bytes) = withRemoved()
      val others = paths.tail.map(assetAt(archive, _))
      letDaysPass(31)
      // All that was kept of it, but the volume of its file, which a case sets
      def kept = {
        val now = keptOf(gone.persistedId)
        now.copy(place = now.place.map(_.copy(_4 = None)))
      }
      val before = kept

      holdOpen(
        dir,
        archive,
        gone,
        bytes,
        reason => {
          val lines = LoggedLine.during(externalFolders.endRecoveryWindows()).map(_.message)
          kept shouldBe before
          lines should contain(stays(archive, reason))
          lines should not contain purging(archive, 1)
        }
      )

      val lines = LoggedLine.during(externalFolders.endRecoveryWindows())
      lines.map(_.message) should contain(purging(archive, 1))
      purged(gone)
      others.filter(isPurged) shouldBe empty
    }
  }

  test("A start purges what has ended once its scans have walked, and nothing while the drive is away") {

    /**
     * Setup:
     *
     * An External folder with six images, whose first is deleted and removed by two scans, and 31 days pass. Its drive goes away,
     * which leaves the directory it was mounted on empty, and the server starts. Then the drive is back, and the server starts
     * again.
     *
     * Assertions:
     *
     * The first start finds the External folder unavailable, and the asset stays a Recoverable asset. The second purges it once
     * its scan has walked the directory, which no scan of that start had before: the end of the windows waits for the start's
     * scans.
     */
    val (dir, archive, gone, _) = withRemoved()
    letDaysPass(31)
    val away = directory("away").resolve("drive")
    Files.move(dir, away)
    Files.createDirectory(dir)

    started(archive).map(_.message) should contain(stays(archive, "Unavailable"))
    (statusOf(archive), keptOf(gone.persistedId).isRecoverable) shouldBe (ExternalFolderStatus.Unavailable, true)

    Files.delete(dir)
    Files.move(away, dir)
    started(archive).map(_.message) should contain(purging(archive, 1))
    statusOf(archive) shouldBe ExternalFolderStatus.Available
    purged(gone)
  }

  test("A change of the window's Setting moves the end of every Recoverable asset, those removed before it too") {

    /**
     * Setup:
     *
     * An External folder with six images, whose first is deleted and removed by two scans, and 50 days pass. The Setting is then
     * raised to 60 days and to 365, and the daily job runs after each; then it is lowered back to 30, and the job runs again.
     *
     * Assertions:
     *
     * Raised, the window has not ended, and the asset stays a Recoverable asset. Lowered to 30, it has, and the asset is purged.
     */
    val (_, archive, gone, _) = withRemoved()
    letDaysPass(50)

    for ((days, isEnded) <- List("60" -> false, "365" -> false, "30" -> true)) withClue(s"$days days: ") {
      withSetting(Settings.EXTERNAL_FOLDER_RECOVERY_DAYS, days) {
        val lines = LoggedLine.during(externalFolders.endRecoveryWindows()).map(_.message)
        lines.contains(purging(archive, 1)) shouldBe isEnded
        if (!isEnded) keptOf(gone.persistedId).isRecoverable shouldBe true
      }
    }
    purged(gone)
  }

  test("A deleted External folder's Recoverable assets are purged by the clock, however many, and then the folder is deleted") {

    /**
     * Setup:
     *
     * For one and for five Recoverable assets: an External folder with six images, whose first file is deleted and removed by two
     * scans, or whose first five are, which puts it on a Removal hold that an Admin then removes. The External folder is deleted,
     * which purges its other assets, and its directory goes. The daily job runs; then 31 days pass, and it runs again.
     *
     * Assertions:
     *
     * The deletion leaves the External folder's row while the Recoverable assets are there. The first run purges nothing. The
     * second purges them all, though no scan looks at the directory any more, and once the purge queue has taken them the row of
     * the External folder is deleted too. The second run's statements are as many for five assets as for one.
     */
    val statements = for (count <- List(1, 5)) yield withClue(s"$count assets: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 6))
      val gone = numbered(1 to count).map(assetAt(archive, _))
      for (path <- numbered(1 to count)) Files.delete(dir.resolve(path))
      scanTwice(archive)
      externalFolders.removalHold(archive.persistedId).foreach {
        hold => externalFolders.removeGone(archive.persistedId, hold.bound).removed shouldBe count
      }
      recoverable shouldBe gone.map(_.persistedId).toSet
      externalFolders.remove(archive.persistedId) shouldBe 6 - count
      afterThePurgeQueue()
      FileUtils.deleteDirectory(dir.toFile)
      exists(archive) shouldBe true

      LoggedLine.during(externalFolders.endRecoveryWindows()).map(_.message).filter(_.startsWith("Purging")) shouldBe empty
      letDaysPass(31)
      val calls = testApp.txManager.withTransaction {
        StatementCall.during(externalFolders.endWindows() shouldBe count).count(_.isRun)
      }
      gone.foreach(purged)
      eventually(exists(archive) shouldBe false)
      calls
    }
    statements.distinct should have size 1
  }

  test("The daily job moves the covers off the Faces of a Recoverable asset where its removal left them") {

    /**
     * Setup:
     *
     * An External folder with five images, the first with the Faces of a named and an unnamed Person, whose only Faces and covers
     * they are. Its file is deleted and two scans remove its asset while the database refuses to change the named Person's cover,
     * as a failure leaves it: both covers stay on its Faces. The daily job runs, which no window has ended for; then again.
     *
     * Assertions:
     *
     * The first run moves both covers off, as the removal would have: neither Person has one, each move is kept for the asset's
     * return, and the log says so. The asset stays a Recoverable asset with all that was kept of it. The second run moves
     * nothing.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 5))
    val asset = assetAt(archive, "1.png")
    workOn(asset)
    val faces = people.getAssetFacesWithPeople(asset.persistedId)
    val persons = faces.map(_._2)
    persons.map(person => people.getById(person.persistedId).coverFaceId) shouldBe faces.map(_._1.id)

    val named = persons.find(_.isNamed).get
    val allowMovingCover = refuse("UPDATE OF cover_face_id", "person", named.persistedId)
    try {
      Files.delete(dir.resolve("1.png"))
      scanTwice(archive)
    } finally allowMovingCover()
    val kept = keptOf(asset.persistedId)
    kept.isRecoverable shouldBe true
    persons.map(person => people.getById(person.persistedId).coverFaceId) shouldBe faces.map(_._1.id)

    for (isFirst <- List(true, false)) withClue(s"first: $isFirst: ") {
      val lines = LoggedLine.during(externalFolders.endRecoveryWindows()).map(_.message)
      lines.exists(_.startsWith("Moved the covers off the Faces of 1 Recoverable assets")) shouldBe isFirst
      persons.map(person => people.getById(person.persistedId).coverFaceId) shouldBe persons.map(_ => None)
      coversMovedOf(persons*) shouldBe faces.map((face, person) => (person.persistedId, face.persistedId, None)).toSet
      keptOf(asset.persistedId) shouldBe kept
    }
  }

  /** Whether the row of the External folder is there, removed or not */
  private def exists(archive: ExternalFolder): Boolean = testApp.txManager.asReadOnly {
    query("SELECT id FROM external_folder WHERE id = ?", archive.persistedId).nonEmpty
  }

  /** Purge now of the target, as an Admin confirmed who was shown it as it is now */
  private def confirmedPurge(target: PurgeNowTarget): Set[String] =
    externalFolders.purgeNow(target, externalFolders.toPurgeNow(target).bound)

  /** When the Recovery window of the Recoverable asset ends, as the Setting is now */
  private def windowEndOf(asset: Asset): java.time.LocalDateTime = {
    val removedAt = testApp.txManager.asReadOnly(testApp.DAO.asset.getRecycledAt(Set(asset.persistedId)))(asset.persistedId)
    RecoveryWindow.of(testApp.settings.current).endOf(removedAt)
  }

  test("Purge now purges at once a Recoverable asset, a set of them, or a deleted External folder's, before their windows end") {

    /**
     * Setup:
     *
     * For each target, an External folder with five images, the first in an album and at a Location, with a metadata value, a
     * rendered Edit and the Faces of a named and an unnamed Person. The files of the first two are deleted and two scans remove
     * their assets, which are Recoverable assets now, and no time passes. Purge now is confirmed and asked for: of the first
     * asset; of the first three, the third a live asset; or of the External folder once it is deleted, which purges its live
     * assets as it is.
     *
     * Assertions:
     *
     * The confirmation counts the assets that Purge now then purges, and it answers their IDs. From its commit on they are no
     * Recoverable assets, with no row of where their files were, and the log names the Admin, the External folder and how many.
     * Once the purge queue has taken them no row of them is left, nor their Preview, edited images and Face images. A Recoverable
     * asset that it does not name stays one, and the live asset stays as it was. The deleted External folder is deleted too.
     */
    val by = s"Account [${admin.persistedId}] purged now"
    for (name <- List("one asset", "a set", "a deleted External folder")) withClue(s"$name: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 5))
      val id = archive.persistedId
      val List(first, second, live) = numbered(1 to 3).map(assetAt(archive, _)).toList: @unchecked
      workOn(first)
      testApp.service.editRender.render(first.persistedId): Unit
      val faceIds = people.getAssetFacesWithPeople(first.persistedId).map(_._1.persistedId)
      for (path <- numbered(1 to 2)) Files.delete(dir.resolve(path))
      scanTwice(archive)
      val removed = Set(first, second).map(_.persistedId)
      recoverable.intersect(removed) shouldBe removed
      missingFiles(first.persistedId, faceIds) shouldBe empty

      val (target, taken, logged) = name match {
        case "one asset" =>
          (PurgeNowTarget.Assets(id, Set(first.persistedId)), Set(first), s"$by Recoverable assets of External folder [$id]")
        case "a set" =>
          (
            PurgeNowTarget.Assets(id, Set(first, second, live).map(_.persistedId)),
            Set(first, second),
            s"$by Recoverable assets of External folder [$id]")
        case _ =>
          externalFolders.remove(id) shouldBe 3
          afterThePurgeQueue()
          (PurgeNowTarget.Deleted(id), Set(first, second), s"$by deleted External folder [$id] with its Recoverable assets")
      }
      val takenIds = taken.map(_.persistedId)
      externalFolders.toPurgeNow(target).work.assets shouldBe taken.size
      val lines = LoggedLine.during(confirmedPurge(target) shouldBe takenIds).map(_.message)
      lines.count(_.startsWith(s"$logged: ${taken.size} ([")) shouldBe 1
      takenIds.map(keptOf).map(kept => (kept.isRecoverable, kept.place)) shouldBe Set((false, None))
      unheld shouldBe (Set(), Set())

      afterThePurgeQueue()
      taken.filterNot(isPurged) shouldBe empty
      missingFiles(first.persistedId, faceIds) should have size (3 + 4 * faceIds.size)
      rowsMadeOf(first.persistedId) shouldBe List(0, 0, 0)
      if (!taken.contains(second)) keptOf(second.persistedId).isRecoverable shouldBe true
      if (name == "a deleted External folder") eventually(exists(archive) shouldBe false)
      else assets.getById(live.persistedId).isRecycled shouldBe false
    }
  }

  test("Purge now and its confirmation are refused once what they name came back or was purged, and change nothing then") {

    /**
     * Setup:
     *
     * For each case, an External folder with six images, two in "usb", whose first is deleted and removed by two scans: a
     * Recoverable asset. Its Purge now is confirmed, and then its file comes back and the next scans bring it back, it is purged
     * now, or its window ends and the daily job purges it. Or the External folder is deleted and its Purge now confirmed, and
     * then it is purged now while the database refuses to delete the asset's row, which the purge queue does, so that the row of
     * the External folder stays too; or it is purged now and deleted. Or it is a live External folder, as a Restore leaves one.
     * Then the confirmation and Purge now of the same are asked for again, Purge now as confirmed before.
     *
     * Assertions:
     *
     * Both are refused, and nothing of the Library changes: for the asset, as it came back or was purged; for the deleted
     * External folder, as it was purged now already, or once its row is gone as an External folder that the Library does not
     * have; and for the live one, as it was restored.
     */
    // The case: what it does after the confirmation, if anything, and what it then asks for, as confirmed, with what puts back
    // what it changed
    type Case = (Path, ExternalFolder, Asset, Array[Byte]) => (PurgeNowTarget, String, () => Unit)
    def ofAsset(archive: ExternalFolder, gone: Asset) = PurgeNowTarget.Assets(archive.persistedId, Set(gone.persistedId))
    def confirmed(target: PurgeNowTarget) = externalFolders.toPurgeNow(target).bound
    def deleted(archive: ExternalFolder) = {
      externalFolders.remove(archive.persistedId) shouldBe 5
      afterThePurgeQueue()
      val target = PurgeNowTarget.Deleted(archive.persistedId)
      (target, confirmed(target))
    }

    val cases = List[(String, Option[String], Case)](
      (
        "an asset that came back",
        Some(E.RECOVERABLE_GONE),
        (dir, archive, gone, bytes) => {
          val shown = confirmed(ofAsset(archive, gone))
          written(dir, "usb/1.png", bytes)
          scanTwice(archive)
          assets.getById(gone.persistedId).isRecycled shouldBe false
          (ofAsset(archive, gone), shown, () => ())
        }),
      (
        "an asset that was purged now",
        Some(E.RECOVERABLE_GONE),
        (_, archive, gone, _) => {
          val shown = confirmed(ofAsset(archive, gone))
          externalFolders.purgeNow(ofAsset(archive, gone), shown) shouldBe Set(gone.persistedId)
          purged(gone)
          (ofAsset(archive, gone), shown, () => ())
        }),
      (
        "an asset whose window ended",
        Some(E.RECOVERABLE_GONE),
        (_, archive, gone, _) => {
          val shown = confirmed(ofAsset(archive, gone))
          letDaysPass(31)
          externalFolders.endRecoveryWindows()
          purged(gone)
          (ofAsset(archive, gone), shown, () => ())
        }),
      (
        "a deleted External folder that was purged now",
        Some(E.EXTERNAL_FOLDER_PURGED),
        (_, archive, gone, _) => {
          val (target, shown) = deleted(archive)
          val allowDeleting = refuse("DELETE", "asset", gone.persistedId)
          try {
            externalFolders.purgeNow(target, shown) shouldBe Set(gone.persistedId)
            afterThePurgeQueue()
            (isPurged(gone), exists(archive)) shouldBe (false, true)
          } catch { case failure: Throwable => allowDeleting(); throw failure }
          (
            target,
            shown,
            () => {
              allowDeleting()
              library.requeuePurgePending()
              purged(gone)
              eventually(exists(archive) shouldBe false)
            })
        }),
      (
        "a deleted External folder that was purged now and is deleted",
        None,
        (_, archive, gone, _) => {
          val (target, shown) = deleted(archive)
          externalFolders.purgeNow(target, shown) shouldBe Set(gone.persistedId)
          purged(gone)
          eventually(exists(archive) shouldBe false)
          (target, shown, () => ())
        }),
      (
        "a live External folder",
        Some(E.EXTERNAL_FOLDER_RESTORED),
        (_, archive, gone, _) => (PurgeNowTarget.Deleted(archive.persistedId), Sha256.ofSet(Set(gone.persistedId)), () => ()))
    )

    for ((name, refusal, setUp) <- cases) withClue(s"$name: ") {
      val (dir, archive, gone, bytes) = withRemoved()
      val (target, shown, putBack) = setUp(dir, archive, gone, bytes)
      try {
        def refused(ask: => Any): Unit = refusal match {
          case Some(message) => intercept[IllegalOperationException](ask).getMessage shouldBe message
          case None => intercept[NotFoundException](ask)
        }
        val before = testContext.rowsOf(testContext.repository)
        refused(externalFolders.toPurgeNow(target))
        refused(externalFolders.purgeNow(target, shown))
        testContext.rowsOf(testContext.repository) shouldBe before
      } finally putBack()
    }
  }

  test("The confirmation of Purge now counts what goes with the assets, and Purge now takes the very assets it counted or none") {

    /**
     * Setup:
     *
     * An External folder with five images, the first in an album and at a Location, with a metadata value, an Edit and the Faces
     * of a named and an unnamed Person. Its file is deleted and two scans remove its asset; then the second's file is, and two
     * scans remove its asset too. Purge now of the two is confirmed, and of the first alone. Purge now of the two is asked for as
     * confirmed of the first alone. Then the second's file comes back and the next scans bring its asset back, and Purge now of
     * the two is asked for as confirmed of both. Then it is confirmed anew, and asked for so.
     *
     * Assertions:
     *
     * The confirmation of the two counts two assets, of which one is in an album and at a Location, though it is in neither while
     * it is a Recoverable asset, and is edited, with one named Person on them; and that they can come back until the window of
     * the second removed ends. Purge now is refused where the assets would be more than those confirmed, or fewer, and nothing is
     * purged: the first is a Recoverable asset with all that was kept of it. Confirmed anew, it is the first asset alone, which
     * can come back until its own window ends, and Purge now purges it.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 5))
    val List(first, second) = numbered(1 to 2).map(assetAt(archive, _)).toList: @unchecked
    workOn(first)
    val bytes = Files.readAllBytes(dir.resolve("2.png"))
    for (path <- numbered(1 to 2)) {
      Files.delete(dir.resolve(path))
      scanTwice(archive)
    }
    val both = PurgeNowTarget.Assets(archive.persistedId, Set(first, second).map(_.persistedId))
    val ofFirst = PurgeNowTarget.Assets(archive.persistedId, Set(first.persistedId))
    def refusedAsChanged(shown: String): Unit =
      intercept[IllegalOperationException](externalFolders.purgeNow(both, shown)).getMessage shouldBe E.PURGE_NOW_CHANGED

    val ofBoth = externalFolders.toPurgeNow(both)
    (ofBoth.work, ofBoth.until) shouldBe (AssetWork(2, 1, 1, 1, 1), Some(windowEndOf(second)))
    val kept = keptOf(first.persistedId)
    kept.memberships should have size 2

    refusedAsChanged(externalFolders.toPurgeNow(ofFirst).bound)
    written(dir, "2.png", bytes)
    scanTwice(archive)
    assets.getById(second.persistedId).isRecycled shouldBe false
    refusedAsChanged(ofBoth.bound)
    keptOf(first.persistedId) shouldBe kept

    val anew = externalFolders.toPurgeNow(both)
    (anew.work, anew.until) shouldBe (AssetWork(1, 1, 1, 1, 1), Some(windowEndOf(first)))
    externalFolders.purgeNow(both, anew.bound) shouldBe Set(first.persistedId)
    purged(first)
  }

  /**
   * Locks the row of where the Recoverable asset's file was: its return deletes it once the asset is written back, so it waits
   * there with the asset locked
   */
  private def heldPlace(assetId: String): Unit =
    query("SELECT asset_id FROM recoverable_asset WHERE asset_id = ? FOR UPDATE", assetId) should have size 1

  /**
   * Runs `lock` on a thread of its own, in a transaction that is held open until it is let go: the transaction's PostgreSQL
   * backend, and what lets it go and waits for it to commit
   */
  private def holding(lock: => Unit): (AnyRef, () => Unit) = {
    val (held, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val backend = new AtomicReference[AnyRef]()
    val (thread, failure) = onAnotherThread {
      testApp.txManager.withTransaction {
        lock
        backend.set(backendPid())
        held.countDown()
        holdUntil(release)
      }
    }
    withClue(failure.get)(held.await(30, TimeUnit.SECONDS) shouldBe true)
    (
      backend.get,
      () => {
        release.countDown()
        joined(thread)
        failure.get.foreach(throw _)
      })
  }

  /** The PostgreSQL backends that wait on a lock that the backend holds, and those that the backend waits on */
  private def waitingOn(backend: AnyRef): List[String] = testApp.txManager.asReadOnly {
    query("SELECT pid FROM pg_stat_activity WHERE ?::int = ANY(pg_blocking_pids(pid))", backend).map(_("pid").toString)
  }
  private def blockersOf(backend: AnyRef): List[String] = testApp.txManager.asReadOnly {
    query("SELECT unnest(pg_blocking_pids(?::int)) AS pid", backend).map(_("pid").toString)
  }

  test("A return and the end of its window take turns, whichever is first, and the asset either comes back or is purged") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each order: an External folder with two images beside images that stay. Their files are deleted and
     * scans remove their assets. An upload has the content of the one with the greater ID, and its file comes back, a copy of the
     * upload, which keeps it from bringing the asset back. 31 days pass. The daily job reads the External folder while the upload
     * is there, so that nothing holds either window open, and the upload is purged then: the next scan reads the file again and
     * would bring the asset back.
     *
     * With the end first, the job is held open once it has purged both, while that scan's return waits for the asset
     * (`workWhileHolding`). With the return first, one transaction holds the other asset and another the row of where the file
     * was: the job has decided, and waits for the first asset; the return locks its asset and waits at the row, which it deletes
     * once it has written the asset back. Then the first asset is let go, and the job waits for the return; then the row is.
     *
     * Assertions:
     *
     * Neither deadlocks. After the end, the return finds the asset no Recoverable one any more, the file is offered to the
     * import, and both assets are purged. After the return, the asset is back with the file and nothing of what its removal kept
     * is left; the job, which waited for it, finds it no Recoverable asset any more, and purges nothing, as the scan has changed
     * the External folder since it was read: the other asset stays one, for the next run.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    // The end first, which purges all it ends, so the return first is alone in finding a Recoverable asset of the Library
    for (isReturnFirst <- List(false, true)) withClue(s"the return first: $isReturnFirst: ") {
      val files = Map(
        "a.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(44),
        "b.png" -> IntegrationTestUtil.generateRandomImagBytesBgr(46))
      val dir = directory()
      for ((path, bytes) <- files) written(dir, path, bytes)
      for (path <- numbered(3 to 5)) image(dir, path, size = 50 + path.head.asDigit)
      val archive = external(dir, name = s"Archive ${UUID.randomUUID}")
      scanTwice(archive)
      val List((other, _), (back, path)) =
        files.keys.toList.map(path => assetAt(archive, path) -> path).sortBy(_._1.persistedId): @unchecked
      for (path <- files.keys) Files.delete(dir.resolve(path))
      scanTwice(archive)
      recoverable shouldBe Set(other.persistedId, back.persistedId)
      val upload = uploadOf(files(path))
      written(dir, path, files(path))
      scanTwice(archive)
      (keptOf(back.persistedId).isRecoverable, memory(archive)(path)._1) shouldBe (true, State.Duplicate)
      letDaysPass(31)

      val lines = LoggedLine
        .during {
          if (isReturnFirst) {
            val (otherHolder, releaseOther) =
              holding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", other.persistedId) should have size 1)
            val (placeHolder, releasePlace) = holding(heldPlace(back.persistedId))
            val (jobBackend, purgedByJob) = (new AtomicReference[AnyRef](), new AtomicReference[Option[Int]](None))
            val (job, jobFailure) = onAnotherThread {
              testApp.txManager.withTransaction {
                jobBackend.set(backendPid())
                purgedByJob.set(Some(externalFolders.endWindows()))
              }
            }
            eventually(waitingOn(otherHolder) should have size 1)
            purgedNow(upload)
            val scanning = externalFolders.scan(archive.persistedId)
            eventually(waitingOn(placeHolder) should have size 1)
            val List(returning) = waitingOn(placeHolder): @unchecked
            releaseOther()
            eventually(blockersOf(jobBackend.get) shouldBe List(returning))
            releasePlace()
            joined(job)
            jobFailure.get.foreach(throw _)
            (Await.result(scanning, 60.seconds), purgedByJob.get) shouldBe (ScanResult.Scanned(0), Some(0))
          } else {
            val scanned = Promise[ScanResult]()
            def purgedThenScanned = {
              onAnotherThread {
                try {
                  purgedNow(upload)
                  scanned.completeWith(externalFolders.scan(archive.persistedId))
                } catch { case failure: Throwable => scanned.tryFailure(failure) }
              }: Unit
              scanned.future
            }
            workWhileHolding(externalFolders.endWindows() shouldBe 2)(purgedThenScanned)() shouldBe
              (ScanResult.Scanned(1), Nil)
          }
          settle(archive)
        }
        .map(_.message)

      val name = s"External folder [${archive.persistedId}] \"${nameOf(archive)}\""
      if (isReturnFirst) {
        lines should contain(s"Asset [${back.persistedId}] of $name came back with $path, by its content")
        (keptOf(back.persistedId), assets.getById(back.persistedId).isRecycled) shouldBe
          (Kept(isRecoverable = false, None, Set()), false)
        keptOf(other.persistedId).isRecoverable shouldBe true
      } else {
        lines should contain(s"Asset [${back.persistedId}] of $name was no Recoverable asset any more as $path was read")
        testContext.importFiles(importsOf(archive).last.persistedId).map(_.relPath) should contain(path)
        afterThePurgeQueue()
        List(other, back).filterNot(isPurged) shouldBe empty
      }
    }
  }

  test("A return and Purge now of its asset take turns, whichever is first, and the asset either comes back or is purged") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each order: an External folder with an image beside images that stay. Its file is deleted and scans
     * remove its asset; then it comes back, a scan sees it, and Purge now of the asset is confirmed. As the next scan reads the
     * file, either Purge now is held open once it has purged the asset, while the return waits for the asset
     * (`workWhileHolding`). Or a third transaction holds the row of where the asset's file was, which the return deletes once it
     * has written the asset back, while the return waits there, and Purge now comes and waits for the asset; then the row is let
     * go.
     *
     * Assertions:
     *
     * Neither deadlocks. After Purge now, the return finds the asset no Recoverable one any more, the file is offered to the
     * import, which makes a new asset of it, and the asset is purged. After the return, the asset is back with the file and
     * nothing of what its removal kept is left, and Purge now, which waited for it, is refused as it came back.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (isReturnFirst <- List(true, false)) withClue(s"the return first: $isReturnFirst: ") {
      val png = IntegrationTestUtil.generateRandomImagBytesBgr(44)
      val dir = directory()
      written(dir, "1.png", png)
      for (path <- numbered(2 to 4)) image(dir, path, size = 50 + path.head.asDigit)
      val archive = external(dir, name = s"Archive ${UUID.randomUUID}")
      scanTwice(archive)
      val asset = assetAt(archive, "1.png")
      val id = asset.persistedId
      Files.delete(dir.resolve("1.png"))
      scanTwice(archive)
      keptOf(id).isRecoverable shouldBe true
      written(dir, "1.png", png)
      scanAndSettle(archive) shouldBe ScanResult.Scanned(0)
      val target = PurgeNowTarget.Assets(archive.persistedId, Set(id))
      val shown = externalFolders.toPurgeNow(target).bound
      def purgeNow(): Unit = externalFolders.purgeNow(target, shown) shouldBe Set(id)

      val lines = LoggedLine
        .during {
          if (isReturnFirst) {
            val (scanned, refusals) =
              workWhileHolding(heldPlace(id))(externalFolders.scan(archive.persistedId))(() => purgeNow())
            (scanned, refusals.map(_.map(_.getMessage))) shouldBe (ScanResult.Scanned(0), List(Some(E.RECOVERABLE_GONE)))
          } else
            workWhileHolding(purgeNow())(externalFolders.scan(archive.persistedId))() shouldBe (ScanResult.Scanned(1), Nil)
          settle(archive)
        }
        .map(_.message)

      val name = s"External folder [${archive.persistedId}] \"${nameOf(archive)}\""
      if (isReturnFirst) {
        lines should contain(s"Asset [$id] of $name came back with 1.png, by its content")
        (keptOf(id), assets.getById(id).isRecycled) shouldBe (Kept(isRecoverable = false, None, Set()), false)
      } else {
        lines should contain(s"Asset [$id] of $name was no Recoverable asset any more as 1.png was read")
        testContext.importFiles(importsOf(archive).last.persistedId).map(_.relPath) should contain("1.png")
        afterThePurgeQueue()
        isPurged(asset) shouldBe true
        assetOf(dir.resolve("1.png")).map(_.persistedId).filterNot(_ == id) shouldBe defined
      }
    }
  }

  test("A failure or a stop as the windows end leaves the assets recoverable, or marked for purging for the next start") {

    /**
     * Setup:
     *
     * For each failure, an External folder with six images, whose first is deleted and removed by two scans, and 31 days pass.
     * The database refuses to delete the row of where its file was, which the end of its window deletes last, or to delete the
     * row of the asset, which the purge queue does: as a server that stops before the purge leaves it. The daily job runs; then
     * the refusal is lifted, and the job or the start's requeue of what is marked for purging runs.
     *
     * Assertions:
     *
     * Nothing is left half done. Where the end failed, its transaction is rolled back whole: the asset is a Recoverable asset
     * with all that was kept of it, and the log says what failed. Where the end committed, the asset is no Recoverable asset and
     * is marked for purging, with nothing kept of it, so the requeue takes it. Either way the asset is purged in the end.
     */
    for (isEndRefused <- List(true, false)) withClue(s"the end refused: $isEndRefused: ") {
      val (_, archive, gone, _) = withRemoved()
      letDaysPass(31)
      val id = gone.persistedId
      val kept = keptOf(id)
      val allow =
        if (isEndRefused) refuse("DELETE", "recoverable_asset", id, key = "asset_id") else refuse("DELETE", "asset", id)
      val lines =
        try
          LoggedLine.during {
            externalFolders.endRecoveryWindows()
            if (!isEndRefused) afterThePurgeQueue()
          }
        finally allow()

      if (isEndRefused) {
        lines.exists(
          line =>
            line.level == Level.ERROR &&
              line.message == s"Ending the Recovery windows of External folder [${archive.persistedId}] failed") shouldBe true
        keptOf(id) shouldBe kept
        externalFolders.endRecoveryWindows()
      } else {
        (keptOf(id), assets.getPurgePending.map(_.persistedId)) shouldBe (Kept(isRecoverable = false, None, Set()), List(id))
        library.requeuePurgePending()
      }
      purged(gone)
    }
  }
}
