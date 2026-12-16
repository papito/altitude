package altitude.core.integration

import altitude.test.LoggedLine
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.UUID
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalRestore
import altitude.core.models.PurgeNowTarget
import altitude.core.models.RecoveryWindow
import altitude.core.models.Settings
import altitude.core.models.Stats
import altitude.core.models.ToRestore
import altitude.core.models.User
import altitude.core.util.Sha256

/**
 * An Admin's Restore of a deleted External folder within its Recovery window: it brings back the assets that the deletion took,
 * whole, with their folders, as the External folder was, and a scan then catches up with the directory. It is refused where
 * another holds the path or the name meanwhile, and once the window has ended or the External folder was purged now.
 */
@DoNotDiscover class ExternalFolderRestoreTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def folders = testApp.service.folder
  private def library = testApp.service.library
  private val F = FieldConst.ExternalFolder

  /** Restores the External folder as the test's Admin, and waits until the scan that it starts, if any, is over */
  private def restored(archive: ExternalFolder): ExternalRestore = {
    val restore = externalFolders.restore(archive.persistedId)
    settle(archive)
    restore
  }

  /** The External folder's row, removed or not */
  private def rowOf(archive: ExternalFolder): ExternalFolder = testApp.txManager.asReadOnly {
    testApp.DAO.externalFolder.find(archive.persistedId).orElse(testApp.DAO.externalFolder.findRemoved(archive.persistedId)).get
  }

  /** The names of the folders at the top level that the explorer lists */
  private def topLevel: Set[String] = folders.getTree().children.map(_.name).toSet

  /** The IDs of the assets of the External folder, each by the path of its file */
  private def idsOf(archive: ExternalFolder): Map[String, String] = originalsOf(archive).map(_.swap)

  test("A Restore brings back whole the assets that the deletion took, with their folders, and its scan catches up") {

    /**
     * Setup:
     *
     * An External folder with images at its top, in "Trips/Lisbon" and in "Old". The file in "Old" is deleted and scans remove
     * its asset. An asset in "Trips/Lisbon" is worked on: an album, a Location, a metadata value, an Edit, and Faces of a named
     * and an unnamed Person, whose cover they are. The External folder is deleted. Meanwhile one of its files is deleted and a
     * new one comes. Then the Admin restores it.
     *
     * Assertions:
     *
     * Before the Restore, its confirmation counts the assets that the deletion took, and says until when it can be restored and
     * that a scan follows. The answer names those assets, and the log says what came back. They are back in the Library, in their
     * folders, each with all that was made of it, the covers included, and nothing is left of what was kept of them; the stats
     * count them again. The asset that the scans removed before stays a Recoverable asset beside where its file was, and its
     * folder stays in the Trash. The top folder is at the top level under its name, with "Trips" and "Lisbon" below it. The
     * Restore's scan and those after it catch up with the directory: the new file is an asset, and the asset whose file went
     * meanwhile is removed.
     */
    val dir = directory()
    val paths = List("1.png", "2.png", "Trips/Lisbon/3.png", "Old/4.png")
    val archive = withImages(dir, paths)
    val List(one, two, three, old) = paths.map(assetAt(archive, _)): @unchecked
    val oldSize = Files.size(dir.resolve("Old/4.png"))
    Files.delete(dir.resolve("Old/4.png"))
    scanTwice(archive)
    keptOf(old.persistedId).isRecoverable shouldBe true
    workOn(three)
    val work = workOf(three.persistedId)
    val sorted = testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS)
    val (id, name) = (archive.persistedId, nameOf(archive))
    externalFolders.remove(id) shouldBe 3
    Files.delete(dir.resolve("2.png"))
    image(dir, "new.png", size = 70)

    val until = RecoveryWindow.of(testApp.settings.current).endOf(rowOf(archive).removedAt.get)
    externalFolders.toRestore(id) shouldBe ToRestore(rowOf(archive), name, 3, Some(until), isPaused = false, refusal = None)

    var answer = ExternalRestore(Set(), Map())
    val lines = LoggedLine.during { answer = restored(archive) }.map(_.message)
    val back = Set(one, two, three).map(_.persistedId)
    answer shouldBe ExternalRestore(back, Map())
    lines should contain(
      s"Restored External folder [$id] \"$name\" at $dir, as account [${admin.persistedId}] asked: 3 assets came back")
    for (asset <- List(one, two, three)) assets.getById(asset.persistedId).folderId shouldBe asset.folderId
    liveAssets.intersect(back + old.persistedId) shouldBe back
    workOf(three.persistedId) shouldBe work
    keptOf(three.persistedId) shouldBe Kept(isRecoverable = false, None, Set())
    keptOf(old.persistedId) shouldBe Kept(isRecoverable = true, Some((id, "Old/4.png", oldSize, None)), Set())
    (unheld, testApp.service.stats.reconcile()) shouldBe ((Set(), Set()), Map())
    testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS) shouldBe sorted
    topLevel should contain(name)
    mirroredFolders(archive) shouldBe Set("Trips", "Lisbon")
    folders.getById(old.folderId).isRecycled shouldBe true

    testContext.letExternalFilesRest()
    scanTwice(archive)
    testApp.service.stats.getStats.getStatValue(Stats.SORTED_ASSETS) shouldBe sorted
    originalsOf(archive).values.toSet shouldBe Set("1.png", "Trips/Lisbon/3.png", "new.png")
    keptOf(two.persistedId).isRecoverable shouldBe true
    statusOf(archive) shouldBe ExternalFolderStatus.Available
  }

  test("A Restore brings back the pause, the hold and the path as they were, and ends a pause for an owner who can own none") {

    /**
     * Setup:
     *
     * External folders with six images each, deleted by the test's Admin, as they were: available; paused by an Admin; led to a
     * directory with another image alone, where the scans hold what is missing as the path is not proven; and owned by another
     * Admin, who is demoted once it was deleted, which pauses it for them, where it runs, and where an Admin had paused it.
     *
     * Assertions:
     *
     * Each comes back as it was, owned by whom it was and as paused, held and unproven, and a scan starts unless it is paused, as
     * its confirmation said before. The one paused for its owner is not paused any more, and is the restoring Admin's, as a
     * resume would have it. A path that was proven is still proven.
     *
     * Edge cases:
     *
     * The one that an Admin had paused before its owner was demoted is the restoring Admin's too, and stays paused: the demotion
     * took nothing of that pause.
     */
    // How it is: paused, why, on hold, its path unproven, its owner's ID, and when it was last scanned
    def stateOf(archive: ExternalFolder): (Boolean, Option[String], Boolean, Boolean, String, Option[LocalDateTime]) = {
      val row = rowOf(archive)
      (row.isPaused, row.statusReason, row.heldUpTo.isDefined, row.isPathUnproven, row.accountId, row.lastScanAt)
    }

    val (owner, another) = (testContext.persistAdmin(), testContext.persistAdmin())
    val cases = List[(String, Option[User], ExternalFolder => Unit)](
      ("available", None, _ => ()),
      ("paused by an Admin", None, archive => externalFolders.pause(archive.persistedId)),
      (
        "held at a path not proven",
        None,
        archive => {
          val wrong = directory("wrong")
          image(wrong, "1.png", size = 90)
          editTo(archive, wrong)
          scanTwice(archive)
          statusOf(archive) shouldBe ExternalFolderStatus.OnHold
        }),
      ("paused for its owner", Some(owner), _ => ()),
      ("paused by an Admin, then its owner demoted", Some(another), archive => externalFolders.pause(archive.persistedId))
    )
    for (((state, ownedBy, makeSo), n) <- cases.zipWithIndex) withClue(s"$state: ") {
      val archive = ownedBy match {
        case Some(other) => RequestContext.account.withValue(Some(other))(withImages(directory(), numbered(1 to 6)))
        case None => withImages(directory(), numbered(1 to 6), size = 30 + 10 * n)
      }
      makeSo(archive)
      val before = stateOf(archive)
      externalFolders.remove(archive.persistedId) shouldBe 6
      ownedBy.foreach {
        other =>
          demote(admin, other)
          stateOf(archive)._1 shouldBe true
      }

      val comesBackPaused = externalFolders.toRestore(archive.persistedId).isPaused
      restored(archive).restored should have size 6
      val (isPaused, reason, isHeld, isUnproven, accountId, lastScanAt) = stateOf(archive)
      comesBackPaused shouldBe isPaused
      if (ownedBy.isDefined) (isPaused, reason, accountId) shouldBe (before._1, None, admin.persistedId)
      else (isPaused, reason, isHeld, isUnproven, accountId) shouldBe (before._1, before._2, before._3, before._4, before._5)
      withClue("Whether a scan started: ")(lastScanAt != before._6 shouldBe !isPaused)
    }
  }

  test("A Restore is refused where another holds the path or the name, or the window has ended, and then changes nothing") {

    /**
     * Setup:
     *
     * External folders with two images each, deleted. Then, for each: another External folder is added at its path, inside it or
     * above it; a folder of the Library, a Triaged folder or another External folder is added at the top level under its name; 31
     * days pass; an Admin purges it now, and the purge has not taken its assets yet; or nothing, and it is restored twice. An ID
     * that no External folder has is restored too, and a User asks for a Restore.
     *
     * Assertions:
     *
     * The Restore is refused: the path in the words of an add's refusal, with the other's name and path, the name in those of
     * `nameTaken`, the window's end, the purge, and a Restore that has come before each in words of its own. Its confirmation
     * says the same of the last three before the Restore is asked, and nothing of the path and the name, which the Restore alone
     * asks. The unknown ID is not found, by the confirmation too, and the User is forbidden the Restore. A refused one is still
     * deleted, its assets Recoverable assets, and its top folder in the Trash.
     *
     * Edge cases:
     *
     * Where both the path and the name are held, both are named.
     */
    def other(dir: Path): ExternalFolder = external(dir, name = s"Other ${UUID.randomUUID}")
    def purged(archive: ExternalFolder): Unit =
      testApp.txManager.withTransaction(testApp.DAO.externalFolder.setPurged(archive.persistedId) shouldBe 1)
    def illegal(message: String): Either[Map[String, String], String] = Right(message)
    def refused(errors: (String, String)*): Either[Map[String, String], String] = Left(errors.toMap)

    // What is done once it was deleted, on its directory and under its name, and how the Restore is refused then
    val cases = List[(String, (Path, String, ExternalFolder) => Either[Map[String, String], String])](
      "another External folder at its path" -> {
        (dir, _, _) => refused(F.PATH -> E.EXTERNAL_PATH_SAME.format(nameOf(other(dir)), ""))
      },
      "another External folder inside it" -> {
        (dir, _, _) =>
          val inside = Files.createDirectories(dir.resolve("inside"))
          refused(F.PATH -> E.EXTERNAL_PATH_CONTAINS.format(nameOf(other(inside)), inside, ""))
      },
      "another External folder above it" -> {
        (dir, _, _) => refused(F.PATH -> E.EXTERNAL_PATH_INSIDE.format(nameOf(other(dir.getParent)), dir.getParent, ""))
      },
      "a folder of its name" -> {
        (_, name, _) =>
          folders.add(name.toUpperCase)
          refused(F.NAME -> E.FOLDER_NAME_EXISTS)
      },
      "a Triaged folder of its name" -> {
        (_, name, _) =>
          folders.add(name, fromTriage = true)
          refused(F.NAME -> E.FOLDER_NAME_TRIAGED)
      },
      "another External folder of its name, at its path" -> {
        (dir, name, _) =>
          external(dir, name)
          refused(F.NAME -> E.FOLDER_NAME_EXTERNAL, F.PATH -> E.EXTERNAL_PATH_SAME.format(name, ""))
      },
      "31 days" -> {
        (_, _, _) =>
          letDaysPass(31)
          illegal(E.RECOVERY_WINDOW_ENDED)
      },
      "a Purge now" -> ((_, _, archive) => { purged(archive); illegal(E.EXTERNAL_FOLDER_PURGED) }),
      "a Restore" -> {
        (_, _, archive) =>
          restored(archive): Unit
          illegal(E.EXTERNAL_FOLDER_NOT_DELETED)
      }
    )
    for (((meanwhile, refusalOf), n) <- cases.zipWithIndex) withClue(s"$meanwhile: ") {
      // Each in a directory of its own, as another may be added above it
      val dir = Files.createDirectories(directory().resolve("archive"))
      val archive = withImages(dir, numbered(1 to 2), size = 30 + 10 * n)
      val ids = originalsOf(archive).keySet
      val name = nameOf(archive)
      externalFolders.remove(archive.persistedId) shouldBe 2

      refusalOf(dir, name, archive) match {
        case Left(errors) =>
          externalFolders.toRestore(archive.persistedId).refusal shouldBe None
          refusal(externalFolders.restore(archive.persistedId)) shouldBe errors
        case Right(message) =>
          externalFolders.toRestore(archive.persistedId).refusal shouldBe Some(message)
          intercept[IllegalOperationException](externalFolders.restore(archive.persistedId)).getMessage shouldBe message
      }
      if (meanwhile != "a Restore") {
        rowOf(archive).isRemoved shouldBe true
        (recoverable.intersect(ids), liveAssets.intersect(ids)) shouldBe (ids, Set())
        folders.getById(archive.folderId).isRecycled shouldBe true
      }
    }
    intercept[NotFoundException](externalFolders.restore(UUID.randomUUID.toString))
    intercept[NotFoundException](externalFolders.toRestore(UUID.randomUUID.toString))

    val archive = withImages(directory(), numbered(1 to 2), size = 90)
    externalFolders.remove(archive.persistedId) shouldBe 2
    RequestContext.account.withValue(Some(testContext.persistUser())) {
      intercept[ForbiddenException](externalFolders.restore(archive.persistedId))
    }
    rowOf(archive).isRemoved shouldBe true
  }

  test("A Restore takes its name from a recycled folder, and a drive that is away or having no asset refuses nothing") {

    /**
     * Setup:
     *
     * External folders, deleted. Then a folder of the Library is added under the name of one, and sent to the Trash; the
     * directory of another goes away, as a drive that is taken out; and one had no asset, and is restored 29 days after its
     * deletion. Another with no asset is restored 31 days after it.
     *
     * Assertions:
     *
     * Each but the last is restored. The recycled folder gives the name back, as it moves aside in the Trash. The one whose drive
     * is away is unavailable once its scan is over, with its assets in the Library, and available once the directory is back. The
     * one with no asset comes back with none. The last is refused, as its window has ended.
     */
    val cases = List[(String, Int, (Path, Path, ExternalFolder) => Unit)](
      ("a recycled folder of its name", 2, (_, _, archive) => library.deleteFolderById(folders.add(nameOf(archive)).persistedId)),
      ("its drive away", 2, (dir, away, _) => Files.move(dir, away): Unit),
      ("no asset", 0, (_, _, _) => letDaysPass(29))
    )
    for (((meanwhile, count, change), n) <- cases.zipWithIndex) withClue(s"$meanwhile: ") {
      val (dir, away) = (directory(), directory("away").resolve("drive"))
      val archive =
        if (count == 0) external(dir, s"Empty ${UUID.randomUUID}")
        else withImages(dir, numbered(1 to count), size = 30 + 10 * n)
      val (ids, name) = (originalsOf(archive).keySet, nameOf(archive))
      externalFolders.remove(archive.persistedId) shouldBe count
      change(dir, away, archive)

      restored(archive) shouldBe ExternalRestore(ids, Map())
      (rowOf(archive).isRemoved, nameOf(archive), liveAssets.intersect(ids)) shouldBe (false, name, ids)
      topLevel should contain(name)
      meanwhile match {
        case "a recycled folder of its name" =>
          val aside = testApp.txManager.asReadOnly(
            query("SELECT name_key FROM folder WHERE name = ? AND external_folder_id IS NULL AND is_recycled = TRUE", name))
          aside should have size 1
          aside.head("name_key").toString.trim should startWith("Recycled ")
        case "its drive away" =>
          statusOf(archive) shouldBe ExternalFolderStatus.Unavailable
          Files.move(away, dir)
          scanTwice(archive)
          (statusOf(archive), liveAssets.intersect(ids)) shouldBe (ExternalFolderStatus.Available, ids)
        case _ =>
      }
    }

    val empty = external(directory(), s"Empty ${UUID.randomUUID}")
    externalFolders.remove(empty.persistedId) shouldBe 0
    letDaysPass(31)
    intercept[IllegalOperationException](externalFolders.restore(empty.persistedId)).getMessage shouldBe E.RECOVERY_WINDOW_ENDED
  }

  test("An asset whose content another has taken stays recoverable through a Restore, and comes back once the content is free") {

    /**
     * Setup:
     *
     * An External folder with three images, one of which is worked on. It is deleted, and an upload has the content of that one.
     * Then it is restored, and scanned. Then the upload is sent to the Trash, and the scans go on.
     *
     * Assertions:
     *
     * The Restore brings back the other two, and answers that the one stays a Recoverable asset as the upload has its content,
     * with the path of its file. It is so beside where its file was, with what it was in, and its file is a duplicate, which the
     * scans leave so. Once the content is free, the scans read the file again, and the asset comes back with it, whole.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val ids = idsOf(archive)
    val taken = assetAt(archive, "1.png")
    workOn(taken)
    val work = workOf(taken.persistedId)
    externalFolders.remove(archive.persistedId) shouldBe 3
    val upload =
      testContext.insertAsset(testContext.makeAsset(user = Some(admin)).copy(checksum = Sha256.hex(dir.resolve("1.png"))))

    restored(archive) shouldBe
      ExternalRestore(
        Set(ids("2.png"), ids("3.png")),
        Map(taken.persistedId -> upload.persistedId),
        Map(taken.persistedId -> "1.png"))
    scanTwice(archive)
    val kept = keptOf(taken.persistedId)
    (kept.isRecoverable, kept.place.map(_._2), kept.memberships.size) shouldBe (true, Some("1.png"), 2)
    memory(archive)("1.png") shouldBe (State.Duplicate, 0)
    unheld shouldBe (Set(), Set())

    library.recycleAssets(Set(upload.persistedId)): Unit
    scanTwice(archive)
    (keptOf(taken.persistedId), memory(archive)("1.png")._1) shouldBe (Kept(isRecoverable = false, None, Set()), State.Indexed)
    workOf(taken.persistedId) shouldBe work
    testApp.service.stats.reconcile() shouldBe Map()
  }

  // -- Locks ---------------------------------------------------------------------------------------------------------------------

  test("A Restore and the end of the windows take turns at the deleted External folder's row, whichever is first") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each order: a paused External folder with four images, the file of one of which was deleted 31 days ago
     * and its asset removed by scans then, so that its window has ended. The External folder is deleted now. Either the daily job
     * has purged that asset and holds its transaction open, and the Restore comes; or the Restore holds its own, and the job
     * comes. Each that comes waits at the External folder's row.
     *
     * Assertions:
     *
     * Neither deadlocks, and the Restore brings back the three assets that the deletion took either way. After the job, the asset
     * whose window had ended is purged. After the Restore, the job purges nothing, as the External folder is in the Library and
     * paused, which holds the window open: the asset stays recoverable.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (isRestoreFirst <- List(false, true)) withClue(s"the Restore first: $isRestoreFirst: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 4), size = if (isRestoreFirst) 50 else 30)
      val ids = originalsOf(archive).keySet
      val gone = assetAt(archive, "1.png")
      Files.delete(dir.resolve("1.png"))
      scanTwice(archive)
      letDaysPass(31)
      externalFolders.pause(archive.persistedId)
      externalFolders.remove(archive.persistedId) shouldBe 3

      val kept = ids - gone.persistedId
      def restore(): Unit = externalFolders.restore(archive.persistedId) shouldBe ExternalRestore(kept, Map())
      if (isRestoreFirst) contend(restore(), externalFolders.endWindows() shouldBe 0)
      else contend(externalFolders.endWindows() shouldBe 1, restore())

      (rowOf(archive).isRemoved, liveAssets.intersect(ids)) shouldBe (false, kept)
      if (isRestoreFirst) keptOf(gone.persistedId).isRecoverable shouldBe true
      else {
        afterThePurgeQueue()
        isPurged(gone) shouldBe true
      }
    }
  }

  test("A Restore and Purge now of the deleted External folder take turns at the tree, and the second is refused") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each order: a paused External folder with three images, deleted, and Purge now of it confirmed. Either
     * Purge now holds its transaction open once it has purged, and the Restore comes; or the Restore holds its own, and Purge now
     * comes. Each that comes waits for the tree's turn.
     *
     * Assertions:
     *
     * Neither deadlocks. After Purge now, the Restore is refused as the External folder was purged, and its assets and then the
     * External folder go. After the Restore, Purge now is refused as it was restored, and the assets are in the Library.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (isRestoreFirst <- List(false, true)) withClue(s"the Restore first: $isRestoreFirst: ") {
      val archive = withImages(directory(), numbered(1 to 3), size = if (isRestoreFirst) 50 else 30)
      val ids = originalsOf(archive).keySet
      externalFolders.pause(archive.persistedId)
      externalFolders.remove(archive.persistedId) shouldBe 3
      val target = PurgeNowTarget.Deleted(archive.persistedId)
      val shown = externalFolders.toPurgeNow(target).bound

      def refusedAs(message: String)(write: => Any): Unit =
        intercept[IllegalOperationException](write).getMessage shouldBe message
      if (isRestoreFirst)
        contend(
          externalFolders.restore(archive.persistedId).restored shouldBe ids,
          refusedAs(E.EXTERNAL_FOLDER_RESTORED)(externalFolders.purgeNow(target, shown)))
      else
        contend(
          externalFolders.purgeNow(target, shown) shouldBe ids,
          refusedAs(E.EXTERNAL_FOLDER_PURGED)(externalFolders.restore(archive.persistedId)))

      if (isRestoreFirst) liveAssets.intersect(ids) shouldBe ids
      else {
        afterThePurgeQueue()
        allAssets.map(_.persistedId).toSet.intersect(ids) shouldBe empty
        eventually(testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(archive.persistedId)) shouldBe None)
      }
    }
  }

  test("A Restore and an add of an External folder at its path take turns at the paths, and the second is refused") {

    /**
     * Setup:
     *
     * On PostgreSQL, for each order: a paused External folder with two images, deleted, whose path is free then. Either an add of
     * another External folder at that path holds its transaction open, and the Restore comes; or the Restore holds its own, and
     * the add comes. Each that comes waits for the turn of the paths.
     *
     * Assertions:
     *
     * Neither deadlocks, and the second is refused for the path, which the first holds.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    for (isRestoreFirst <- List(false, true)) withClue(s"the Restore first: $isRestoreFirst: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 2), size = if (isRestoreFirst) 50 else 30)
      val name = nameOf(archive)
      externalFolders.pause(archive.persistedId)
      externalFolders.remove(archive.persistedId) shouldBe 2
      val other = s"Other ${UUID.randomUUID}"

      if (isRestoreFirst)
        contend(
          externalFolders.restore(archive.persistedId): Unit,
          refusal(external(dir, other)) shouldBe Map(F.PATH -> E.EXTERNAL_PATH_SAME.format(name, "")))
      else
        contend(
          external(dir, other): Unit,
          refusal(externalFolders.restore(archive.persistedId)) shouldBe Map(F.PATH -> E.EXTERNAL_PATH_SAME.format(other, "")))
      rowOf(archive).isRemoved shouldBe !isRestoreFirst
    }
  }

  test("The delete of what is left of a deleted External folder leaves it where a Restore has brought it back meanwhile") {

    /**
     * Setup:
     *
     * On PostgreSQL: an External folder with no asset, deleted 31 days ago, while the Recovery window is raised to 60 days. A
     * Restore holds its transaction open. Then the window is set back to 30 days, so that the delete of what is left of deleted
     * External folders finds this one to be deleted, and waits for the tree's turn.
     *
     * Assertions:
     *
     * Once the Restore has committed, the delete finds the External folder in the Library, and leaves it as it is.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val archive = external(directory(), s"Empty ${UUID.randomUUID}")
    externalFolders.remove(archive.persistedId) shouldBe 0
    letDaysPass(31)
    withSetting(Settings.EXTERNAL_FOLDER_RECOVERY_DAYS, "60") {
      contend(
        externalFolders.restore(archive.persistedId) shouldBe ExternalRestore(Set(), Map()), {
          testApp.settings.save(Map(Settings.EXTERNAL_FOLDER_RECOVERY_DAYS -> "30"))
          externalFolders.finishRemovals()
        }
      )
    }
    settle(archive)
    (rowOf(archive).isRemoved, folders.getById(archive.folderId).isRecycled) shouldBe (false, false)
  }

  test("An import of a content that a Restore brings back, whose insert has not committed, refuses the Restore whole") {

    /**
     * Setup:
     *
     * On PostgreSQL: a paused External folder with three images, deleted. An import of the content of one of them holds its new
     * row uncommitted while the Restore waits on it. Then the Restore is asked again.
     *
     * Assertions:
     *
     * The Restore did not see the import's row when it read which contents are taken, so PostgreSQL refuses its write: it fails
     * with words that say to try again, and the External folder is still deleted, with its assets Recoverable assets. The next
     * Restore brings back the other two, and the one stays a Recoverable asset, as the import has its content.
     */
    assume(testApp.dataSourceType == Const.DbEngineName.POSTGRES)
    val archive = withImages(directory(), numbered(1 to 3))
    val ids = idsOf(archive)
    val content = assetAt(archive, "1.png").checksum
    externalFolders.pause(archive.persistedId)
    externalFolders.remove(archive.persistedId) shouldBe 3
    val imported = new java.util.concurrent.atomic.AtomicReference[Asset]()

    val refused = intercept[IllegalOperationException] {
      contend(
        first = imported.set(library.persistAndIndex(testContext.makeAsset(user = Some(admin)).copy(checksum = content))),
        second = externalFolders.restore(archive.persistedId): Unit
      )
    }
    refused.getMessage shouldBe E.CONTENT_IMPORTED_MEANWHILE
    (rowOf(archive).isRemoved, recoverable.intersect(ids.values.toSet)) shouldBe (true, ids.values.toSet)

    externalFolders.restore(archive.persistedId) shouldBe
      ExternalRestore(
        Set(ids("2.png"), ids("3.png")),
        Map(ids("1.png") -> imported.get.persistedId),
        Map(ids("1.png") -> "1.png"))
  }
}
