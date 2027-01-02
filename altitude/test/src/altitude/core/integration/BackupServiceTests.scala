package altitude.core.integration

import altitude.test.IntegrationTestUtil
import altitude.test.LoggedLine
import altitude.test.TestRawFiles
import ch.qos.logback.classic.Level
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.*
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*

import scala.collection.mutable
import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.BackupException
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.BackupFormat
import altitude.core.models.BackupOutcome
import altitude.core.models.BackupRun
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.Storage
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupMarker
import altitude.core.service.backup.BackupRetention
import altitude.core.service.backup.BackupService
import altitude.core.service.backup.BackupService.Attention
import altitude.core.service.backup.BackupWriter
import altitude.core.service.backup.DatabaseCopy
import altitude.core.service.backup.ServerRestore
import altitude.core.util.Util

/** The backups of the server, and what they hold of its database and its files */
@DoNotDiscover class BackupServiceTests(override val testApp: Altitude) extends ServerBackups {

  test("The database copy holds every row of every table") {

    /**
     * Setup:
     *
     * An imported asset, and an account whose name holds a tab, a line break and a backslash. The database is copied with a JSON
     * copy: once to a stream that fails after its first thousand bytes, once until a stop among the rows of the JSON copy, once
     * while staging takes no file, and once in full.
     *
     * Assertions:
     *
     * The first copy fails with the stream's own error, and the second with that of the stop. The third fails with another, so
     * that no destination is blamed for a full disk of the Data directory. The last holds as many rows of each table as the
     * database does, whatever tables there are, although every open snapshot is ended at each write to its stream: a slow
     * destination holds none.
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
    intercept[IOException](
      DatabaseCopy(testApp).staged(includesJsonCopy = true)(_.writeDatabase(full))).getMessage shouldBe "No space left"
    stagedFiles shouldBe empty

    // Asked before each table of PostgreSQL's own copy and before each row of the JSON copy
    val questions = Iterator.from(1)
    def stopAmongRows(): Unit = if (questions.next() == 50) throw new IOException("Stopped")
    intercept[IOException](
      DatabaseCopy(testApp).staged(includesJsonCopy = true, () => stopAmongRows())(_ => ())).getMessage shouldBe
      "Stopped"
    stagedFiles shouldBe empty

    val staging = testApp.service.staging.dir
    Files.delete(staging)
    Files.createFile(staging)
    try intercept[BackupException](DatabaseCopy(testApp).staged(includesJsonCopy = true)(_ => ()))
    finally Files.delete(staging)

    val copy = new ByteArrayOutputStream() {
      override def write(bytes: Array[Byte], offset: Int, length: Int): Unit = {
        testApp.txManager.endSnapshots()
        super.write(bytes, offset, length)
      }
    }
    DatabaseCopy(testApp).staged(includesJsonCopy = true)(_.writeDatabase(copy))
    stagedFiles shouldBe empty

    val rows = testApp.txManager.asReadOnly(rowCounts)
    (rows.keySet should contain).allOf("account", "asset", "search_document")
    copiedRowCounts(copy.toByteArray) shouldBe rows
  }

  // On Windows a directory with files in it cannot be moved to another drive, as from the checkout to the temporary directory
  test("A second Incremental backup writes only the files that are new or changed", Flaky) {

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
     * What the failed runs left is gone, and the other files stay. A new server that the first is restored into has the former
     * Preview too.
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

    testApp.service.fileStore.addImage(assets.head.persistedId, AssetImage.Preview(""), "new".getBytes)
    val third = imported()
    written(store, s"${testContext.repository.persistedId}/preview/ab/abc.webp.tmp", "unfinished".getBytes)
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
    withNewServer {
      server =>
        ServerRestore(server, backups.last.path).run()
        filesOf(storeOf(server)) shouldBe before
    }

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
      testApp.service.fileStore.addImage(assets.head.persistedId, AssetImage.Preview(""), data.getBytes)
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
        status.attention should not be Some(Attention.Stalled)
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
    def save(keepCount: Int): Unit = backups.save(entered(destination, keepCount = keepCount))

    backups.start() shouldBe BackupService.Start.NoDestination
    save(keepCount = 2)
    for (_ <- 1 to 2) run().missingFiles shouldBe Some(0)
    backups.status.attention shouldBe None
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
    backups.status.attention shouldBe Some(Attention.Failed)

    whileUnderWay = () => ()
    Files.delete(destination.resolve(BackupMarker.FILE))
    val before = contentsOf(destination)
    val unmarked = run()
    unmarked.outcome shouldBe Some(BackupOutcome.Failed)
    unmarked.error.value should not be unexpected.error.value
    contentsOf(destination) shouldBe before
    save(keepCount = 1)

    whileUnderWay = () => backups.status.attention shouldBe Some(Attention.Failed)
    val original = testContext.storedFile(stored.head)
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
    backups.status.attention shouldBe Some(Attention.MissedOriginals)

    whileUnderWay = () => backups.status.attention shouldBe Some(Attention.MissedOriginals)
    Files.write(original, bytes)
    run().missingFiles shouldBe Some(0)
    backups.status.attention shouldBe None

    val (starts, others) = reports().partition(_.seq == 1)
    starts.map(report => (report.label, report.total, report.state)).distinct shouldBe List((None, None, TaskState.Running))
    val ends = others.filter(_.state != TaskState.Running)
    ends.map(_.id) shouldBe starts.map(_.id)
    ends.map(_.state) shouldBe
      List(TaskState.Finished, TaskState.Finished, TaskState.Failed, TaskState.Failed, TaskState.Finished, TaskState.Finished)

    val another = directory("another")
    BackupMarker.write(another, "another server")
    val marker = Files.readString(another.resolve(BackupMarker.FILE))
    refusal(backups.save(entered(another))).keySet shouldBe Set(FieldConst.Backup.DESTINATION)
    Files.readString(another.resolve(BackupMarker.FILE)) shouldBe marker
    testApp.txManager.asReadOnly(testApp.DAO.backup.get).destination shouldBe Some(destination.toString)
  }

  // On Windows a directory with files in it cannot be moved to another drive, as from the checkout to the temporary directory
  test("A photo that is lost or damaged on the disk stays in a Backup that has it", Flaky) {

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
    def save(format: BackupFormat): Unit = backups.save(entered(destination, format, keepCount = 1))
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
    testApp.service.repository.addRepository(s"New ${BaseDao.genId}", Storage.ThisServer): Unit
    RequestContext.repository.value = context
    run().missingFiles shouldBe Some(0)

    val assets = List.fill(4)(imported())
    val originals = assets.map(testContext.storedFile)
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
      val preview = testContext.storedImage(assets.last.persistedId, AssetImage.Preview(""))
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

  test("A Backup has no file of a Library on an Object store, and counts none of them as missing") {

    /**
     * Setup:
     *
     * A Library on This server and one on an Object store that cannot be reached, with an asset each.
     *
     * Assertions:
     *
     * The backup succeeds, misses and lacks no original, and holds the files of the first Library alone.
     *
     * Edge cases:
     *
     * A server with no Library on This server has no directory for their files. It is backed up all the same, and restored.
     */
    val original = testContext.storedOriginal(imported())
    val onDisk = testContext.repository.persistedId
    val remote = testContext.keepOnObjectStore(testContext.persistRepository(), isMarked = false)
    RequestContext.repository.withValue(Some(remote)) {
      testContext.insertAsset(testContext.makeAsset(repository = Some(remote), user = Some(admin)))
    }

    val destination = directory("backups")
    val backups = new BackupService(testApp)
    backups.save(entered(destination))
    completed(backups.start())
    (lastRun.outcome, lastRun.missingFiles) shouldBe (Some(BackupOutcome.Succeeded), Some(0))
    val backup = Backup.allIn(destination).loneElement
    Backup.read(backup.path)(_.manifest.lackedOriginals) shouldBe 0
    val held = contentOf(backup).keySet
    held.map(_.takeWhile(_ != '/')) shouldBe Set(onDisk)
    held.filter(_.contains(s"/${Const.DataStore.FILES}/")) shouldBe Set(original)

    FileUtils.deleteDirectory(storeOf(testApp.config).toFile)
    val rowsAlone = backedUpWithNoOriginals(testApp, BackupWriter.Options(BackupFormat.Archive)).backup.path
    withNewServer {
      server =>
        ServerRestore(server, rowsAlone).run()
        filesOf(storeOf(server)) shouldBe empty
    }
  }

