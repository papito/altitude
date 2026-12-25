package altitude.core.integration

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.LoneElement.*
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.BackupFormat
import altitude.core.models.BackupOutcome
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.BackupState
import altitude.core.models.WatchFolderSpec
import altitude.core.service.backup.Backup
import altitude.core.service.backup.BackupMarker
import altitude.core.service.backup.BackupService
import altitude.core.service.scan.RealPaths

/** What an Admin enters on the Backup page */
@DoNotDiscover class BackupSettingsTests(override val testApp: Altitude) extends ServerBackups {
  private val F = FieldConst.Backup

  test("Each value that is refused has its error on its own field, and valid ones are saved, also while a backup runs") {

    /**
     * Setup:
     *
     * A saved destination that keeps two Backups, which leave out Previews. Another Library has a Watch folder, an External
     * folder and a deleted one that can be restored. Further directories have the marker of another server or a damaged one, or
     * cannot be written to. The saves have no Library in the context, as the page belongs to none.
     *
     * Assertions:
     *
     * All that is wrong is refused at once, each on its field. Each refused destination has words of its own, which name the
     * Library of a Watch folder or an External folder in the way. A refusal stores nothing and writes no marker.
     *
     * Valid values are stored, each of the two options for the contents on its own. When they are saved during a backup, it ends
     * in the old destination with the old number to keep, and leaves out Previews and the JSON copy as it did when it started.
     * Nothing but the marker is in the new destination. The next backup goes there with the new options.
     *
     * With the saved destination gone, the schedule can be turned off, but not saved as it is.
     *
     * Edge cases:
     *
     * A Watch folder that is added over the destination while that is being checked is found. The marker that the save had
     * written by then is deleted, but not one that was there before. The weekday and the time may be missing where the schedule
     * has no use for them, and then stay as they were. While the destination is gone, the other values are still checked as the
     * schedule is turned off, and once it is off, a save needs the destination again. The Data directory is on its own disk, and
     * a directory that is not there has an error in place of its Backups.
     */
    val destination = directory("backups")
    imported()
    val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
    var isHeld = false
    val backups = new BackupService(testApp) {
      override protected def onProgress(done: Int, total: Int): Unit = {
        super.onProgress(done, total)
        if (isHeld) {
          reached.countDown()
          release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS): Unit
        }
      }
    }
    def inNoLibrary[T](f: => T): T = RequestContext.repository.withValue(None)(f)
    def errorsOf(refused: => Unit): Map[String, String] = {
      val before = state
      val errors = inNoLibrary(refusal(refused))
      state shouldBe before
      errors
    }

    val good = entered(destination, keepCount = 2, leavesOutPreviews = true)
    inNoLibrary(backups.save(good))
    completed(backups.start())

    val daily = BackupScheduleKind.Daily.dbValue
    val weekly = BackupScheduleKind.Weekly.dbValue
    for (
      (spec, fields) <- List(
        good
          .copy(destination = "backups", format = "tar", scheduleKind = weekly, weekday = "8", time = "24:00", keepCount = "0") ->
          Set(F.DESTINATION, F.FORMAT, F.SCHEDULE_WEEKDAY, F.SCHEDULE_MINUTE, F.KEEP_COUNT),
        good.copy(scheduleKind = "hourly") -> Set(F.SCHEDULE_KIND),
        good.copy(scheduleKind = daily, time = "") -> Set(F.SCHEDULE_MINUTE),
        good.copy(keepCount = "1.5") -> Set(F.KEEP_COUNT),
        good.copy(keepCount = "1000000") -> Set(F.KEEP_COUNT)
      )
    ) errorsOf(backups.save(spec)).keySet shouldBe fields

    val other = addLibrary()
    val volume = directory("volume")
    def holding(name: String): Path = Files.createDirectories(volume.resolve(name).resolve("inside")).getParent
    val (watched, shown, deleted) = (holding("watched"), holding("shown"), holding("deleted"))
    def watch(dir: Path): Unit =
      asAdmin(other)(testApp.service.watchFolder.add(WatchFolderSpec(dir.getFileName.toString, dir.toString))): Unit
    watch(watched)
    asAdmin(other) {
      external(shown, "shown")
      externalFolders.remove(external(deleted, "deleted").persistedId)
    }
    val (foreign, damaged, readOnly) = (directory("foreign"), directory("damaged"), directory("readonly"))
    BackupMarker.write(foreign, "another server")
    written(damaged, BackupMarker.FILE, "{".getBytes)
    if (posixPermissions) Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-xr-xr-x"))

