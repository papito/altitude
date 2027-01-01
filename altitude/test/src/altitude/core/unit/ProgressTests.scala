package altitude.core.unit

import altitude.test.TestFocus
import java.time.LocalDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.Import
import altitude.core.models.ImportSource
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Progress
import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.service.filestore.StorageState

@DoNotDiscover class ProgressTests extends funsuite.AnyFunSuite with TestFocus {

  private val LIBRARY = "library"

  private val admin = Progress.Viewer(Permissions.all, isAdmin = true)

  private def report(
      id: String,
      done: Long,
      total: Option[Long],
      state: TaskState = TaskState.Running,
      taskClass: TaskClass = TaskClass.WatchFolder,
      phase: TaskPhase = TaskPhase.Importing,
      scope: TaskScope = TaskScope.Library(LIBRARY),
      label: Option[String] = None): Report =
    Report(id, taskClass, phase, scope, label, done, total, state, seq = 1)

  /** A line of the frame, the top one or a class's: `running`, `done`, `total` and `unknown` */
  private def counts(line: ujson.Value): (Int, Int, Int, Int) =
    (line("running").num.toInt, line("done").num.toInt, line("total").num.toInt, line("unknown").num.toInt)

  /** Each class of the frame with the IDs of the tasks it lists */
  private def listed(frame: ujson.Value): List[(String, List[String])] =
    frame("classes").arr.toList.map(aClass => aClass("class").str -> aClass("tasks").arr.toList.map(_("id").str))

  test("An Import's report counts its settled files out of those it expects") {

    /**
     * Setup:
     *
     * An Import of each source, with and without a number of expected files: in progress, with some of its files settled and some
     * pending.
     *
     * Assertions:
     *
     * Each is a task of its source's class in the Library, under the Import's ID and name. Its `done` is the settled files, its
     * `total` the expected ones and its `seq` the Import's progress.
     *
     * Edge cases:
     *
     * One with no expected number of files has no total until it is marked complete. A closed one has finished. An upload of
     * loose files has no label.
     */
    def imported(source: ImportSource, name: Option[String], expected: Option[Int]): Import =
      Import(id = Some("import"), source = source, name = name, expectedFiles = expected, imported = 2, failed = 1, pending = 3)

    val holiday = Some("Holiday")
    val table = List[(String, Import, TaskClass, Option[Long], TaskState)](
      ("an upload", imported(ImportSource.Upload, holiday, Some(10)), TaskClass.Upload, Some(10), TaskState.Running),
      ("an upload of loose files", imported(ImportSource.Upload, None, None), TaskClass.Upload, None, TaskState.Running),
      (
        "an upload marked complete",
        imported(ImportSource.Upload, holiday, None).copy(isComplete = true),
        TaskClass.Upload,
        Some(6),
        TaskState.Running),
      (
        "a Watch folder's",
        imported(ImportSource.WatchFolder, holiday, Some(10)),
        TaskClass.WatchFolder,
        Some(10),
        TaskState.Running),
      (
        "a Watch folder's, no total",
        imported(ImportSource.WatchFolder, holiday, None),
        TaskClass.WatchFolder,
        None,
        TaskState.Running),
      (
        "an External folder's",
        imported(ImportSource.ExternalFolder, holiday, Some(10)),
        TaskClass.ExternalFolder,
        Some(10),
        TaskState.Running),
      (
        "an External folder's, no total",
        imported(ImportSource.ExternalFolder, holiday, None),
        TaskClass.ExternalFolder,
        None,
        TaskState.Running),
      (
        "a closed upload",
        imported(ImportSource.Upload, holiday, Some(10)).copy(isComplete = true, closedAt = Some(LocalDateTime.now())),
        TaskClass.Upload,
        Some(6),
        TaskState.Finished)
    )

    for (what, anImport, taskClass, total, state) <- table do
      withClue(s"$what: ") {
        Report.of(LIBRARY, anImport) shouldBe Report(
          id = "import",
          taskClass = taskClass,
          phase = TaskPhase.Importing,
          scope = TaskScope.Library(LIBRARY),
          label = anImport.name,
          done = 3,
          total = total,
          state = state,
          seq = anImport.progress
        )
      }
  }