  test("A file that has an asset's ID but not the name of its original does not count as the original") {

    /**
     * Setup:
     *
     * Two assets, one of whose originals was renamed on the disk to the bare asset ID. A backup runs with the option to leave out
     * Previews.
     *
     * Assertions:
     *
     * The Backup lists the other original under its asset ID and extension, and counts the renamed one as missing and lacked.
     *
     * Edge cases:
     *
     * The renamed file is in the Backup too, as any unknown file is. The Previews of its asset are not left out, as the app could
     * not make it again.
     */
    val (sound, renamed) = (imported(), imported())
    val original = testContext.storedFile(renamed)
    Files.move(original, original.resolveSibling(renamed.persistedId))
    val stored = filesOf(storeOf(testApp.config))

    val originals = Map(testContext.repository.persistedId -> testApp.service.asset.getOriginals)
    val written = new BackupWriter(testApp, directory("backups"))
      .write(BackupWriter.Options(BackupFormat.Archive, leavesOutPreviews = true), originals, (_, _) => ())

    (written.missingFiles, written.manifest.lackedOriginals) shouldBe (1, 1)
    val held = contentOf(written.backup)
    held.keySet should contain(testContext.storedOriginal(sound))
    held shouldBe stored -- previewsOf(sound)
  }

  test("Every version's file is in the Backup") {

    /**
     * Setup:
     *
     * A raw file with three later versions: a PNG, a JPEG, and the PNG again, which shares its file with the second version. A
     * backup leaves out nothing. Then the original of the raw file is damaged without a change of size, that of the JPEG is gone,
     * and another backup leaves out Previews.
     *
     * Assertions:
     *
     * The first Backup has the original and the Previews of every version, and the Camera picture, and misses no original. The
     * second misses the one that is gone, under the ID of its asset.
     *
     * Edge cases:
     *
     * The second leaves out only the Previews of the PNG, as the others could not be made again from what it holds.
     */
    val png = IntegrationTestUtil.generateRandomImagBytesBgr(120)
    val raw = imported("dunes.nef", TestRawFiles.nef(1400))
    val shared = testContext.addVersion(raw, png)
    val jpeg = testContext.addVersion(shared, TestRawFiles.jpeg(700, 500))
    val latest = testContext.addVersion(jpeg, png)
    testContext.storedOriginal(latest) shouldBe testContext.storedOriginal(shared)

    val whole = backedUp(directory("backups"), BackupFormat.Archive, List(latest))
    whole shouldBe filesOf(storeOf(testApp.config))
    whole should have size 10

    val damaged = testContext.storedFile(raw)
    Files.write(damaged, Files.readAllBytes(damaged).map(byte => (~byte).toByte))
    Files.delete(testContext.storedFile(jpeg))
    val originals = Map(testContext.repository.persistedId -> testApp.service.asset.getOriginals)
    val written = new BackupWriter(testApp, directory("without-previews"))
      .write(BackupWriter.Options(BackupFormat.Archive, leavesOutPreviews = true), originals, (_, _) => ())

    (written.missingFiles, written.manifest.lackedOriginals, written.manifest.leftOutPreviews) shouldBe (1, 1, 2)
    originals.values.flatMap(_.keys) shouldBe List(latest.persistedId)
    contentOf(written.backup) shouldBe filesOf(storeOf(testApp.config)) -- previewsOf(latest)
  }

