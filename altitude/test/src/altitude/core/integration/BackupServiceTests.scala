package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import ch.qos.logback.classic.Level
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.sql.DriverManager
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.BackupFormat
import altitude.core.models.BackupOutcome
import altitude.core.models.BackupRun
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.MimedPreviewData
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupMarker
import altitude.core.service.backup.BackupRetention
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.BackupWriter
import altitude.core.service.backup.DatabaseCopy
import altitude.core.util.Sha256

/** The backups of the server, and what they hold of its database and its files */
@DoNotDiscover class BackupServiceTests(override val testApp: Altitude) extends ExternalDirectories {

  private val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE

  // A backup covers every Library, and the originals of the tests before are gone, so none of their assets may count as complete
  override def beforeEach(): Unit = {
    super.beforeEach()
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_pipeline_processed = FALSE WHERE is_pipeline_processed = TRUE")
      update("""UPDATE backup
              SET destination = NULL, marker_id = NULL, schedule_saved_at = NULL, is_restored = FALSE, last_started_at = NULL,
                  last_ended_at = NULL, last_outcome = NULL, last_error = NULL, last_missing_files = NULL""")
    }
  }

  test("The database copy holds every row of every table") {

    /**
     * Setup:
     *
     * An imported asset, and an account whose name holds a tab, a line break and a backslash. The database is copied once to a
     * stream that fails after its first thousand bytes, once while staging takes no file, and once in full.
     *
     * Assertions:
     *
     * The first copy fails with the stream's own error, and the second with another, so that no destination is blamed for a full
     * disk of the Data directory. The last holds as many rows of each table as the database does, whatever tables there are,
     * although every open snapshot is ended at each write to its stream: a slow destination holds none.
     *
     * Edge cases:
     *
     * No copy leaves a file in staging, where the snapshot goes first.
     */
    testContext.persistAsset(user = Some(admin))
    testApp.txManager.withTransaction {
      update("UPDATE account SET name = ? WHERE id = ?", "a\tb\nc\\d", admin.persistedId)
    }

    val full = new OutputStream {
      private var written = 0
      override def write(byte: Int): Unit = {
        written += 1
        if (written > 1000) throw new IOException("No space left")
      }
    }
    intercept[IOException](DatabaseCopy(testApp).write(full)).getMessage shouldBe "No space left"
    stagedFiles shouldBe empty

    val staging = testApp.service.staging.dir
    Files.delete(staging)
    Files.createFile(staging)
    try intercept[BackupException](DatabaseCopy(testApp).write(OutputStream.nullOutputStream))
    finally Files.delete(staging)

    val copy = new ByteArrayOutputStream() {
      override def write(bytes: Array[Byte], offset: Int, length: Int): Unit = {
        testApp.txManager.endSnapshots()
        super.write(bytes, offset, length)
      }
    }
    DatabaseCopy(testApp).write(copy)
    stagedFiles shouldBe empty

    val rows = testApp.txManager.asReadOnly(rowCounts)
    (rows.keySet should contain).allOf("account", "asset", "search_document")
    copiedRowCounts(copy.toByteArray) shouldBe rows
  }

  test("A second Incremental backup writes only the files that are new or changed") {

    /**
     * Setup:
     *
     * Two imported assets and an Incremental backup. Then the Preview of one of them is replaced and a third asset is imported.
     * The destination also gets what failed runs leave, and files of someone else's. Two more Backups follow: an Incremental and
     * an Archive.
     *
     * Assertions:
     *
     * Each Backup lists every file of the Library with its bytes as they were when it was made, so the first still has the former
     * Preview. The second leaves the shared files of the first as they were, and adds those of the new and changed files alone.
     * What the failed runs left is gone, and the other files stay.
     *
     * Edge cases:
     *
     * A temporary file of the store is in no Backup. The three Backups have names of their own, though made within a second or
     * two. A Library's directory that is a symbolic link is backed up as any other, and as its files are the same, none is
     * written.
     */
    val destination = directory("backups")
    val shared = destination.resolve(Backup.SHARED)
    val store = Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES)
    val assets = List.fill(2)(imported())

    val before = filesOf(store)
    val first = backedUp(destination, BackupFormat.Incremental, assets)
    first shouldBe before
    val sharedBefore = contentsOf(shared)

    testApp.service.fileStore.addPreview(MimedPreviewData(assetId = assets.head.persistedId, data = "new".getBytes))
    val third = imported()
    written(store, s"${testContext.repository.persistedId}/preview/ab/.abc.webp.tmp", "unfinished".getBytes)
    val leftovers =
      List("altitude-20200101T000000Z/files.gz", "altitude-20200102T000000Z.zip.partial", "files/next.partial")
    val foreign = List("altitude-photos/files.gz", "altitude.zip.partial", "files.partial")
    (leftovers ::: foreign).foreach(written(destination, _, "left".getBytes))

    val after = filesOf(store).filterNot(_._1.endsWith(".tmp"))
    backedUp(destination, BackupFormat.Incremental, third :: assets) shouldBe after
    val sharedAfter = contentsOf(shared)
    leftovers.filter(name => Files.exists(destination.resolve(name))) shouldBe empty
    Files.exists(destination.resolve("altitude-20200101T000000Z")) shouldBe false
    foreign.filterNot(name => Files.exists(destination.resolve(name))) shouldBe empty
    def files(contents: Map[String, (FileTime, Option[(Long, String)])]) = contents.filter(_._2._2.isDefined)
    files(sharedBefore).toSet.diff(files(sharedAfter).toSet) shouldBe empty
    files(sharedAfter -- sharedBefore.keySet).values.flatMap(_._2).map(_._2).toSet shouldBe
      after.values.toSet.diff(before.values.toSet)

    backedUp(destination, BackupFormat.Archive, third :: assets) shouldBe after

    val backups = Backup.allIn(destination)
    backups.map(_.format) shouldBe List(BackupFormat.Archive, BackupFormat.Incremental, BackupFormat.Incremental)
    contentOf(backups.last) shouldBe before

    val library = store.resolve(testContext.repository.persistedId)
    val moved = Files.move(library, directory("elsewhere").resolve("library"))
    symbolicLink(library, moved)
    try {
      backedUp(destination, BackupFormat.Incremental, third :: assets) shouldBe after
      contentsOf(shared) shouldBe sharedAfter
    } finally Files.delete(library)
  }

  test("Only the latest Backups are kept, with the shared files that they list") {

    /**
     * Setup:
     *
     * An Archive backup and three Incremental ones of the same two assets, where the Preview of one asset is replaced before the
     * second and before the third Incremental backup. The destination also holds a shared file that a failed run copied, and
     * someone else's files, some with names close to a Backup's or a shared file's. A symbolic link stands for a directory of
     * shared files, and another is in the first Incremental backup.
     *
     * Assertions:
     *
     * With two to keep, the Archive backup and the first Incremental one go, with the first Preview and the file of the failed
     * run. The other two still hold every file that they list, including those that a deleted Backup listed too. Everything else
     * stays, and so does what the links lead to.
     *
     * Edge cases:
     *
     * Nothing goes while the file list of a Backup to keep cannot be read, nor once a stop is asked for, and the next run then
     * deletes what is due. A Backup from before the clock was set back, whose name is in the future, is still the older one: the
     * next Backup is the latest by name, and stays, and has the time that it was made at.
     */
    val destination = directory("backups")
    val shared = destination.resolve(Backup.SHARED)
    val assets = List.fill(2)(imported())
    def replacePreview(data: String): Unit =
      testApp.service.fileStore.addPreview(MimedPreviewData(assetId = assets.head.persistedId, data = data.getBytes))
    def retain(keep: Int, made: Backup, isStopped: Boolean = false): Unit =
      BackupRetention.run(destination, made, keep, () => isStopped)

    backedUp(destination, BackupFormat.Archive, assets)
    val first = backedUp(destination, BackupFormat.Incremental, assets)
    replacePreview("second")
    val second = backedUp(destination, BackupFormat.Incremental, assets)
    replacePreview("third")
    val third = backedUp(destination, BackupFormat.Incremental, assets)
    val backups = Backup.allIn(destination)
    val List(made, kept, _, _) = backups: @unchecked

    val unlisted = "ab" + "0" * 62
    written(shared, s"ab/$unlisted", "copied by a failed run".getBytes)
    val foreign = List(
      "altitude-photos/backup.json",
      "altitude-20200101T000000Z.zip.old",
      "files/notes.txt",
      s"files/$unlisted",
      s"files/ab/$unlisted.jpg",
      s"files/cd/$unlisted",
      s"files/photos/$unlisted"
    )
    foreign.foreach(written(destination, _, "someone else's".getBytes))
    val elsewhere = directory("elsewhere")
    val linkedShared = Iterator.from(0).map(n => f"$n%02x").find(xx => Files.notExists(shared.resolve(xx))).get
    written(elsewhere, linkedShared + "0" * 62, "behind a link".getBytes)
    symbolicLink(shared.resolve(linkedShared), elsewhere)
    symbolicLink(backups(2).path.resolve("link"), elsewhere)
    val linkedBefore = contentsOf(elsewhere)

    val before = contentsOf(destination)
    val fileList = kept.path.resolve(Backup.FILE_LIST)
    val listed = Files.readAllBytes(fileList)
    Files.write(fileList, listed.dropRight(listed.length / 2))
    retain(keep = 2, made)
    Files.write(fileList, listed)
    retain(keep = 2, made, isStopped = true)
    contentsOf(destination).keySet shouldBe before.keySet

    retain(keep = 2, made)
    Backup.allIn(destination) shouldBe List(made, kept)
    contentOf(made) shouldBe third
    contentOf(kept) shouldBe second
    val onlyFirst = first.values.toSet -- second.values -- third.values
    onlyFirst should have size 1
    before.keySet -- contentsOf(destination).keySet shouldBe
      before.keySet.filter(path => backups.drop(2).exists(old => path.split("/").head == old.name)) ++
      (onlyFirst + unlisted).map(sha256 => s"files/${sha256.take(2)}/$sha256")
    contentsOf(elsewhere) shouldBe linkedBefore

    val future = "altitude-20990101T000000Z"
    Files.move(made.path, destination.resolve(future))
    backedUp(destination, BackupFormat.Incremental, assets) shouldBe third
    val latest = Backup.allIn(destination).head
    latest.name should be > future
    Backup.read(latest.path)(_.manifest.createdAt) should be <= Instant.now()
    retain(keep = 1, latest)
    Backup.allIn(destination) shouldBe List(latest)
    contentOf(latest) shouldBe third
  }

  test("A backup reports a failure or a missing original, and a failed one deletes nothing") {

    /**
     * Setup:
     *
     * Two assets with their originals, and three with none: one marked for purging, one whose import is unfinished and one in an
     * External folder. Backups run into one destination: two with nothing amiss, then, with one Backup to keep, with an error
     * that nobody expected once the database is copied, with the marker file gone, and with the original of one asset gone.
     *
     * Assertions:
     *
     * Each run leaves its outcome in the database and in memory. The failures give a reason and delete no complete Backup: the
     * first leaves nothing of its unfinished one, but for the shared files, and with no marker nothing in the destination is
     * touched. The run that misses an original makes a Backup, counts that asset alone, and names it in the log. Attention is
     * needed after a failure and after a missing original, also while the next run is under way, and no longer after a run with
     * nothing amiss. No run counts as stalled while it goes on.
     *
     * Each run is one Background task of the server, with no label. It starts with no total, and ends as finished or failed as
     * the run did. A finished one counts every file that its Backup lists.
     *
     * Edge cases:
     *
     * No backup starts before there is a destination. A directory whose marker names another server is refused as one, and keeps
     * its marker.
     */
    val destination = directory("backups")
    val stored = List.fill(2)(imported())
    val List(purged, unfinished) =
      List.fill(2)(testContext.insertAsset(testContext.makeAsset(user = Some(admin))).persistedId): @unchecked
    testApp.txManager.withTransaction {
      update("UPDATE asset SET is_recycled = TRUE, is_purged = TRUE WHERE id = ?", purged)
      update("UPDATE asset SET is_pipeline_processed = FALSE WHERE id = ?", unfinished)
    }
    val photos = directory("photos")
    image(photos, "beach.png")
    testContext.importExternal(external(photos), "beach.png").map(_.isLeft) shouldBe List(true)

    val reports = reportsOf(TaskPhase.BackingUp, TaskScope.Server)
    var whileUnderWay = () => ()
    val backups = new BackupService(testApp) {
      override protected def onProgress(done: Int, total: Int): Unit = {
        super.onProgress(done, total)
        status.isStalled shouldBe false
        whileUnderWay()
      }
    }
    def run(): BackupRun = {
      completed(backups.start())
      val ended = lastRun
      backups.status.underWay shouldBe None
      backups.status.lastEnded.map(run => (run.outcome, run.error, run.missingFiles)) shouldBe
        Some((ended.outcome, ended.error, ended.missingFiles))
      ended
    }
    def save(keepCount: Int): Unit = backups.save(destination, BackupFormat.Incremental, NO_SCHEDULE, keepCount)

    backups.start() shouldBe BackupService.Start.NoDestination
    save(keepCount = 2)
    for (_ <- 1 to 2) run().missingFiles shouldBe Some(0)
    backups.status.needsAttention shouldBe false
    val made = Backup.allIn(destination)
    made should have size 2
    val files = Backup.read(made.head.path)(_.manifest.files)
    val finished = reports().last
    (finished.done, finished.total) shouldBe (files, Some(files))
    save(keepCount = 1)

    whileUnderWay = () => throw new StackOverflowError()
    val unexpected = run()
    unexpected.outcome shouldBe Some(BackupOutcome.Failed)
    unexpected.error.value should not be empty
    Backup.allIn(destination) shouldBe made
    destination.toFile.list().count(_.startsWith("altitude-2")) shouldBe 2
    backups.status.needsAttention shouldBe true

    whileUnderWay = () => ()
    Files.delete(destination.resolve(BackupMarker.FILE))
    val before = contentsOf(destination)
    val unmarked = run()
    unmarked.outcome shouldBe Some(BackupOutcome.Failed)
    unmarked.error.value should not be unexpected.error.value
    contentsOf(destination) shouldBe before
    save(keepCount = 1)

    whileUnderWay = () => backups.status.needsAttention shouldBe true
    val original = testApp.service.fileStore.assetFile(stored.head.persistedId)
    val bytes = Files.readAllBytes(original)
    Files.delete(original)
    val warnings = LoggedLine
      .during {
        val missed = run()
        (missed.outcome, missed.missingFiles) shouldBe (Some(BackupOutcome.Succeeded), Some(1))
      }
      .filter(_.level == Level.WARN)
      .map(_.message)
    stored.map(asset => warnings.exists(_.contains(asset.persistedId))) shouldBe List(true, false)
    Backup.allIn(destination) should have size 1
    backups.status.needsAttention shouldBe true

    Files.write(original, bytes)
    run().missingFiles shouldBe Some(0)
    backups.status.needsAttention shouldBe false

    val (starts, others) = reports().partition(_.seq == 1)
    starts.map(report => (report.label, report.total, report.state)).distinct shouldBe List((None, None, TaskState.Running))
    val ends = others.filter(_.state != TaskState.Running)
    ends.map(_.id) shouldBe starts.map(_.id)
    ends.map(_.state) shouldBe
      List(TaskState.Finished, TaskState.Finished, TaskState.Failed, TaskState.Failed, TaskState.Finished, TaskState.Finished)

    val another = directory("another")
    BackupMarker.write(another, "another server")
    val marker = Files.readString(another.resolve(BackupMarker.FILE))
    intercept[BackupException](backups.save(another, BackupFormat.Incremental, NO_SCHEDULE, keepCount = 1))
    Files.readString(another.resolve(BackupMarker.FILE)) shouldBe marker
    testApp.txManager.asReadOnly(testApp.DAO.backup.get).destination shouldBe Some(destination.toString)
  }

  test("A photo that is lost or damaged on the disk stays in a Backup that has it") {

    /**
     * Setup:
     *
     * Four assets, and backups with one Backup to keep: an Incremental one of all the originals, two more once one original is
     * gone and another is cut short, then Archives. During one of the Archives a third original, a Preview and two directories
     * that are not the store's cannot be read, where the system can have that.
     *
     * Assertions:
     *
     * Each Incremental backup still holds the four photos whole, and lacks none, while its run counts the two that are missing on
     * the disk. An Archive lacks what is missing, so the last Incremental backup stays beyond the limit, until an Archive has
     * every original again. A file that cannot be read is named in the log and left out, and the backup goes on.
     *
     * Edge cases:
     *
     * A run fails and deletes nothing if a directory of the store cannot be listed, if no original is there, or if the whole
     * store is gone, as with a drive that is not connected. One with no store fails even if no original is expected, but a
     * Library that has no file yet is backed up.
     */
    val destination = directory("backups")
    val store = Path.of(testApp.dataPath, Const.DataStore.REPOSITORIES)
    val library = store.resolve(testContext.repository.persistedId)
    def relPathOf(file: Path): String = store.relativize(file).toString.replace('\\', '/')

    val backups = new BackupService(testApp)
    def save(format: BackupFormat): Unit = backups.save(destination, format, NO_SCHEDULE, keepCount = 1)
    def run(): BackupRun = {
      completed(backups.start())
      lastRun
    }
    def failsAndDeletesNothing(): Unit = {
      val before = Backup.allIn(destination)
      run().outcome shouldBe Some(BackupOutcome.Failed)
      Backup.allIn(destination) shouldBe before
    }
    def lackedBy(backup: Backup): Int = Backup.read(backup.path)(_.manifest.lackedOriginals)

    save(BackupFormat.Incremental)
    Files.exists(store) shouldBe false
    failsAndDeletesNothing()
    val context = RequestContext.repository.value
    testApp.service.repository.addRepository(s"New ${BaseDao.genId}", Const.StorageEngineName.FS): Unit
    RequestContext.repository.value = context
    run().missingFiles shouldBe Some(0)

    val originals = List.fill(4)(testApp.service.fileStore.assetFile(imported().persistedId))
    val List(lost, cut, unreadable, sound) = originals: @unchecked
    val bytes = originals.map(Files.readAllBytes)
    run().missingFiles shouldBe Some(0)
    val whole = filesOf(store)

    Files.delete(lost)
    Files.write(cut, bytes(1).take(10))
    for (_ <- 1 to 2) {
      run().missingFiles shouldBe Some(2)
      val List(only) = Backup.allIn(destination): @unchecked
      contentOf(only) shouldBe whole
      lackedBy(only) shouldBe 0
    }
    val incremental = Backup.allIn(destination).head

    save(BackupFormat.Archive)
    run().missingFiles shouldBe Some(2)
    val List(archive, spared) = Backup.allIn(destination): @unchecked
    spared shouldBe incremental
    lackedBy(archive) shouldBe 2
    contentOf(archive) shouldBe filesOf(store)

    if (unreadableFiles) {
      val foreign = List(store, library).map(dir => Files.createDirectory(dir.resolve("lost+found")))
      val preview = library.resolve(relPathOf(sound).replaceFirst(".*/files/", "preview/") + ".webp")
      Files.isRegularFile(preview) shouldBe true
      withPermissions("---------", (unreadable :: preview :: foreign)*) {
        val warnings = LoggedLine.during(run().missingFiles shouldBe Some(3)).filter(_.level == Level.WARN).map(_.message)
        List(unreadable, preview).filterNot(file => warnings.exists(_.contains(file.toString))) shouldBe empty
      }
      val List(partial, spared) = Backup.allIn(destination): @unchecked
      spared shouldBe incremental
      lackedBy(partial) shouldBe 3
      contentOf(partial) shouldBe filesOf(store) -- List(unreadable, preview).map(relPathOf)
      withPermissions("---------", sound.getParent)(failsAndDeletesNothing())
    }

    val elsewhere = directory("elsewhere")
    for (gone <- List(library.resolve(Const.DataStore.FILES), store)) {
      val moved = Files.move(gone, elsewhere.resolve("moved"))
      failsAndDeletesNothing()
      Files.move(moved, gone)
    }

    originals.zip(bytes).foreach(Files.write(_, _))
    run().missingFiles shouldBe Some(0)
    Backup.allIn(destination).map(_.format) shouldBe List(BackupFormat.Archive)
  }

  test("A backup cut off by a stop or a crash is recorded as failed") {

    /**
     * Setup:
     *
     * A backup that hangs once the database is copied, as with a drive that does not answer, and a stop of the service that waits
     * for it for a fraction of a second. It goes on after the stop. Then services over the same database, as further starts have:
     * one after a run that never ended, and one after a Server restore.
     *
     * Assertions:
     *
     * While the backup runs no other starts. The stop does not wait for it to end, and leaves it failed. No backup starts after
     * the stop, and the one that goes on makes no Backup, changes nothing of the outcome and lets the purge queue go. The next
     * start marks the run that never ended as failed, and attention is needed until a backup succeeds, which clears away what was
     * left. After a Server restore it is needed until the schedule is saved, whatever the last run was, and no backup starts
     * before. The restored server cannot save the original server's directory, only another.
     *
     * Edge cases:
     *
     * A run that has neither read nor written for the time limit counts as stalled, and needs attention, until it ends.
     */
    val destination = directory("backups")
    imported()
    val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val hanging = new BackupService(testApp, stopLimit = 200.millis, stallLimit = 200.millis) {
      override protected def onProgress(done: Int, total: Int): Unit = {
        super.onProgress(done, total)
        reached.countDown()
        release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
      }
    }
    def save(backups: BackupService): Unit = backups.save(destination, BackupFormat.Incremental, NO_SCHEDULE, keepCount = 7)
    save(hanging)

    val stopped =
      try {
        val ended = started(hanging.start())
        reached.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
        hanging.start() shouldBe BackupService.Start.UnderWay
        hanging.status.underWay.value.total should be > 0
        Eventually.eventually(Eventually.timeout(THREAD_WAIT_SECONDS.seconds))(hanging.status.isStalled shouldBe true)
        hanging.status.needsAttention shouldBe true

        hanging.stop()
        ended.isCompleted shouldBe false
        val stopped = lastRun
        stopped.outcome shouldBe Some(BackupOutcome.Failed)
        hanging.start() shouldBe BackupService.Start.Stopping

        release.countDown()
        Await.result(ended, THREAD_WAIT_SECONDS.seconds)
        stopped
      } finally release.countDown()
    hanging.status.isStalled shouldBe false
    lastRun shouldBe stopped
    Backup.allIn(destination) shouldBe empty
    testApp.service.purgePipeline.holding("free") shouldBe "free"

    testApp.txManager.withTransaction(testApp.DAO.backup.startRun())
    val restarted = new BackupService(testApp)
    restarted.startup()
    lastRun.outcome shouldBe Some(BackupOutcome.Failed)
    restarted.status.needsAttention shouldBe true
    completed(restarted.start())
    lastRun.outcome shouldBe Some(BackupOutcome.Succeeded)
    restarted.status.needsAttention shouldBe false
    destination.toFile.list().count(_.startsWith("altitude-2")) shouldBe 1

    testApp.txManager.withTransaction(update("UPDATE backup SET is_restored = ?", true))
    val restored = new BackupService(testApp)
    restored.startup()
    restored.status.needsAttention shouldBe true
    restored.start() shouldBe BackupService.Start.Restored
    intercept[BackupException](save(restored))
    restored.status.needsAttention shouldBe true
    restored.save(directory("another"), BackupFormat.Incremental, NO_SCHEDULE, keepCount = 7)
    restored.status.needsAttention shouldBe false
    completed(restored.start())
    lastRun.outcome shouldBe Some(BackupOutcome.Succeeded)
  }

  /** An asset with its original and Preview, and the size that an import stores, where a fixture's is made up */
  private def imported(): Asset = {
    val staged = testApp.service.staging.stage(IntegrationTestUtil.generateRandomImagBytesBgr(150))
    testApp.service.library.addAsset(testApp.service.library.fileToAsset("beach.png", staged))
  }

  private val NO_SCHEDULE = BackupSchedule(BackupScheduleKind.Off, DayOfWeek.SUNDAY, LocalTime.of(3, 0))

  /** The last run, as the database has it */
  private def lastRun: BackupRun = testApp.txManager.asReadOnly(testApp.DAO.backup.get).lastRun.value

  private def started(start: BackupService.Start): Future[Unit] = start match {
    case BackupService.Start.Started(ended) => ended
    case refused => fail(s"The backup did not start: $refused")
  }

  private def completed(start: BackupService.Start): Unit = Await.result(started(start), THREAD_WAIT_SECONDS.seconds)

  /** The SHA-256 of each file under the directory, by its path joined with "/" */
  private def filesOf(dir: Path): Map[String, String] =
    contentsOf(dir).collect { case (path, (_, Some((_, sha256)))) => path -> sha256 }

  /** Makes a Backup that finds every original of `assets`, and answers what it holds of the Libraries' files */
  private def backedUp(destination: Path, format: BackupFormat, assets: List[Asset]): Map[String, String] = {
    val originals = Map(
      testContext.repository.persistedId -> mutable.Map.from(assets.map(asset => asset.persistedId -> asset.sizeBytes)))
    val written = new BackupWriter(testApp, destination).write(format, originals, (_, _) => ())
    (written.missingFiles, written.manifest.lackedOriginals) shouldBe (0, 0)
    contentOf(written.backup)
  }

  /** The SHA-256 of the bytes that a Backup holds of each of the Libraries' files, which is also the one that it lists */
  private def contentOf(backup: Backup): Map[String, String] = Backup.read(backup.path) {
    contents =>
      contents.manifest.databaseSha256 shouldBe Sha256.hex(contents.database)
      contents.manifest.fileListSha256 shouldBe Sha256.hex(contents.fileList)
      contents.files {
        _.map {
          file =>
            Sha256.hex(contents.at(file)) shouldBe file.sha256
            file.path -> file.sha256
        }.toMap
      }
  }

  private def stagedFiles: Array[String] = testApp.service.staging.dir.toFile.list()

  /** The rows of each table that has any, on the thread's connection */
  private def rowCounts: Map[String, Long] = {
    val tables =
      if (isSqlite) "SELECT name AS name FROM sqlite_master WHERE type = 'table'"
      else
        "SELECT table_name AS name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'"
    // A parent table answers for the tables that inherit it too
    val only = if (isSqlite) "" else "ONLY"
    query(tables)
      .map(_("name").toString)
      .map(table => table -> query(s"SELECT count(*) AS n FROM $only $table").head("n").toString.toLong)
      .filter(_._2 > 0)
      .toMap
  }

  /** [[rowCounts]] of a database copy */
  private def copiedRowCounts(copy: Array[Byte]): Map[String, Long] = {
    val zip = new ZipInputStream(new ByteArrayInputStream(copy))
    val entries = Iterator.continually(zip.getNextEntry).takeWhile(_ != null).map(_.getName -> zip.readAllBytes()).toMap

    if (isSqlite) {
      val file = Files.write(directory("copy").resolve(DatabaseCopy.SQLITE_FILE), entries(DatabaseCopy.SQLITE_FILE))
      val conn = DriverManager.getConnection(s"jdbc:sqlite:$file")
      try RequestContext.conn.withValue(Some(conn))(rowCounts)
      finally conn.close()
    } else
      entries
        .filter(_._1.endsWith(DatabaseCopy.TABLE_SUFFIX))
        // A row is a line, after the line that names the columns
        .map((name, data) => name.stripSuffix(DatabaseCopy.TABLE_SUFFIX) -> (data.count(_ == '\n') - 1L))
        .filter(_._2 > 0)
  }
}
