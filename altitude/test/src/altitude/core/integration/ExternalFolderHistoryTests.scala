package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.IntegrationTestUtil.pngWithTextChunk
import altitude.test.LoggedLine
import altitude.test.Markup.plain
import altitude.test.StatementCall
import ch.qos.logback.classic.Level
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.SQLException
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalFolder
import altitude.core.models.ExternalFolderStatus
import altitude.core.models.ExternalHistoryCause
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryReason
import altitude.core.models.HistoryListed
import altitude.core.models.HoldReason
import altitude.core.models.LibraryHistoryFilter
import altitude.core.models.PurgeNowTarget
import altitude.core.models.Repository
import altitude.core.models.Settings
import altitude.core.models.User
import altitude.core.routes.web.partial.HistoryWords
import altitude.core.service.scan.ExternalReturns
import altitude.core.service.scan.Losses
import altitude.core.service.scan.ScanResult
import altitude.core.util.Sha256
import altitude.core.util.Util

/** The External folder history: its entries and their files as stored on both engines, and as written by each change it records */
@DoNotDiscover class ExternalFolderHistoryTests(override val testApp: Altitude)
  extends IntegrationTestCore
  with ExternalDirectories {

  private def history = testApp.DAO.externalHistory

  private val Kind = ExternalHistoryKind

  /** What an entry says, as a test expects it: its kind, the ID of who made it, why, how many assets, and its files ([[told]]) */
  private case class Said(
      kind: ExternalHistoryKind,
      actor: Option[String] = None,
      reason: Option[ExternalHistoryReason] = None,
      assets: Option[Int] = None,
      files: List[(String, Option[String], Option[ExternalHistoryReason])] = Nil)

  /** The reason of an enum's case, or of none */
  private def why(cause: Product): Option[ExternalHistoryReason] = Some(ExternalHistoryReason.of(cause))

  /** A file of an entry, as [[Said]] lists it: its path, its asset and why */
  private def file(relPath: String, assetId: String, reason: Option[ExternalHistoryReason] = None) =
    (relPath, Some(assetId), reason)

  /** The reason with only a code, as for an enum case with no fields */
  private def code(code: String): Option[ExternalHistoryReason] = Some(ExternalHistoryReason(code))

  /** The entries of the External folder in the context repository, oldest first */
  private def entriesOf(externalFolder: ExternalFolder): List[ExternalHistoryEntry] = {
    val sql = "SELECT id FROM external_history WHERE repository_id = ? AND external_folder_id = ? ORDER BY created_at, id"
    testApp.txManager.asReadOnly {
      query(sql, RequestContext.getRepository.persistedId, externalFolder.persistedId)
        .map(row => history.getById(row("id").toString))
    }
  }

  /** How many entries, and how many files, the histories of all Libraries have */
  private def everything: (Long, Long) = testApp.txManager.asReadOnly {
    def count(table: String) = query(s"SELECT COUNT(*) AS n FROM $table").head("n").toString.toLong
    (count("external_history"), count("external_history_file"))
  }

  /** An External folder on a new directory that `owner` added, in the context Library or in `library` */
  private def ownedBy(owner: User, library: Option[Repository] = None, name: String = "Archive"): ExternalFolder = {
    def add() = RequestContext.account.withValue(Some(owner))(external(directory(), name))
    library.fold(add())(asAdmin(_)(add()))
  }

  /** What each entry of the External folder says ([[Said]]), oldest first */
  private def saidOf(externalFolder: ExternalFolder): List[Said] =
    entriesOf(externalFolder).map {
      entry =>
        val files = storedFiles(entry.persistedId).map((_, relPath, assetId, reason) => (relPath, assetId, reason))
        Said(entry.kind, entry.actor.map(_.id), entry.reason, entry.assets, files)
    }

  /** The name and the path that each entry of the External folder keeps, oldest first */
  private def namedIn(externalFolder: ExternalFolder): List[(String, String)] =
    entriesOf(externalFolder).map(entry => (entry.name, entry.path))

  /**
   * An entry with a preset ID, so that its files can name it before it is written, for an External folder that has no row, like
   * one deleted long ago: the history has no foreign key to it
   */
  private def entryOf(kind: ExternalHistoryKind): ExternalHistoryEntry =
    ExternalHistoryEntry(
      id = Some(BaseDao.genId),
      externalFolderId = BaseDao.genId,
      name = "Archive",
      path = "/volumes/archive",
      kind = kind)

  /** The entry as stored, written with its files in one transaction */
  private def written(entry: ExternalHistoryEntry, files: Seq[ExternalHistoryFile] = Nil): ExternalHistoryEntry =
    testApp.txManager.withTransaction {
      val stored = history.add(entry)
      history.addFiles(files)
      stored
    }

  private def storedEntry(id: String): ExternalHistoryEntry = testApp.txManager.asReadOnly(history.getById(id))

  /**
   * An entry dated that many days ago, in the context Library or in `library`. It is dated as it is written, since the schema
   * refuses updates. By default it is for an External folder deleted long ago ([[entryOf]]), with two files whose assets are
   * gone.
   */
  private def aged(
      days: Int,
      library: Option[Repository] = None,
      entry: ExternalHistoryEntry = entryOf(ExternalHistoryKind.Removed),
      files: Seq[(String, Option[String])] = Seq("a.png" -> Some(BaseDao.genId), "b.png" -> Some(BaseDao.genId)))
      : ExternalHistoryEntry = {
    val old = entry.copy(createdAt = Some(Util.utcNow.minusDays(days).toLocalDateTime))
    val listed =
      files.map((relPath, assetId) => ExternalHistoryFile(entryId = old.persistedId, relPath = relPath, assetId = assetId))
    def write() = written(old, listed)
    library.fold(write())(asAdmin(_)(write()))
  }

  /** How many files the entry has, if it is still in any Library's history */
  private def keptWith(entry: ExternalHistoryEntry): Option[Int] =
    Option.when(testApp.txManager.asReadOnly(query("SELECT id FROM external_history WHERE id = ?", entry.persistedId)).nonEmpty)(
      storedFiles(entry.persistedId).size)

  /** What a file of an entry says: its entry, path, asset and reason */
  private def told(file: ExternalHistoryFile) = (file.entryId, file.relPath, file.assetId, file.reason)

  /** The stored files of the entry, by path, each with what it says ([[told]]) */
  private def storedFiles(entryId: String): List[(String, String, Option[String], Option[ExternalHistoryReason])] =
    testApp.txManager
      .asReadOnly {
        query(
          "SELECT entry_id, rel_path, asset_id, reason, params FROM external_history_file WHERE entry_id = ? ORDER BY rel_path",
          entryId)
      }
      .map {
        row =>
          def text(column: String) = Option(row(column)).map(_.toString)
          val params = text("params").fold(ujson.Obj())(ujson.read(_).asInstanceOf[ujson.Obj])
          (
            row("entry_id").toString,
            row("rel_path").toString,
            text("asset_id"),
            text("reason").map(ExternalHistoryReason(_, params)))
      }

  test("External folder history stores each entry with all its files") {

    /**
     * Setup:
     *
     * The entry of a scan's returns, written with more files than one statement inserts: files that brought back Recoverable
     * assets by content, and files that brought none back, each with its asset, if any, and the return's reason
     * (`ExternalReturns.Why`): the content taken by another asset, several possible assets, or an asset that is no longer a
     * Recoverable asset.
     *
     * Assertions:
     *
     * The entry reads back as it was written, with its ID and its time, and it has every file once, each with its path, its asset
     * and its reason with the reason's parameters as they were written.
     *
     * Edge cases:
     *
     * A reason with no parameters reads back with none, and a file with no asset with none.
     */
    val returns = entryOf(ExternalHistoryKind.Returned)
    def file(relPath: String, assetId: Option[String], code: String, params: ujson.Obj = ujson.Obj()) =
      ExternalHistoryFile(
        entryId = returns.persistedId,
        relPath = relPath,
        assetId = assetId,
        reason = Some(ExternalHistoryReason(code, params)))
    val candidates = List(BaseDao.genId, BaseDao.genId).sorted
    val files = (1 to 1234).map(n => file(f"2024/$n%04d.jpg", Some(BaseDao.genId), "ByContent")) ++ Seq(
      file("taken.jpg", Some(BaseDao.genId), "ContentTaken", ujson.Obj("holder_id" -> BaseDao.genId, "is_new_content" -> true)),
      file("twins.jpg", None, "Several", ujson.Obj("asset_ids" -> ujson.Arr.from(candidates))),
      file("purged.jpg", Some(BaseDao.genId), "NoLongerRecoverable")
    )
    val entry = written(returns, files)

    storedEntry(entry.persistedId) shouldBe entry
    entry.createdAt should not be empty
    storedFiles(entry.persistedId) shouldBe files.map(told).sortBy(_._2)
  }

  test("External folder history stores every entry kind, including the deletion's asset count and empty file list") {

    /**
     * Setup:
     *
     * An entry of each kind for one External folder that no longer has a row: an Admin's with who they were, a scan's reasons
     * with their parameters (a Removal hold's), and a deletion's with how many assets it took, dated at the deletion an hour
     * earlier.
     *
     * Assertions:
     *
     * Each entry reads back as it was written, with its kind, its actor, its reason, its count of assets and its time, and the
     * deletion's lists no file.
     */
    val deletedAt = Util.utcNow.minusHours(1).toLocalDateTime
    val entries = ExternalHistoryKind.values.toList.map {
      kind =>
        val entry = entryOf(kind).copy(actor = Some(AccountSnapshot.of(admin)))
        kind match {
          case ExternalHistoryKind.HoldBegun =>
            entry.copy(actor = None, reason = Some(ExternalHistoryReason("AtLimit", ujson.Obj("removed_lately" -> 12))))
          case ExternalHistoryKind.Deleted => entry.copy(assets = Some(3), createdAt = Some(deletedAt))
          case _ => entry
        }
    }

    for (entry <- entries) withClue(s"${entry.kind}: ") {
      val stored = written(entry)

      storedEntry(stored.persistedId) shouldBe stored
      stored.copy(createdAt = entry.createdAt) shouldBe entry
      if (entry.kind == ExternalHistoryKind.Deleted) {
        stored.createdAt shouldBe Some(deletedAt)
        storedFiles(stored.persistedId) shouldBe empty
      }
    }
  }

  test("History rows cannot be updated, and deleting an entry removes its files") {

    /**
     * Setup:
     *
     * An entry of the External folder history with two files.
     *
     * Assertions:
     *
     * A hand-written update of the entry, or of its files, is refused on both engines, even one that changes nothing, and the
     * entry and its files are as they were. Deleting the entry, as its prune and the deletion of its Library do, also deletes its
     * files.
     */
    val removal = entryOf(ExternalHistoryKind.Removed)
    val entry =
      written(
        removal,
        Seq("a.jpg", "b.jpg").map(relPath => ExternalHistoryFile(entryId = removal.persistedId, relPath = relPath)))
    val files = storedFiles(entry.persistedId)
    files should have size 2

    val updates = List(
      ("external_history", "UPDATE external_history SET name = ? WHERE id = ?", List("Changed", entry.persistedId)),
      ("external_history", "UPDATE external_history SET name = name WHERE id = ?", List(entry.persistedId)),
      (
        "external_history_file",
        "UPDATE external_history_file SET rel_path = ? WHERE entry_id = ?",
        List("c.jpg", entry.persistedId))
    )

    for ((table, sql, values) <- updates) withClue(s"$sql: ") {
      val refused = intercept[SQLException](testApp.txManager.withTransaction(update(sql, values*)))
      refused.getMessage should include(s"$table is append-only")
    }

    storedEntry(entry.persistedId) shouldBe entry
    storedFiles(entry.persistedId) shouldBe files

    testApp.txManager.withTransaction(update("DELETE FROM external_history WHERE id = ?", entry.persistedId))

    storedFiles(entry.persistedId) shouldBe empty
  }

  test("History records each scan removal, Removal hold and Admin removal with its files and actor") {

    /**
     * Setup:
     *
     * An External folder with eight assets and a removal limit of 3. The file of one is deleted, and two scans remove its asset.
     * The files of three more go, which puts the External folder on a Removal hold, and one of them comes back under another
     * name. An Admin has the held assets removed. The next scans read the file that came back. Then the files of three more go,
     * which causes a new hold, the Admin has all of their assets removed, and two scans follow.
     *
     * Assertions:
     *
     * The history of the External folder has an entry for each, in order. The scan's removal lists the asset's file and when the
     * scans first missed it, with no actor. The hold's beginning says why, with no actor. The Admin's first removal lists the
     * files of the two assets removed and the one that stays on hold with the reason, the file that may be its own. It says that
     * it ended no hold and proved no path. The end of the hold, once that file is read and its asset moves there, has no actor.
     * The Admin's second removal is one entry, which says that it ended the hold: no other entry follows it. Each keeps the
     * External folder's name and path.
     */
    withSetting(Settings.EXTERNAL_FOLDER_REMOVAL_LIMIT, "3") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 8))
      val ids = numbered(1 to 8).map(path => path -> assetAt(archive, path).persistedId).toMap
      def removeAll(): Int =
        externalFolders.removeGone(archive.persistedId, externalFolders.removalHold(archive.persistedId).get.bound).removed

      Files.delete(dir.resolve("1.png"))
      scanAndSettle(archive)
      val missedSince = testContext.externalMemory(archive).find(_.relPath == "1.png").flatMap(_.missedSince).get
      scanAndSettle(archive)

      val away = directory("away")
      for (path <- numbered(2 to 7)) Files.move(dir.resolve(path), away.resolve(path))
      for (path <- numbered(5 to 7)) Files.move(away.resolve(path), dir.resolve(path))
      scanTwice(archive)
      Files.move(away.resolve("2.png"), dir.resolve("two.png"))
      removeAll() shouldBe 2
      scanTwice(archive)
      externalFolders.removalHold(archive.persistedId) shouldBe None

      for (path <- numbered(5 to 7)) Files.move(dir.resolve(path), away.resolve(path))
      scanTwice(archive)
      removeAll() shouldBe 3
      scanTwice(archive)
      statusOf(archive) shouldBe ExternalFolderStatus.Available

      def decided(endedHold: Boolean) = why(ExternalHistoryCause.HoldDecided(endedHold, provedPath = false))
      val said = saidOf(archive)
      said.take(4) shouldBe List(
        Said(Kind.Removed, files = List(file("1.png", ids("1.png"), why(ExternalHistoryCause.Missed(missedSince))))),
        Said(Kind.HoldBegun, reason = why(HoldReason.AtLimit(removedLately = 1))),
        Said(
          Kind.RemovedGone,
          admin.id,
          decided(endedHold = false),
          files = List(
            file("2.png", ids("2.png"), why(Losses.Kept.Unread("two.png"))),
            file("3.png", ids("3.png")),
            file("4.png", ids("4.png")))
        ),
        Said(Kind.HoldEnded)
      )
      said.drop(4).map(_.kind) shouldBe List(Kind.HoldBegun, Kind.RemovedGone)
      said.last shouldBe
        Said(
          Kind.RemovedGone,
          admin.id,
          decided(endedHold = true),
          files = numbered(5 to 7).map(path => file(path, ids(path))).toList)
      namedIn(archive).distinct shouldBe List((nameOf(archive), archive.path))
    }
  }

  test("History records path changes and their confirmation, whether confirmed by scanning or by an Admin") {

    /**
     * Setup:
     *
     * An External folder with six assets. An Admin edits its path to a copy of its directory in which three files have other
     * pictures, which puts it on a Removal hold, and accepts the changes. Then the Admin edits the path to a copy of that
     * directory that lacks a file, which causes a new hold, and has that file's asset removed. Then the Admin edits the path to a
     * copy of that one, which the next scans find complete.
     *
     * Assertions:
     *
     * Each edit is an entry by the Admin, which keeps the new path and names the old one. Each hold's beginning says that the
     * path is not proven yet. Accepting the changes is one entry by the Admin, with the three files and their assets, which says
     * that it ended the hold and proved the path; so is the removal, with the file of the asset. The third path is proven by the
     * scan that finds it complete, an entry with no actor.
     */
    val first = directory("first")
    val archive = withImages(first, numbered(1 to 6))
    val ids = numbered(1 to 6).map(path => path -> assetAt(archive, path).persistedId).toMap
    def copied(from: java.nio.file.Path, name: String, paths: Seq[String]): java.nio.file.Path = {
      val to = directory(name)
      for (path <- paths) Files.copy(from.resolve(path), to.resolve(path), StandardCopyOption.COPY_ATTRIBUTES)
      to
    }
    def shown = externalFolders.removalHold(archive.persistedId).get.bound
    val second = copied(first, "second", numbered(1 to 6))
    for (n <- 1 to 3) image(second, s"$n.png", size = 70 + n)

    editTo(archive, second)
    for (_ <- 1 to 3) scanAndSettle(archive)
    externalFolders.acceptChanges(archive.persistedId, shown)
    stored(archive).isPathUnproven shouldBe false
    for (_ <- 1 to 2) scanAndSettle(archive)

    val third = copied(second, "third", numbered(1 to 5))
    editTo(archive, third)
    for (_ <- 1 to 3) scanAndSettle(archive)
    (statusOf(archive), stored(archive).isPathUnproven) shouldBe (ExternalFolderStatus.OnHold, true)
    externalFolders.removeGone(archive.persistedId, shown).removed shouldBe 1
    (statusOf(archive), stored(archive).isPathUnproven) shouldBe (ExternalFolderStatus.Available, false)

    val fourth = copied(third, "fourth", numbered(1 to 5))
    editTo(archive, fourth)
    scanTwice(archive)
    stored(archive).isPathUnproven shouldBe false

    val settled = why(ExternalHistoryCause.HoldDecided(endedHold = true, provedPath = true))
    saidOf(archive) shouldBe List(
      Said(Kind.PathEdited, admin.id, why(ExternalHistoryCause.MovedFrom(first.toString))),
      Said(Kind.HoldBegun, reason = why(HoldReason.PathUnproven)),
      Said(Kind.ChangesAccepted, admin.id, settled, files = numbered(1 to 3).map(path => file(path, ids(path))).toList),
      Said(Kind.PathEdited, admin.id, why(ExternalHistoryCause.MovedFrom(second.toString))),
      Said(Kind.HoldBegun, reason = why(HoldReason.PathUnproven)),
      Said(Kind.RemovedGone, admin.id, settled, files = List(file("6.png", ids("6.png")))),
      Said(Kind.PathEdited, admin.id, why(ExternalHistoryCause.MovedFrom(third.toString))),
      Said(Kind.PathProven)
    )
    namedIn(archive).map(_._2) shouldBe (List.fill(3)(second) ::: List.fill(3)(third) ::: List.fill(2)(fourth)).map(_.toString)
  }

  test("History records each pause, resume and change in directory availability once with its actor") {

    /**
     * Setup:
     *
     * An External folder that an Admin pauses twice and resumes twice. Its directory is moved away for two scans, then moved back
     * for two more. Another Admin's External folder is paused by the deactivation of its owner. The test unpauses it, a state
     * that no account write leaves, and then a scan finds the owner deactivated.
     *
     * Assertions:
     *
     * The first External folder has one entry each for the pause and the resume, by the Admin, and, with no actor, one for the
     * directory becoming unavailable, with the reason, and one for it being available again. The second has one for the account
     * write's pause, by the Admin who made it, and one for the scan's, with no actor. Each names the owner as the account was
     * then.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 2))
    for (_ <- 1 to 2) externalFolders.pause(archive.persistedId)
    for (_ <- 1 to 2) externalFolders.resume(archive.persistedId)
    val aside = directory("aside").resolve("moved")
    Files.move(dir, aside)
    scanAndSettle(archive)
    val problem = stored(archive).statusReason.get
    scanAndSettle(archive)
    Files.move(aside, dir)
    for (_ <- 1 to 2) scanAndSettle(archive)

    val owner = testContext.persistAdmin()
    val theirs = ownedBy(owner)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)
    testApp.txManager.withTransaction(testApp.DAO.externalFolder.setPaused(theirs.persistedId, isPaused = false, reason = None))
    scan(theirs) shouldBe ScanResult.Blocked(Const.ScannedDirectory.OWNER_DEACTIVATED)

    saidOf(archive) shouldBe List(
      Said(Kind.Paused, admin.id),
      Said(Kind.Resumed, admin.id),
      Said(Kind.Unavailable, reason = why(ExternalHistoryCause.Problem(problem))),
      Said(Kind.Available)
    )
    val deactivated = why(ExternalHistoryCause.OwnerDeactivated(AccountSnapshot.of(owner)))
    saidOf(theirs) shouldBe List(Said(Kind.Paused, admin.id, deactivated), Said(Kind.Paused, reason = deactivated))
  }

  test("History records deletion, Restore, Purge now and Recovery window expiry with their affected assets") {

    /**
     * Setup:
     *
     * An External folder with three images. An Admin deletes it, and an upload has the content of the first; the Admin restores
     * it, purges the first now, deletes it again and purges it now. Another External folder with six images, two of whose files
     * are deleted and removed by scans, and 31 days pass; the daily job ends the windows twice.
     *
     * Assertions:
     *
     * The first has an entry for each, by the Admin. A deletion counts the assets it took, and lists no file. The Restore counts
     * the two that came back, and lists the one that stays a Recoverable asset, with the asset that has its content. Each Purge
     * now lists the file of each asset it purged, as the removal kept it, with the kind of its target. The entries stay once its
     * row is gone. The second has one entry from the daily job, with no actor, with the files of the two assets, though the job
     * ran twice.
     */
    val dir = directory()
    val archive = withImages(dir, numbered(1 to 3))
    val ids = numbered(1 to 3).map(path => path -> assetAt(archive, path).persistedId).toMap
    externalFolders.remove(archive.persistedId) shouldBe 3
    val upload =
      testContext.insertAsset(testContext.makeAsset(user = Some(admin)).copy(checksum = Sha256.hex(dir.resolve("1.png"))))
    externalFolders.restore(archive.persistedId).contentTaken shouldBe Map(ids("1.png") -> upload.persistedId)
    settle(archive)
    confirmedPurge(PurgeNowTarget.Assets(archive.persistedId, Set(ids("1.png")))) shouldBe Set(ids("1.png"))
    externalFolders.remove(archive.persistedId) shouldBe 2
    confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId)) shouldBe Set(ids("2.png"), ids("3.png"))
    // Its row goes once the purge queue has taken its assets
    eventually(testApp.txManager.asReadOnly(testApp.DAO.externalFolder.findRemoved(archive.persistedId)) shouldBe None)

    val otherDir = directory()
    val other = withImages(otherDir, numbered(1 to 6))
    val gone = numbered(1 to 2).map(path => file(path, assetAt(other, path).persistedId)).toList
    for (path <- numbered(1 to 2)) Files.delete(otherDir.resolve(path))
    scanTwice(other)
    letDaysPass(31)
    externalFolders.endWindows() shouldBe 2
    externalFolders.endWindows() shouldBe 0

    val taken = ExternalReturns.Why.ContentTaken(ids("1.png"), upload.persistedId, isNewContent = false)
    saidOf(archive) shouldBe List(
      Said(Kind.Deleted, admin.id, assets = Some(3)),
      Said(Kind.Restored, admin.id, assets = Some(2), files = List(file("1.png", ids("1.png"), why(taken)))),
      Said(Kind.PurgedNow, admin.id, code("Assets"), files = List(file("1.png", ids("1.png")))),
      Said(Kind.Deleted, admin.id, assets = Some(2)),
      Said(Kind.PurgedNow, admin.id, code("Deleted"), files = List(file("2.png", ids("2.png")), file("3.png", ids("3.png"))))
    )
    saidOf(other).filter(_.kind == Kind.WindowEnded) shouldBe List(Said(Kind.WindowEnded, files = gone))
  }

  test("A scan records one history entry for returning files, with the outcome and reason for each") {

    /**
     * Setup:
     *
     * An External folder with twelve images, four of whose files are deleted and removed by scans. An upload has the content of
     * the third. The files come back: the first with its content at another path, the second retagged, the third and the fourth
     * as they were. The first scan that reads them cannot record the return of the fourth; the next scans can.
     *
     * Assertions:
     *
     * The scan that read them has one entry of returns, with no actor: the first came back by its content, the second by its
     * picture, and the third did not, as the upload has its content. The fourth, whose return failed along with its record, did
     * not come back then. The scan that brought it back has the entry of its return.
     */
    val dir = directory()
    val pngs = (1 to 4).map(n => IntegrationTestUtil.generateRandomImagBytesBgr(60 + n))
    for ((png, n) <- pngs.zipWithIndex) written(dir, s"${n + 1}.png", png)
    for ((path, n) <- numbered(5 to 12).zipWithIndex) image(dir, path, size = 40 + n)
    val archive = external(dir)
    scanTwice(archive)
    val ids = numbered(1 to 4).map(path => path -> assetAt(archive, path).persistedId).toMap
    for (path <- numbered(1 to 4)) Files.delete(dir.resolve(path))
    scanTwice(archive)
    recoverable shouldBe ids.values.toSet
    val upload = testContext.insertAsset(testContext.makeAsset(user = Some(admin)).copy(checksum = Sha256.hex(pngs(2))))

    written(dir, "moved/1.png", pngs(0))
    written(dir, "2.png", pngWithTextChunk(pngs(1), "Comment", "tagged"))
    written(dir, "3.png", pngs(2))
    written(dir, "4.png", pngs(3))
    val allowRecord = refuse("INSERT", "external_history_file", ids("4.png"))
    try scanTwice(archive)
    finally allowRecord()
    recoverable shouldBe Set(ids("3.png"), ids("4.png"))
    scanTwice(archive)
    recoverable shouldBe Set(ids("3.png"))

    val taken = ExternalReturns.Why.ContentTaken(ids("3.png"), upload.persistedId, isNewContent = false)
    saidOf(archive).filter(_.kind == Kind.Returned) shouldBe List(
      Said(
        Kind.Returned,
        files = List(
          file("2.png", ids("2.png"), code("ByPicture")),
          file("3.png", ids("3.png"), why(taken)),
          file("moved/1.png", ids("1.png"), code("ByContent")))
      ),
      Said(Kind.Returned, files = List(file("4.png", ids("4.png"), code("ByContent"))))
    )
  }

  test("An account update records pauses across all of its External folders in one statement") {

    /**
     * Setup:
     *
     * An Admin who owns an External folder in each of two Libraries, and a third that an Admin has paused, and another Admin's
     * External folder. The suite's Admin demotes the first.
     *
     * Assertions:
     *
     * The account write records the pause of the first two, each in its own Library, by the Admin who demoted the owner, for the
     * owner as demoted, in one statement. The one that an Admin has paused gets no new entry, as it stays paused by them, and the
     * other Admin's has none.
     */
    val secondLibrary = addLibrary()
    switchContextRepo(testContext.repository)
    val owner = testContext.persistAdmin()
    val (first, paused) = (ownedBy(owner), ownedBy(owner, name = "Paused"))
    val second = ownedBy(owner, Some(secondLibrary))
    externalFolders.pause(paused.persistedId)
    val others = ownedBy(testContext.persistAdmin(), name = "Others")
    val before = saidOf(paused)

    val statements = testApp.txManager
      .withTransaction(StatementCall.during(demote(admin, owner)))
      .filter(call => call.isRun && call.sql.contains("external_history"))

    statements should have size 1
    val demoted = Said(Kind.Paused, admin.id, why(ExternalHistoryCause.OwnerDemoted(AccountSnapshot.of(owner))))
    (saidOf(first), asAdmin(secondLibrary)(saidOf(second)), saidOf(paused)) shouldBe
      (List(demoted), List(demoted), before)
    saidOf(others) shouldBe Nil
  }

  test("The Library history tells apart the pauses of an External folder whose owner is demoted and then deactivated") {

    /**
     * Setup:
     *
     * An Admin who owns an External folder is demoted to a User, and then their account is deactivated.
     *
     * Assertions:
     *
     * The second change replaces the reason of the pause, so each has its entry with its own reason. The sentences of the two in
     * the Library history differ, and each has the words of its reason.
     */
    val owner = testContext.persistAdmin()
    val theirs = ownedBy(owner)
    demote(admin, owner)
    testApp.service.user.deactivate(admin.persistedId, owner.persistedId)

    val was = AccountSnapshot.of(owner)
    saidOf(theirs) shouldBe List(
      Said(Kind.Paused, admin.id, why(ExternalHistoryCause.OwnerDemoted(was))),
      Said(Kind.Paused, admin.id, why(ExternalHistoryCause.OwnerDeactivated(was))))

    val pauses = testApp.service.libraryHistory.page(LibraryHistoryFilter(), limit = 100).entries.collect {
      case listed @ HistoryListed.OfExternalFolder(entry, _) if entry.externalFolderId == theirs.persistedId => (listed, entry)
    }
    val sentences = pauses.map((listed, _) => plain(HistoryWords.sentenceOf(listed, Map.empty).body))
    sentences.distinct should have size 2
    for (((_, entry), sentence) <- pauses.zip(sentences))
      sentence should include(plain(includes.html.external_history_reason(entry.reason.get, entry.kind).body))
  }

  test("A failed history write rolls back its change, and a rolled-back change leaves no history entry") {

    /**
     * Setup:
     *
     * For each writer, an External folder with three images, and a database that refuses what the change writes to the history:
     * its entry, or a file of its entry, written after it. The change is requested, and requested again once the refusal is
     * lifted.
     *
     * Assertions:
     *
     * Each change fails and is not made, and the history gains no row. Requested again, it is made and recorded once.
     */
    case class Writer(
        name: String,
        refused: ExternalFolder => () => Unit,
        change: ExternalFolder => Any,
        isMade: ExternalFolder => Boolean)
    def ofEntry(archive: ExternalFolder) = refuse("INSERT", "external_history", archive.persistedId, key = "external_folder_id")
    def ofFile(path: String)(archive: ExternalFolder) =
      refuse("INSERT", "external_history_file", assetAt(archive, path).persistedId)
    val writers = List(
      Writer("a pause", ofEntry, archive => externalFolders.pause(archive.persistedId), stored(_).isPaused),
      Writer(
        "an edit of the path",
        ofEntry,
        archive => editTo(archive, directory()),
        archive => stored(archive).path != archive.path),
      Writer(
        "a deletion",
        ofEntry,
        archive => externalFolders.remove(archive.persistedId),
        archive => externalFolders.statusIfAny(archive.persistedId).isEmpty),
      Writer(
        "the deactivation of the owner",
        ofEntry,
        archive => testApp.service.user.deactivate(admin.persistedId, archive.accountId),
        stored(_).isPaused),
      Writer(
        "a scan's removal",
        ofFile("1.png"),
        archive => {
          Files.deleteIfExists(Path.of(archive.path).resolve("1.png"))
          scanTwice(archive)
        },
        archive => testContext.externalMemory(archive).forall(_.relPath != "1.png")
      )
    )

    for (writer <- writers) withClue(s"${writer.name}: ") {
      val owner = testContext.persistAdmin()
      val archive = RequestContext.account.withValue(Some(owner))(withImages(directory(), numbered(1 to 3)))
      val before = everything
      val allow = writer.refused(archive)
      try {
        try writer.change(archive)
        catch { case _: Exception => () }
        (writer.isMade(archive), everything) shouldBe (false, before)
      } finally allow()
      writer.change(archive)
      writer.isMade(archive) shouldBe true
      entriesOf(archive) should have size 1
    }
  }

  test("An entry that exceeds the SQL parameter limit stores all its files in batches", SkipCi) {

    /**
     * Setup:
     *
     * An entry of 50,001 files, one more than a statement is given: PostgreSQL accepts at most 256 MB of JSON in one value, which
     * an External folder's million files would exceed.
     *
     * Assertions:
     *
     * The files are written by two statements, and every one of them is stored.
     */
    val entry = entryOf(ExternalHistoryKind.PurgedNow)
    val files = (1 to 50_001).map(n => ExternalHistoryFile(Some(BaseDao.genId), entry.persistedId, f"photo-$n%06d.png"))

    val statements = testApp.txManager.withTransaction {
      history.add(entry)
      StatementCall.during(history.addFiles(files)).count(_.isRun)
    }

    statements shouldBe 2
    testApp.txManager.asReadOnly {
      query("SELECT COUNT(*) AS n FROM external_history_file WHERE entry_id = ?", entry.persistedId).head("n").toString
    } shouldBe "50001"
  }

  test("Pruning removes old entries and their files with one statement per Library") {

    /**
     * Setup:
     *
     * Entries of External folders deleted long ago, each with two files whose assets are gone: 10, 89, 91 and 400 days old in the
     * suite's Library, and 400 days old in another. The history is pruned with the Setting at 0, then at its default of 90 days,
     * whose statements are counted (`StatementCall`), then at 30 days.
     *
     * Assertions:
     *
     * At 0 nothing is pruned. At 90 days the entries older than that go with their files, in both Libraries, and an INFO line for
     * each Library says how many; the younger ones stay with their files. That prune runs one statement on the history for each
     * Library, however many entries it deletes. At 30 days the 89-day-old entry goes too: a change of the Setting applies to the
     * entries written before it.
     */
    val other = addLibrary()
    switchContextRepo(testContext.repository)
    val ours = List(10, 89, 91, 400).map(days => days -> aged(days)).toMap
    val theirs = aged(400, Some(other))
    def kept: Map[String, Option[Int]] =
      ours.map((days, entry) => s"$days days" -> keptWith(entry)) + ("theirs" -> keptWith(theirs))

    withSetting(Settings.EXTERNAL_FOLDER_HISTORY_DAYS, "0")(externalFolders.pruneHistory())
    kept.values.toSet shouldBe Set(Some(2))

    val (statements, lines) = LoggedLine.capturing {
      logged => (testApp.txManager.withTransaction(StatementCall.during(externalFolders.pruneHistory())), logged())
    }
    statements.count(call => call.isRun && call.sql.contains("external_history")) shouldBe
      testApp.service.repository.getAll.size
    kept shouldBe Map("10 days" -> Some(2), "89 days" -> Some(2), "91 days" -> None, "400 days" -> None, "theirs" -> None)
    (lines.filter(_.level == Level.INFO).map(_.message) should contain).allOf(
      s"Pruned 2 entries of the External folder history older than 90 days. Repo: ${testContext.repository.name}",
      s"Pruned 1 entry of the External folder history older than 90 days. Repo: ${other.name}"
    )

    withSetting(Settings.EXTERNAL_FOLDER_HISTORY_DAYS, "30")(externalFolders.pruneHistory())
    kept shouldBe Map("10 days" -> Some(2), "89 days" -> None, "91 days" -> None, "400 days" -> None, "theirs" -> None)
  }

  test("Pruning keeps old entries while any of their assets are recoverable") {

    /**
     * Setup:
     *
     * For each way that an entry holds Recoverable assets, and each way that they stop being recoverable, an External folder with
     * three images and a 100-day-old entry, with the Setting at its default of 90 days. The entry is an Admin's removal, which
     * lists the files of an asset that a scan has removed and of a live one, or a deletion of the External folder, deleted since,
     * which lists no files. Beside it is an equally old entry of a pause. The history is pruned; then the file comes back or the
     * asset is purged now, or the External folder is restored or purged now, and the history is pruned again.
     *
     * Assertions:
     *
     * The first prune keeps the entry and its files, though older than the Setting, and deletes the pause's, which holds no
     * asset. Once none of the kept entry's assets is a Recoverable asset any more, the next prune deletes it and its files.
     */
    case class Holder(name: String, isDeleted: Boolean, release: (Path, ExternalFolder, String, Array[Byte]) => Any)
    val holders = List(
      Holder(
        "a removal's, whose file comes back",
        isDeleted = false,
        (dir, archive, _, content) => {
          written(dir, "1.png", content)
          scanTwice(archive)
        }),
      Holder(
        "a removal's, whose asset is purged now",
        isDeleted = false,
        (_, archive, gone, _) => confirmedPurge(PurgeNowTarget.Assets(archive.persistedId, Set(gone)))),
      Holder(
        "a deletion's, whose External folder is restored",
        isDeleted = true,
        (_, archive, _, _) => {
          externalFolders.restore(archive.persistedId)
          settle(archive)
        }),
      Holder(
        "a deletion's, whose External folder is purged now",
        isDeleted = true,
        (_, archive, _, _) => confirmedPurge(PurgeNowTarget.Deleted(archive.persistedId)))
    )

    for (holder <- holders) withClue(s"${holder.name}: ") {
      val dir = directory()
      val archive = withImages(dir, numbered(1 to 3))
      val content = Files.readAllBytes(dir.resolve("1.png"))
      val (gone, live) = (assetAt(archive, "1.png").persistedId, assetAt(archive, "2.png").persistedId)
      def ofArchive(kind: ExternalHistoryKind) =
        entryOf(kind).copy(externalFolderId = archive.persistedId, actor = Some(AccountSnapshot.of(admin)))

      val entry =
        if (holder.isDeleted) {
          externalFolders.remove(archive.persistedId) shouldBe 3
          aged(100, entry = ofArchive(Kind.Deleted).copy(assets = Some(3)), files = Nil)
        } else {
          Files.delete(dir.resolve("1.png"))
          scanTwice(archive)
          aged(100, entry = ofArchive(Kind.RemovedGone), files = Seq("1.png" -> Some(gone), "2.png" -> Some(live)))
        }
      val pause = aged(100, entry = ofArchive(Kind.Paused), files = Nil)
      recoverable should contain(gone)

      externalFolders.pruneHistory()
      (keptWith(entry), keptWith(pause)) shouldBe (Some(if (holder.isDeleted) 0 else 2), None)

      holder.release(dir, archive, gone, content)
      recoverable should not contain gone
      externalFolders.pruneHistory()
      keptWith(entry) shouldBe None
    }
    afterThePurgeQueue()
  }

  test("A pruning failure is logged and leaves pruning in other Libraries unaffected") {

    /**
     * Setup:
     *
     * An entry 400 days old in the suite's Library, and one in another Library, whose delete the database refuses. The history is
     * pruned, and pruned again once the refusal is lifted.
     *
     * Assertions:
     *
     * The prune does not throw. The other Library's entry stays, and an ERROR names that Library; the suite's Library's entry is
     * pruned all the same. The next prune takes the other Library's.
     */
    val other = addLibrary()
    switchContextRepo(testContext.repository)
    val ours = aged(400)
    val theirs = aged(400, Some(other))

    val allow = refuse("DELETE", "external_history", theirs.persistedId)
    val lines =
      try LoggedLine.during(externalFolders.pruneHistory())
      finally allow()

    lines.filter(line => line.level == Level.ERROR && line.message.contains("External folder history")).map(_.message) shouldBe
      List(s"Pruning the External folder history failed. Repo: ${other.name}")
    (keptWith(ours), keptWith(theirs)) shouldBe (None, Some(2))

    externalFolders.pruneHistory()
    keptWith(theirs) shouldBe None
  }
}
