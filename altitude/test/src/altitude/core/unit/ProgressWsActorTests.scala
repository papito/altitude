package altitude.core.unit

import altitude.test.LoggedLine
import altitude.test.TestFocus
import ch.qos.logback.classic.Level
import org.apache.pekko.actor.typed.ActorSystem
import org.scalatest.BeforeAndAfterEach
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.FiniteDuration

import altitude.core.ObjectStoreException.Reason
import altitude.core.actors.ProgressWsActor
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Progress
import altitude.core.models.Report
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.models.TaskState
import altitude.core.service.AccountChanges
import altitude.core.service.filestore.StorageState

/**
 * The progress actor on its own actor system whose clock the test moves, with sockets that keep what they are sent. The expected
 * frame is what `Progress.frame` makes of the tasks the actor should hand over.
 */
@DoNotDiscover class ProgressWsActorTests extends funsuite.AnyFunSuite with TestFocus with BeforeAndAfterEach {
  import ImportStatusWsActorTests.BrokenSocket
  import ImportStatusWsActorTests.Socket
  import ProgressWsActor.DROPPED_AFTER
  import ProgressWsActor.LISTED_FOR
  import ProgressWsActor.PUSH_AFTER
  import ProgressWsActor.SHOWN_AFTER
  import ProgressWsActor.STALLED_AFTER

  private val LIBRARY = "library"
  private val OTHER_LIBRARY = "other-library"

  private val admin = Progress.Viewer(Permissions.all, isAdmin = true)
  private val user = Progress.Viewer(Permissions.all, isAdmin = false)

  private var system: ActorSystem[ProgressWsActor.Command] = scala.compiletime.uninitialized

  override def beforeEach(): Unit = system = ImportStatusWsActorTests.onManualClock(ProgressWsActor(), "progress-test")

  override def afterEach(): Unit = system.terminate()

  /** The frame of `tasks` as `viewer` sees them, of a Library that is Reachable */
  private def toldTo(viewer: Progress.Viewer, tasks: Progress.Task*): cask.Ws.Event =
    cask.Ws.Text(ujson.write(Progress.frame(tasks, viewer, StorageState.Reachable, duplicateCheck = None)))

  /** The frame of `tasks` as an Admin sees them */
  private def told(tasks: Progress.Task*): cask.Ws.Event = toldTo(admin, tasks*)

  /** Sends the actor a report, by default of a Watch folder's Import */
  private def reported(
      id: String,
      done: Long,
      total: Long,
      seq: Long,
      state: TaskState = TaskState.Running,
      taskClass: TaskClass = TaskClass.WatchFolder,
      scope: TaskScope = TaskScope.Library(LIBRARY)): Report = {
    val report = Report(id, taskClass, TaskPhase.Importing, scope, label = None, done, Some(total), state, seq)
    system ! ProgressWsActor.Reported(report)
    report
  }

  /** A socket of the account on the Library, added to the actor, and the frame it is sent at once */
  private def opened(
      repositoryId: String,
      userId: String = "account",
      viewer: Progress.Viewer = admin,
      files: StorageState = StorageState.Reachable): (Socket, cask.Ws.Event) = {
    val socket = new Socket
    system ! ProgressWsActor.AddClient(repositoryId, userId, socket, viewer, files)
    (socket, socket.next())
  }

  private def socketOf(repositoryId: String, userId: String = "account", viewer: Progress.Viewer = admin): Socket =
    opened(repositoryId, userId, viewer)._1

  /** Waits until the actor has handled everything sent so far: only then does it send a new socket its frame */
  private def settle(): Unit = socketOf("a-library-with-no-task"): Unit

  /** Lets `duration` pass on the actor system's clock, which fires the timers due by then, and waits for the actor */
  private def after(duration: FiniteDuration): Unit = {
    ImportStatusWsActorTests.timePasses(system, duration)
    settle()
  }

  /** Lets the tasks just reported grow old enough to be shown, and then be pushed */
  private def afterShown(): Unit = {
    after(SHOWN_AFTER)
    after(PUSH_AFTER)
  }