  test("A frame sums its tasks, and counts those under way with no total separately") {

    /**
     * Setup:
     *
     * Tasks of one class, seen by an Admin: under way with a total and without one, stalled, finished and failed.
     *
     * Assertions:
     *
     * The class's line and the top line are the same. Both sum `done` and `total` over the tasks under way that have a total,
     * count every task under way as running, even a stalled one, and count those with no total as unknown.
     *
     * Edge cases:
     *
     * An ended task's `done` is also its total, whatever total it had. One that ended with no total is in neither sum, nor in
     * `unknown`. One no longer listed stays in the sums, and one no longer summed is still listed. The frame is empty with no
     * tasks, or with only one that ended with no total and is no longer listed.
     */
    val half = Progress.Task(report("half", done = 120, total = Some(300)))
    val walk = Progress.Task(report("walk", done = 40, total = None))
    val silent = Progress.Task(report("silent", done = 250, total = Some(700)), isStalled = true)
    val finished = Progress.Task(report("finished", done = 50, total = Some(50), state = TaskState.Finished))
    val failed = Progress.Task(report("failed", done = 30, total = Some(100), state = TaskState.Failed))
    val cutShort = Progress.Task(report("cut short", done = 7, total = None, state = TaskState.Failed))

    val table = List[(String, List[Progress.Task], (Int, Int, Int, Int), List[(String, String)])](
      ("tasks with a total", List(half, silent), (2, 370, 1000, 0), List("half" -> "running", "silent" -> "stalled")),
      ("a task with no total", List(half, walk), (2, 120, 300, 1), List("half" -> "running", "walk" -> "running")),
      ("a finished task", List(half, finished), (1, 170, 350, 0), List("half" -> "running", "finished" -> "finished")),
      ("failed tasks", List(failed, cutShort), (0, 30, 30, 0), List("failed" -> "failed", "cut short" -> "failed")),
      (
        "an ended task no longer listed",
        List(half, finished.copy(isListed = false)),
        (1, 170, 350, 0),
        List("half" -> "running")),
      (
        "an ended task no longer summed",
        List(half, finished.copy(isSummed = false)),
        (1, 120, 300, 0),
        List("half" -> "running", "finished" -> "finished"))
    )

    for (what, tasks, expected, states) <- table do
      withClue(s"$what: ") {
        val frame = Progress.frame(tasks, admin, StorageState.Reachable, duplicateCheck = None)
        frame("classes").arr should have size 1
        val ofClass = frame("classes")(0)

        counts(frame) shouldBe expected
        counts(ofClass) shouldBe expected
        ofClass("tasks").arr.toList.map(task => task("id").str -> task("state").str) shouldBe states
      }

    for nothing <- List(Nil, List(cutShort.copy(isListed = false))) do
      Progress.frame(nothing, admin, StorageState.NotChecked, duplicateCheck = None) shouldBe
        ujson.read(
          """{"running": 0, "done": 0, "total": 0, "unknown": 0, "classes": [], "files": "not_checked", "duplicate_check": null}""")
  }