  test("A Backup is whole if a Library is deleted while its database is copied") {

    /**
     * Setup:
     *
     * Two Libraries with an asset each. An Admin deletes the first once a backup has copied the database, and before it lists the
     * files.
     *
     * Assertions:
     *
     * The Backup holds the files of both Libraries, and misses and lacks no original. Once the backup has ended, the deleted
     * Library's files are removed from the store.
     */
    val library = testContext.repository
    imported()
    val other = testContext.persistRepository()
    switchContextRepo(other)
    testContext.persistAsset(repository = Some(other), user = Some(admin))
    switchContextRepo(library)
    // The store and the database can hold Libraries of other tests
    def ofBoth(files: Map[String, String]): Map[String, String] =
      files.filter((path, _) => Set(library.persistedId, other.persistedId)(path.takeWhile(_ != '/')))
    def stored: Map[String, String] = ofBoth(filesOf(storeOf(testApp.config)))
    val before = stored
    before.keySet.map(_.takeWhile(_ != '/')) should have size 2

    val steps = Iterator.from(1)
    // The first step comes before the snapshot of the database, and the second after it
    def onStep(): Unit =
      if (steps.next() == 2) testApp.service.repository.delete(library.name, admin.persistedId)
    val written = testApp.service.purgePipeline.holding {
      val originals = Map(library.persistedId -> testApp.service.asset.getOriginals)
      new BackupWriter(testApp, directory("backups"), () => onStep())
        .write(BackupWriter.Options(BackupFormat.Archive), originals, (_, _) => ())
    }

    testApp.service.repository.getAll.map(_.persistedId) should not contain library.persistedId
    (written.missingFiles, written.manifest.lackedOriginals) shouldBe (0, 0)
    ofBoth(contentOf(written.backup)) shouldBe before
    eventually(stored.keySet.map(_.takeWhile(_ != '/')) shouldBe Set(other.persistedId))
  }