  test("A task is shown once it is old enough, and many changes make one push") {

    /**
     * Setup:
     *
     * A socket on a Library. Two tasks of it start together: one ends at once, and the other reports five more times once it is
     * old enough to be shown.
     *
     * Assertions:
     *
     * Nothing is pushed at the moment the lasting task is shown. One frame follows, with that task as its last report left it.
     *
     * Edge cases:
     *
     * The task that ended too young to be shown is neither listed nor summed. With no further change nothing more is pushed.
     */
    val socket = socketOf(LIBRARY)
    reported("brief", done = 1, total = 2, seq = 1)
    reported("lasting", done = 0, total = 10, seq = 1)
    reported("brief", done = 2, total = 2, seq = 2, TaskState.Finished)

    after(SHOWN_AFTER)
    socket.taken() shouldBe empty

    val latest = (1 to 5).map(done => reported("lasting", done, total = 10, seq = 1 + done)).last
    after(PUSH_AFTER)
    socket.taken() shouldBe List(told(Progress.Task(latest)))

    after(PUSH_AFTER * 2)
    socket.taken() shouldBe empty
  }

  test("A new socket is sent at once everything its viewer may see") {

    /**
     * Setup:
     *
     * A Library with nothing under way, then with a Watch folder's task and an External folder's that are old enough to be shown
     * but not pushed yet, and a third that is too young.
     *
     * Assertions:
     *
     * A socket that opens with nothing under way is sent an empty frame. One that opens later is sent the two shown tasks, with
     * no time passing.
     *
     * Edge cases:
     *
     * A viewer without Import is sent the External folder's task alone. A socket on another Library is sent an empty frame.
     */
    opened(LIBRARY)._2 shouldBe told()

    val watched = Progress.Task(reported("watched", done = 3, total = 10, seq = 1))
    val external = Progress.Task(reported("external", done = 1, total = 5, seq = 1, taskClass = TaskClass.ExternalFolder))
    after(SHOWN_AFTER)
    reported("young", done = 0, total = 4, seq = 1)

    opened(LIBRARY)._2 shouldBe told(watched, external)

    val withoutImport = Progress.Viewer(Permissions.of(Permission.Purge), isAdmin = false)
    opened(LIBRARY, viewer = withoutImport)._2 shouldBe told(external)
    opened(OTHER_LIBRARY)._2 shouldBe told()
  }

  test("A report no later than the last, or of a task that has ended, is dropped") {

    /**
     * Setup:
     *
     * A socket on a Library whose task is shown from a report with `seq` 5.
     *
     * Assertions:
     *
     * A report with a lower `seq` and one with the same push nothing. The report that ends the task is pushed, and a later one
     * that says it is running is not: a new socket is still sent the task as finished.
     *
     * Edge cases:
     *
     * A task that ended too young to be shown is not brought back by a late report either.
     */
    val socket = socketOf(LIBRARY)
    val ahead = reported("task", done = 5, total = 10, seq = 5)
    afterShown()
    socket.taken() shouldBe List(told(Progress.Task(ahead)))

    reported("task", done = 3, total = 10, seq = 3)
    reported("task", done = 9, total = 10, seq = 5)
    after(PUSH_AFTER)
    socket.taken() shouldBe empty

    val finished = Progress.Task(reported("task", done = 10, total = 10, seq = 6, TaskState.Finished))
    after(PUSH_AFTER)
    socket.taken() shouldBe List(told(finished))

    reported("task", done = 7, total = 10, seq = 7)
    reported("brief", done = 1, total = 2, seq = 1)
    reported("brief", done = 2, total = 2, seq = 2, TaskState.Finished)
    reported("brief", done = 1, total = 2, seq = 3)
    afterShown()
    socket.taken() shouldBe empty
    opened(LIBRARY)._2 shouldBe told(finished)
  }