    def errorOf(path: Path, service: BackupService = backups): String = {
      val errors = errorsOf(service.save(entered(path)))
      errors.keySet shouldBe Set(F.DESTINATION)
      errors(F.DESTINATION)
    }
    val inUse = volume :: List(watched, shown, deleted).flatMap(dir => List(dir, dir.resolve("inside")))
    val overlaps = inUse.map(errorOf(_))
    for (error <- overlaps) error should include(other.name)
    val paths = List(volume.resolve("missing"), textFile(volume, "file.txt"), Path.of(testApp.dataPath), foreign, damaged) :::
      Option.unless(Files.isWritable(readOnly))(readOnly).toList
    val errors = overlaps ::: paths.map(errorOf(_))
    errors.distinct shouldBe errors
    for (path <- (inUse ::: paths).diff(List(foreign, damaged))) Files.exists(path.resolve(BackupMarker.FILE)) shouldBe false

    for (hasMarker <- List(false, true)) {
      val late = directory("late")
      if (hasMarker) BackupMarker.write(late, state.markerId.get)
      val meanwhile = askedFirst(watched)(watch(late))
      errorOf(late, new BackupService(testApp) { override protected def realPaths: RealPaths = meanwhile }) should
        include(other.name)
      Files.exists(late.resolve(BackupMarker.FILE)) shouldBe hasMarker
    }

    isHeld = true
    val another = directory("another")
    val mondays = BackupSchedule(BackupScheduleKind.Weekly, DayOfWeek.MONDAY, LocalTime.of(23, 59))
    try {
      val ended = started(backups.start())
      reached.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
      inNoLibrary(backups.save(entered(another, BackupFormat.Archive, mondays, keepCount = 1, includesJsonCopy = true)))
      release.countDown()
      Await.result(ended, THREAD_WAIT_SECONDS.seconds)
    } finally release.countDown()
    state.lastRun.flatMap(_.outcome) shouldBe Some(BackupOutcome.Succeeded)
    val manifests = Backup.allIn(destination).map(backup => Backup.read(backup.path)(_.manifest))
    manifests.map(manifest => (manifest.leftOutPreviews, manifest.jsonCopySha256)) shouldBe List((1, None), (1, None))
    another.toFile.list() shouldBe Array(BackupMarker.FILE)
    (state.destination, state.format, state.leavesOutPreviews, state.includesJsonCopy, state.keepCount) shouldBe
      (Some(another.toString), BackupFormat.Archive, false, true, 1)
    state.schedule shouldBe mondays

    isHeld = false
    completed(backups.start())
    val next = Backup.read(Backup.allIn(another).loneElement.path)(_.manifest)
    (next.leftOutPreviews, next.jsonCopySha256.isDefined) shouldBe (0, true)

    FileUtils.deleteDirectory(another.toFile)
    errorsOf(backups.save(entered(another, schedule = mondays))).keySet shouldBe Set(F.DESTINATION)
    errorsOf(backups.save(entered(another).copy(keepCount = "0"))).keySet shouldBe Set(F.KEEP_COUNT)
    inNoLibrary(backups.save(entered(another).copy(weekday = "", time = "")))
    state.schedule shouldBe mondays.copy(kind = BackupScheduleKind.Off)
    errorOf(another)

    backups.backupsIn(Path.of(testApp.dataPath)).map(_.isOnDataDevice) shouldBe Right(true)
    backups.backupsIn(volume.resolve("missing")) shouldBe a[Left[?, ?]]
  }

  // On Linux `FileUtils.deleteDirectory` opens the pipe as it deletes the suite's temporary directory, and hangs
  test("A destination that does not answer is refused with an error of its own", Flaky) {

    /**
     * Setup:
     *
     * A directory whose marker is a named pipe, as to read one waits for a writer that never comes. The system has POSIX
     * permissions, and so named pipes.
     *
     * Assertions:
     *
     * The save is refused once the time limit is over, on the destination's field, with the error of a directory that does not
     * answer. It stores nothing.
     */
    assume(posixPermissions)
    val hanging = directory("hanging")
    val pipe = hanging.resolve(BackupMarker.FILE)
    new ProcessBuilder("mkfifo", pipe.toString).start().waitFor() shouldBe 0
    val before = state
    try
      refusal(new BackupService(testApp, destinationLimit = 500.millis).save(entered(hanging))) shouldBe
        Map(F.DESTINATION -> Const.Msg.Err.BACKUP_PATH_NO_ANSWER)
    // Opened both ways it waits for nobody, and ends the read
    finally new RandomAccessFile(pipe.toFile, "rw").close()
    state shouldBe before
  }

  private def state: BackupState = testApp.txManager.asReadOnly(testApp.DAO.backup.get)
}