  test("A backup cut off by a stop or a crash is recorded as failed, and the schedule starts the one that is due") {

    /**
     * Setup:
     *
     * A backup that hangs once the database is copied, as with a drive that does not answer, and a stop of the service that waits
     * for it for a fraction of a second. It goes on after the stop. Then services over the same database, as further starts have:
     * one after a run that never ended, and one after a Server restore. The schedule is daily, and its save and the last run are
     * put back by days where a backup is to be due.
     *
     * Assertions:
     *
     * While the backup runs no other starts. The stop does not wait for it to end, and leaves it failed. No backup starts after
     * the stop, and the one that goes on makes no Backup, changes nothing of the outcome and lets the purge queue go. The next
     * start marks the run that never ended as failed, and attention is needed until a backup succeeds, which clears away what was
     * left. After a Server restore it is needed until the schedule is saved, whatever the last run was, and no backup starts
     * before. The restored server cannot save the original server's directory, only another.
     *
     * A backup that falls due while another runs is skipped, and the log says so once. After several missed ones a single backup
     * starts, and the next one is in the future. There is no next one while the schedule is off.
     *
     * Edge cases:
     *
     * A start that throws does not end the ticks of the schedule: the next one starts the backup.
     *
     * A run that has neither read nor written for the time limit counts as stalled, and needs attention, until it ends.
     *
     * With the save and the last run in the future, as after the clock was set back, a backup starts at the next scheduled time.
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
    // Half a day away, so that it is not reached during the test
    val daily =
      BackupSchedule(BackupScheduleKind.Daily, DayOfWeek.SUNDAY, LocalTime.now.plusHours(12).truncatedTo(ChronoUnit.MINUTES))
    def save(backups: BackupService): Unit = backups.save(entered(destination, schedule = daily))
    def putOff(days: Long): Unit = {
      val moment = getSqlDateTime(Timestamp.valueOf(Util.utcNow.toLocalDateTime.plusDays(days)))
      testApp.txManager.withTransaction {
        update("UPDATE backup SET schedule_saved_at = ?, last_started_at = ?", moment, moment)
        update("UPDATE backup SET last_ended_at = ? WHERE last_ended_at IS NOT NULL", moment)
      }
    }
    save(hanging)

    val stopped =
      try {
        val ended = started(hanging.start())
        reached.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
        hanging.start() shouldBe BackupService.Start.UnderWay
        hanging.status.underWay.value.total should be > 0
        Eventually.eventually(Eventually.timeout(THREAD_WAIT_SECONDS.seconds))(
          hanging.status.attention shouldBe Some(Attention.Stalled))

        putOff(days = -3)
        val told = LoggedLine.during(for (_ <- 1 to 3) hanging.tick())
        told.map(_.level).filter(_.isGreaterOrEqual(Level.INFO)) shouldBe List(Level.INFO)

        hanging.stop()
        ended.isCompleted shouldBe false
        val stopped = lastRun
        stopped.outcome shouldBe Some(BackupOutcome.Failed)
        hanging.start() shouldBe BackupService.Start.Stopping

        release.countDown()
        Await.result(ended, THREAD_WAIT_SECONDS.seconds)
        stopped
      } finally release.countDown()
    hanging.status.attention shouldBe Some(Attention.Failed)
    lastRun shouldBe stopped
    Backup.allIn(destination) shouldBe empty
    testApp.service.purgePipeline.holding("free") shouldBe "free"

    testApp.txManager.withTransaction(testApp.DAO.backup.startRun())
    var isBroken = false
    val starts = mutable.ListBuffer[BackupService.Start]()
    var later = Duration.ZERO
    class Restarted extends BackupService(testApp) {
      override protected def now(): Instant = Instant.now.plus(later)
      override def start(): BackupService.Start = {
        if (isBroken) throw new IllegalStateException("A start that fails")
        val answer = super.start()
        starts += answer
        answer
      }
    }
    val restarted = new Restarted
    restarted.startup()
    lastRun.outcome shouldBe Some(BackupOutcome.Failed)
    restarted.status.attention shouldBe Some(Attention.Failed)
    restarted.tick()
    starts shouldBe empty
    putOff(days = -3)
    isBroken = true
    restarted.tick()
    isBroken = false
    restarted.tick()
    starts should have size 1
    completed(starts.head)
    restarted.tick()
    starts should have size 1
    restarted.nextRun().value should be > Instant.now
    lastRun.outcome shouldBe Some(BackupOutcome.Succeeded)
    restarted.status.attention shouldBe None
    destination.toFile.list().count(_.startsWith("altitude-2")) shouldBe 1

    putOff(days = 3)
    val setBack = new Restarted
    setBack.tick()
    starts should have size 1
    later = Duration.ofHours(14)
    setBack.tick()
    starts should have size 2
    completed(starts.last)

    testApp.txManager.withTransaction(update("UPDATE backup SET schedule_kind = 'off', is_restored = ?", true))
    val restored = new BackupService(testApp)
    restored.startup()
    restored.status.attention shouldBe Some(Attention.Restored)
    restored.start() shouldBe BackupService.Start.Restored
    refusal(save(restored)).keySet shouldBe Set(FieldConst.Backup.DESTINATION)
    restored.status.attention shouldBe Some(Attention.Restored)
    restored.save(entered(directory("another")))
    restored.status.attention shouldBe None
    restored.nextRun() shouldBe None
    completed(restored.start())
    lastRun.outcome shouldBe Some(BackupOutcome.Succeeded)
  }

  /** The last run, as the database has it */
  private def lastRun: BackupRun = testApp.txManager.asReadOnly(testApp.DAO.backup.get).lastRun.value

  /** What the store calls both sizes of the Preview of the asset's latest version */
  private def previewsOf(asset: Asset): List[String] =
    List(Const.DataStore.PREVIEW, Const.DataStore.LARGE_PREVIEW)
      .map(testContext.storedName(_, asset.persistedId, s"${testContext.keyed(asset)}.webp"))

  private def stagedFiles: Array[String] = testApp.service.staging.dir.toFile.list()

  /** The rows of each table that has any, on the thread's connection */
  private def rowCounts: Map[String, Long] =
    eachTable(from => query(s"SELECT count(*) AS n $from").head("n").toString.toLong).filter(_._2 > 0)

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