  test("A finished task stays in the sums until its Library has had nothing under way for `LISTED_FOR`") {

    /**
     * Setup:
     *
     * A socket on a Library with two tasks shown. The first finishes while the second goes on.
     *
     * Assertions:
     *
     * The finished task is listed and summed beside the other. Once it has been listed long enough it is no longer listed, but
     * the sums keep its counts while the second task is under way, and after that one finishes too.
     *
     * Edge cases:
     *
     * Once nothing has been under way for `LISTED_FOR`, the frame is empty.
     */
    val socket = socketOf(LIBRARY)
    reported("first", done = 4, total = 10, seq = 1)
    reported("second", done = 5, total = 20, seq = 1)
    afterShown()

    val first = Progress.Task(reported("first", done = 10, total = 10, seq = 2, TaskState.Finished))
    val second = Progress.Task(reported("second", done = 6, total = 20, seq = 2))
    after(PUSH_AFTER)
    socket.taken().last shouldBe told(first, second)

    after(LISTED_FOR)
    val further = Progress.Task(reported("second", done = 7, total = 20, seq = 3))
    after(PUSH_AFTER)
    socket.taken().last shouldBe told(first.copy(isListed = false), further)

    val last = Progress.Task(reported("second", done = 20, total = 20, seq = 4, TaskState.Finished))
    after(PUSH_AFTER)
    socket.taken().last shouldBe told(first.copy(isListed = false), last)

    after(LISTED_FOR)
    after(PUSH_AFTER)
    socket.taken().last shouldBe told()
  }

  test("A task that starts while nothing is under way starts the sums anew") {

    /**
     * Setup:
     *
     * A socket on a Library whose only task has finished. Two more tasks start while the first is still listed, and one of them
     * finishes.
     *
     * Assertions:
     *
     * Once the new tasks are shown, the first is still listed, but the sums count the new tasks alone.
     *
     * Edge cases:
     *
     * The first task leaves the frame once it has been listed long enough, even while another task is under way. The task that
     * finished after the sums started anew stays in them: the idle time before that no longer counts.
     */
    val socket = socketOf(LIBRARY)
    reported("first", done = 4, total = 10, seq = 1)
    afterShown()
    val first = Progress.Task(reported("first", done = 10, total = 10, seq = 2, TaskState.Finished))
    after(PUSH_AFTER)

    val next = Progress.Task(reported("next", done = 1, total = 5, seq = 1))
    val other = Progress.Task(reported("other", done = 2, total = 8, seq = 1))
    afterShown()
    socket.taken().last shouldBe told(first.copy(isSummed = false), next, other)

    val ended = Progress.Task(reported("other", done = 8, total = 8, seq = 2, TaskState.Finished))
    after(LISTED_FOR)
    val further = Progress.Task(reported("next", done = 2, total = 5, seq = 2))
    after(PUSH_AFTER)
    socket.taken().last shouldBe told(further, ended.copy(isListed = false))
  }

  test("A stalled task keeps a finished task in the sums only if it reports again within `LISTED_FOR`") {

    /**
     * Setup:
     *
     * A socket on a Library with two tasks shown. The first finishes, and the second goes silent until it is stalled.
     *
     * Assertions:
     *
     * The second task reports again before `LISTED_FOR` has passed since it stalled: the sums still hold the first task's counts
     * once that time is over. The second task then stalls for good, and `LISTED_FOR` later the first is in no sum.
     *
     * Edge cases:
     *
     * The stalled task stays in the frame with its own counts.
     */
    val socket = socketOf(LIBRARY)
    reported("first", done = 4, total = 10, seq = 1)
    reported("second", done = 5, total = 20, seq = 1)
    afterShown()
    val first = Progress.Task(reported("first", done = 10, total = 10, seq = 2, TaskState.Finished))

    after(STALLED_AFTER)
    after(LISTED_FOR / 2)
    val awake = Progress.Task(reported("second", done = 6, total = 20, seq = 2))
    after(LISTED_FOR / 2)
    after(PUSH_AFTER)
    socket.taken().last shouldBe told(first.copy(isListed = false), awake)

    after(STALLED_AFTER)
    after(LISTED_FOR)
    after(PUSH_AFTER)
    socket.taken().last shouldBe told(awake.copy(isStalled = true))
  }