  test("A frame lists each class with its tasks, and its top line sums the classes") {

    /**
     * Setup:
     *
     * Seen by an Admin: one Watch folder's Import and another's scan, both under way, a finished upload of loose files, and a
     * purge that ended and is no longer listed.
     *
     * Assertions:
     *
     * The message is exactly the feed's: the top line, then the classes in their order, each with its line and its tasks in the
     * order given.
     *
     * Edge cases:
     *
     * A task's missing total and label are null. A class with nothing left to list keeps its line.
     */
    val tasks = List(
      Progress.Task(report("import", done = 120, total = Some(300), label = Some("Camera uploads"))),
      Progress.Task(report("scan", done = 40, total = None, phase = TaskPhase.Scanning, label = Some("Scans"))),
      Progress.Task(
        report("purge", done = 500, total = Some(500), TaskState.Finished, TaskClass.Purge, TaskPhase.Purging),
        isListed = false),
      Progress.Task(report("upload", done = 50, total = Some(50), TaskState.Finished, TaskClass.Upload))
    )

    Progress.frame(tasks, admin, StorageState.Reachable, duplicateCheck = Some("check")) shouldBe ujson.read("""{
      "running": 2, "done": 670, "total": 850, "unknown": 1,
      "classes": [
        { "class": "upload", "running": 0, "done": 50, "total": 50, "unknown": 0,
          "tasks": [
            { "id": "upload", "label": null, "phase": "importing", "done": 50, "total": 50, "state": "finished" }
          ] },
        { "class": "watch_folder", "running": 2, "done": 120, "total": 300, "unknown": 1,
          "tasks": [
            { "id": "import", "label": "Camera uploads", "phase": "importing", "done": 120, "total": 300, "state": "running" },
            { "id": "scan", "label": "Scans", "phase": "scanning", "done": 40, "total": null, "state": "running" }
          ] },
        { "class": "purge", "running": 0, "done": 500, "total": 500, "unknown": 0, "tasks": [] }
      ],
      "files": "reachable",
      "duplicate_check": "check"
    }""")
  }

  test("A viewer sees the classes its Permissions allow, and only an Admin sees the server's tasks") {

    /**
     * Setup:
     *
     * One task under way of each class in the Library, and one of the server's whose class needs no Permission.
     *
     * Assertions:
     *
     * An Admin sees them all. A User sees uploads and Watch folders with Import, purges with Purge, and External folders and
     * Previews whatever it holds. The top line sums only what the viewer sees.
     *
     * Edge cases:
     *
     * No User sees the server's task, whatever it holds.
     */
    val tasks = List(
      Progress.Task(report("upload", done = 1, total = Some(10), taskClass = TaskClass.Upload)),
      Progress.Task(report("watched", done = 2, total = Some(20), taskClass = TaskClass.WatchFolder)),
      Progress.Task(report("external", done = 3, total = Some(30), taskClass = TaskClass.ExternalFolder)),
      Progress.Task(report("purge", done = 4, total = Some(40), taskClass = TaskClass.Purge)),
      Progress.Task(report("preview", done = 6, total = Some(60), taskClass = TaskClass.Preview)),
      Progress.Task(report("server", done = 5, total = Some(50), taskClass = TaskClass.ExternalFolder, scope = TaskScope.Server))
    )
    def user(permissions: Permission*) = Progress.Viewer(Permissions.of(permissions*), isAdmin = false)

    val table = List[(String, Progress.Viewer, List[(String, List[String])], (Int, Int, Int, Int))](
      (
        "an Admin",
        admin,
        List(
          "upload" -> List("upload"),
          "watch_folder" -> List("watched"),
          "external_folder" -> List("external", "server"),
          "purge" -> List("purge"),
          "preview" -> List("preview")
        ),
        (6, 21, 210, 0)),
      (
        "a User with every Permission",
        Progress.Viewer(Permissions.all, isAdmin = false),
        List(
          "upload" -> List("upload"),
          "watch_folder" -> List("watched"),
          "external_folder" -> List("external"),
          "purge" -> List("purge"),
          "preview" -> List("preview")),
        (5, 16, 160, 0)),
      (
        "a User with Import",
        user(Permission.Import),
        List(
          "upload" -> List("upload"),
          "watch_folder" -> List("watched"),
          "external_folder" -> List("external"),
          "preview" -> List("preview")),
        (4, 12, 120, 0)),
      (
        "a User with Purge",
        user(Permission.Purge),
        List("external_folder" -> List("external"), "purge" -> List("purge"), "preview" -> List("preview")),
        (3, 13, 130, 0)),
      (
        "a User with neither",
        user(Permission.Organize),
        List("external_folder" -> List("external"), "preview" -> List("preview")),
        (2, 9, 90, 0))
    )

    for (what, viewer, seen, top) <- table do
      withClue(s"$what: ") {
        val frame = Progress.frame(tasks, viewer, StorageState.Reachable, duplicateCheck = None)

        listed(frame) shouldBe seen
        counts(frame) shouldBe top
      }
  }
}