  test("A silent task is told as stalled, then dropped, and a later report brings it back") {

    /**
     * Setup:
     *
     * A socket on a Library whose task was shown and then reports nothing.
     *
     * Assertions:
     *
     * The task is told as stalled, and as running again once it reports. After a longer silence it is dropped with a warning that
     * names it, and the frame is empty.
     *
     * Edge cases:
     *
     * A report of the dropped task shows it again.
     */
    val socket = socketOf(LIBRARY)
    val silent = Progress.Task(reported("import-17", done = 1, total = 10, seq = 1))
    afterShown()
    socket.taken() shouldBe List(told(silent))

    after(STALLED_AFTER)
    after(PUSH_AFTER)
    socket.taken() shouldBe List(told(silent.copy(isStalled = true)))

    val awake = Progress.Task(reported("import-17", done = 2, total = 10, seq = 2))
    after(PUSH_AFTER)
    socket.taken() shouldBe List(told(awake))

    val lines = LoggedLine.during {
      after(STALLED_AFTER)
      after(DROPPED_AFTER)
      after(PUSH_AFTER)
    }
    socket.taken().last shouldBe told()
    lines.filter(_.level == Level.WARN).map(_.message).filter(_.contains("import-17")) should have size 1

    val back = Progress.Task(reported("import-17", done = 3, total = 10, seq = 3))
    afterShown()
    socket.taken() shouldBe List(told(back))
  }

  test("A push goes to the sockets of the Library that changed, and the server's tasks to every Admin") {

    /**
     * Setup:
     *
     * An Admin's socket and a User's on each of two Libraries. A task of the first Library is shown, then a task of the server.
     *
     * Assertions:
     *
     * The Library's task is pushed to both of its sockets and to neither of the other Library's. The server's task is pushed to
     * the Admin's socket on each Library, beside that Library's own tasks.
     *
     * Edge cases:
     *
     * The server's task pushes nothing to a User's socket.
     */
    val admins = socketOf(LIBRARY)
    val users = socketOf(LIBRARY, "user", user)
    val adminsElsewhere = socketOf(OTHER_LIBRARY)
    val usersElsewhere = socketOf(OTHER_LIBRARY, "user", user)

    val task = Progress.Task(reported("task", done = 1, total = 10, seq = 1))
    afterShown()
    admins.taken() shouldBe List(told(task))
    users.taken() shouldBe List(toldTo(user, task))
    adminsElsewhere.taken() shouldBe empty
    usersElsewhere.taken() shouldBe empty

    val ofServer = Progress.Task(reported("server", done = 2, total = 20, seq = 1, scope = TaskScope.Server))
    afterShown()
    admins.taken() shouldBe List(told(task, ofServer))
    adminsElsewhere.taken() shouldBe List(told(ofServer))
    users.taken() shouldBe empty
    usersElsewhere.taken() shouldBe empty
  }

  test("A change of the state of a Library's files is pushed to its open sockets alone, and a new socket is told at once") {

    /**
     * Setup:
     *
     * A socket on a Library that is not checked yet, and one on another Library. The first is found Unreachable, and Reachable
     * again.
     *
     * Assertions:
     *
     * A new socket's first frame has the state, with no time passing. Each change is pushed to the first Library's socket, and
     * nothing to the other's.
     *
     * Edge cases:
     *
     * A change of the reason alone pushes nothing. A socket that was told an older state as it opened, which reached the actor
     * after the change, is sent the newer one.
     */
    def withFiles(state: String): cask.Ws.Event =
      cask.Ws.Text(s"""{"running":0,"done":0,"total":0,"unknown":0,"classes":[],"files":"$state","duplicate_check":null}""")
    def changed(files: StorageState): Unit = system ! ProgressWsActor.FilesChanged(LIBRARY, files)
    def unreachable(why: Reason) = StorageState.Unreachable(why, Deadline.now)

    val (socket, first) = opened(LIBRARY, files = StorageState.NotChecked)
    first shouldBe withFiles("not_checked")
    val elsewhere = socketOf(OTHER_LIBRARY)

    changed(unreachable(Reason.Unreachable))
    after(PUSH_AFTER)
    socket.taken() shouldBe List(withFiles("unreachable"))
    opened(LIBRARY, files = StorageState.NotChecked)._2 shouldBe withFiles("unreachable")

    changed(unreachable(Reason.Refused))
    after(PUSH_AFTER)
    socket.taken() shouldBe empty

    changed(StorageState.Reachable)
    after(PUSH_AFTER)
    socket.taken() shouldBe List(withFiles("reachable"))
    elsewhere.taken() shouldBe empty
  }

  test("The end of a duplicate check is told to its Library even if the check was never shown") {

    /**
     * Setup:
     *
     * A socket on a Library and one on another. Three duplicate checks of the first Library end one after another, each too young
     * to be shown.
     *
     * Assertions:
     *
     * One frame is pushed to the first Library's socket. It lists no task and has the ID of the check that ended last, as has the
     * first frame of a new socket.
     *
     * Edge cases:
     *
     * The other Library's sockets learn of no check. An Import that ends as young pushes nothing.
     */
    def withCheck(id: Option[String]): cask.Ws.Event = {
      val check = id.fold("null")(id => s"\"$id\"")
      cask.Ws.Text(s"""{"running":0,"done":0,"total":0,"unknown":0,"classes":[],"files":"reachable","duplicate_check":$check}""")
    }
    val (socket, first) = opened(LIBRARY)
    first shouldBe withCheck(None)
    val elsewhere = socketOf(OTHER_LIBRARY)

    for id <- List("check-1", "check-2", "check-3") do
      reported(id, done = 0, total = 1, seq = 1, taskClass = TaskClass.NearDuplicate)
      reported(id, done = 1, total = 1, seq = 2, TaskState.Finished, TaskClass.NearDuplicate)
    afterShown()
    socket.taken() shouldBe List(withCheck(Some("check-3")))
    opened(LIBRARY)._2 shouldBe withCheck(Some("check-3"))
    elsewhere.taken() shouldBe empty
    opened(OTHER_LIBRARY)._2 shouldBe withCheck(None)

    reported("import", done = 0, total = 1, seq = 1)
    reported("import", done = 1, total = 1, seq = 2, TaskState.Finished)
    afterShown()
    socket.taken() shouldBe empty
  }

  test("A closed, removed or broken socket is sent nothing more, and the others are still told") {

    /**
     * Setup:
     *
     * An account with two sockets on a Library, one of them removed, and one on another Library. A second account with two
     * sockets on the first Library: the one the actor sends to first fails every send after its first frame. The first account's
     * versions are raised, then a task of each Library is shown.
     *
     * Assertions:
     *
     * The first account's sockets on both Libraries are closed with 1013 and sent no frame. The second account's socket is sent
     * the frame: the failed send neither stops the actor nor costs the other socket its frame.
     *
     * Edge cases:
     *
     * The removed socket is sent nothing, not even the close.
     */
    val mine = socketOf(LIBRARY, "first")
    val removed = socketOf(LIBRARY, "first")
    val elsewhere = socketOf(OTHER_LIBRARY, "first")
    val theirs = socketOf(LIBRARY, "second")
    system ! ProgressWsActor.AddClient(LIBRARY, "second", new BrokenSocket, admin, StorageState.Reachable)

    system ! ProgressWsActor.RemoveClient(LIBRARY, "first", removed)
    system ! ProgressWsActor.CloseAllFor("first", AccountChanges.Change.Changed)
    val task = Progress.Task(reported("task", done = 1, total = 10, seq = 1))
    reported("other", done = 1, total = 10, seq = 1, scope = TaskScope.Library(OTHER_LIBRARY))
    afterShown()

    mine.taken() shouldBe List(cask.Ws.Close(1013, "Account changed"))
    elsewhere.taken() shouldBe List(cask.Ws.Close(1013, "Account changed"))
    removed.taken() shouldBe empty
    theirs.taken() shouldBe List(told(task))
  }
}
