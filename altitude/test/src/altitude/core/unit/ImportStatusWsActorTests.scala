package altitude.core.unit

import altitude.test.TestFocus
import com.typesafe.config.ConfigFactory
import java.time.LocalDateTime
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.Behavior
import org.apache.pekko.testkit.ExplicitlyTriggeredScheduler
import org.scalatest.BeforeAndAfterEach
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*

import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

import altitude.core.Api
import altitude.core.Const
import altitude.core.actors.ImportStatusWsActor
import altitude.core.models.Import
import altitude.core.models.ImportSource
import altitude.core.service.AccountVersions

object ImportStatusWsActorTests {

  /** An actor system of `behavior` alone, whose clock the test moves with [[timePasses]] */
  def onManualClock[T](behavior: Behavior[T], name: String): ActorSystem[T] =
    ActorSystem(
      behavior,
      name,
      ConfigFactory
        .parseString("""pekko.scheduler.implementation = "org.apache.pekko.testkit.ExplicitlyTriggeredScheduler"""")
        .withFallback(ConfigFactory.load())
    )

  /** Lets `duration` pass on the clock of a system made by [[onManualClock]], which fires the timers due by then */
  def timePasses(system: ActorSystem[?], duration: FiniteDuration): Unit =
    system.classicSystem.scheduler.asInstanceOf[ExplicitlyTriggeredScheduler].timePasses(duration)

  /** A socket that keeps what it is sent, in order */
  final class Socket extends castor.Actor[cask.Ws.Event] {
    private val sent = new LinkedBlockingQueue[cask.Ws.Event]()

    override def send(event: cask.Ws.Event)(implicit fileName: sourcecode.FileName, line: sourcecode.Line): Unit =
      sent.add(event)

    override def sendAsync(event: Future[cask.Ws.Event])(implicit fileName: sourcecode.FileName, line: sourcecode.Line): Unit =
      throw new UnsupportedOperationException("The import status actor sends a socket what it has")

    /** The next event the socket was sent, failing when none comes within the wait */
    def next(): cask.Ws.Event =
      Option(sent.poll(10, TimeUnit.SECONDS)).getOrElse(throw new AssertionError("The socket was sent nothing"))

    /** Every event sent that has not been taken yet */
    def taken(): List[cask.Ws.Event] = {
      val events = new java.util.ArrayList[cask.Ws.Event]()
      sent.drainTo(events)
      events.asScala.toList
    }
  }

  /** A socket that takes the actor's greeting and fails every send after it, as one closed under the actor may */
  final class BrokenSocket extends castor.Actor[cask.Ws.Event] {
    private val sends = new AtomicInteger()

    override def send(event: cask.Ws.Event)(implicit fileName: sourcecode.FileName, line: sourcecode.Line): Unit =
      if (sends.getAndIncrement() > 0) throw new IllegalStateException("The socket is closed")

    override def sendAsync(event: Future[cask.Ws.Event])(implicit fileName: sourcecode.FileName, line: sourcecode.Line): Unit =
      throw new UnsupportedOperationException("Not used by the actor")
  }
}

/**
 * The import status actor on its own actor system whose clock the test moves (`ExplicitlyTriggeredScheduler`), with sockets that
 * keep what they are sent and a status rendered as a line of the Import's counters.
 */
@DoNotDiscover class ImportStatusWsActorTests extends funsuite.AnyFunSuite with TestFocus with BeforeAndAfterEach {
  import ImportStatusWsActorTests.BrokenSocket
  import ImportStatusWsActorTests.Socket

  private val INTERVAL: FiniteDuration = 1.second
  private val LIBRARY = "library"
  private val OTHER_LIBRARY = "other-library"

  private var system: ActorSystem[ImportStatusWsActor.Command] = scala.compiletime.uninitialized

  override def beforeEach(): Unit =
    system =
      ImportStatusWsActorTests.onManualClock(ImportStatusWsActor(render = status, pushInterval = INTERVAL), "import-status-test")

  override def afterEach(): Unit = system.terminate()

  /** What the actor pushes for an Import in these tests: its ID, its counters and whether it is closed */
  private def status(anImport: Import): String =
    s"${anImport.persistedId}: ${anImport.imported} of ${anImport.total}${if (anImport.isInProgress) "" else ", closed"}"

  private def pushed(anImport: Import): cask.Ws.Event = cask.Ws.Text(status(anImport))

  /** An upload's Import in progress, `imported` of its `total` files imported */
  private def anImport(id: String, imported: Int, total: Int): Import =
    Import(id = Some(id), source = ImportSource.Upload, imported = imported, pending = total - imported)

  private def closed(anImport: Import): Import = anImport.copy(isComplete = true, closedAt = Some(LocalDateTime.now()))

  /** A socket of the account on the Library, added to the actor and acknowledged */
  private def socketOf(repositoryId: String, userId: String = "account"): Socket = {
    val socket = new Socket
    system ! ImportStatusWsActor.AddClient(repositoryId, userId, socket)
    socket.next() shouldBe cask.Ws.Text(ImportStatusWsActor.CONNECTED)
    socket
  }

  /** Waits until the actor has handled everything sent so far, since it acknowledges a new socket only after that */
  private def settle(): Unit = socketOf("a-library-with-no-import"): Unit

  /** Lets `duration` pass on the actor system's clock, which sends the timers due by then, and waits for the actor */
  private def after(duration: FiniteDuration): Unit = {
    ImportStatusWsActorTests.timePasses(system, duration)
    settle()
  }

  private def changed(repositoryId: String, anImport: Import): Unit =
    system ! ImportStatusWsActor.ImportChanged(repositoryId, anImport)

  test("A failed socket is dropped without affecting the others") {

    /**
     * Setup:
     *
     * A socket on the Library, then a socket of the same account whose sends fail after the greeting, which the actor sends to
     * first, and another such socket on another Library. Each Library is told of a Watch folder change, then an Import of the
     * first changes.
     *
     * Assertions:
     *
     * The first socket is sent the Watch folder change and the Import's status: a failed send neither stops the actor nor costs
     * the other sockets their messages.
     */
    val socket = socketOf(LIBRARY)
    system ! ImportStatusWsActor.AddClient(LIBRARY, "account", new BrokenSocket)
    system ! ImportStatusWsActor.AddClient(OTHER_LIBRARY, "account", new BrokenSocket)
    system ! ImportStatusWsActor.WatchFoldersChanged(OTHER_LIBRARY)
    system ! ImportStatusWsActor.WatchFoldersChanged(LIBRARY)
    socket.next() shouldBe cask.Ws.Text(ImportStatusWsActor.WATCH_FOLDERS_CHANGED)

    val started = anImport("import", imported = 1, total = 4)
    changed(LIBRARY, started)
    socket.next() shouldBe pushed(started)
  }

  test("An Import's status goes only to sockets in its Library") {

    /**
     * Setup:
     *
     * Two accounts with sockets on one Library, the first with two and a third on another Library. An Import of the first Library
     * changes.
     *
     * Assertions:
     *
     * Each of the three sockets on the Import's Library is sent its status once, whichever account's it is; the other Library's
     * socket is sent nothing.
     *
     * Edge cases:
     *
     * A removed socket is sent nothing more. When the first account's versions are raised, its sockets on both Libraries are
     * closed with 1013 and sent nothing after, while the second account's socket is still told.
     */
    val mine = List(socketOf(LIBRARY, "first"), socketOf(LIBRARY, "first"))
    val theirs = socketOf(LIBRARY, "second")
    val elsewhere = socketOf(OTHER_LIBRARY, "first")

    val started = anImport("import", imported = 1, total = 4)
    changed(LIBRARY, started)
    settle()
    for (socket <- theirs :: mine) socket.taken() shouldBe List(pushed(started))
    elsewhere.taken() shouldBe empty

    system ! ImportStatusWsActor.RemoveClient(LIBRARY, "first", mine.head)
    after(INTERVAL * 2)
    val further = anImport("import", imported = 2, total = 4)
    changed(LIBRARY, further)
    settle()
    mine.head.taken() shouldBe empty
    mine.last.taken() shouldBe List(pushed(further))

    system ! ImportStatusWsActor.CloseAllFor("first", AccountVersions.Change.Bumped)
    after(INTERVAL * 2)
    val furthest = anImport("import", imported = 3, total = 4)
    changed(LIBRARY, furthest)
    settle()
    mine.last.taken() shouldBe List(cask.Ws.Close(1013, "Account changed"))
    elsewhere.taken() shouldBe List(cask.Ws.Close(1013, "Account changed"))
    theirs.taken() shouldBe List(pushed(further), pushed(furthest))
  }

  test("Watch folder changes are sent immediately and only to sockets in the same Library") {

    /**
     * Setup:
     *
     * Two accounts' sockets on a Library and one on another Library. The first Library's Watch folders change twice in a row.
     *
     * Assertions:
     *
     * Each socket of the first Library is told to reload the Watch folders twice, with no interval between. The other Library's
     * socket is sent nothing.
     */
    val first = socketOf(LIBRARY, "first")
    val second = socketOf(LIBRARY, "second")
    val elsewhere = socketOf(OTHER_LIBRARY)
    val message = cask.Ws.Text(ImportStatusWsActor.WATCH_FOLDERS_CHANGED)

    system ! ImportStatusWsActor.WatchFoldersChanged(LIBRARY)
    system ! ImportStatusWsActor.WatchFoldersChanged(LIBRARY)
    settle()

    first.taken() shouldBe List(message, message)
    second.taken() shouldBe List(message, message)
    elsewhere.taken() shouldBe empty
    ujson.read(ImportStatusWsActor.WATCH_FOLDERS_CHANGED) shouldBe ujson.Obj("watchFolders" -> true)
  }

  test("Bursts of Import updates are coalesced into the latest state per interval") {

    /**
     * Setup:
     *
     * A socket on a Library. An Import changes six times within an interval, while a second Import changes once.
     *
     * Assertions:
     *
     * Each Import's first change is pushed at once. At the interval's end the first Import is pushed once, as its last change
     * left it, and the second, unchanged since, not at all.
     *
     * Edge cases:
     *
     * Another interval with no change pushes nothing, and the change after it is pushed at once.
     */
    val socket = socketOf(LIBRARY)

    val first = anImport("first", imported = 0, total = 10)
    val second = anImport("second", imported = 0, total = 3)
    changed(LIBRARY, first)
    changed(LIBRARY, second)
    for (imported <- 1 to 5) changed(LIBRARY, anImport("first", imported, total = 10))
    settle()
    socket.taken() shouldBe List(pushed(first), pushed(second))

    after(INTERVAL / 2)
    socket.taken() shouldBe empty

    after(INTERVAL / 2)
    socket.taken() shouldBe List(pushed(anImport("first", imported = 5, total = 10)))

    after(INTERVAL * 2)
    socket.taken() shouldBe empty

    val later = anImport("first", imported = 6, total = 10)
    changed(LIBRARY, later)
    settle()
    socket.taken() shouldBe List(pushed(later))
  }

  test("Closing an Import sends its final status immediately and suppresses later updates") {

    /**
     * Setup:
     *
     * A socket on a Library. An Import of it changes twice and closes, all before an interval has passed.
     *
     * Assertions:
     *
     * The first change is pushed at once, the second is held, and the close is pushed at once in its place. The interval's end
     * pushes nothing more.
     *
     * Edge cases:
     *
     * A stale change arriving late is not pushed: neither one in progress after the close, nor one with fewer files settled than
     * the last pushed.
     */
    val socket = socketOf(LIBRARY)

    val started = anImport("import", imported = 1, total = 3)
    val done = closed(anImport("import", imported = 3, total = 3))
    changed(LIBRARY, started)
    changed(LIBRARY, anImport("import", imported = 2, total = 3))
    changed(LIBRARY, done)
    settle()
    socket.taken() shouldBe List(pushed(started), pushed(done))

    after(INTERVAL)
    socket.taken() shouldBe empty

    changed(LIBRARY, anImport("import", imported = 2, total = 3))
    after(INTERVAL * 2)
    socket.taken() shouldBe empty

    val ahead = anImport("other", imported = 2, total = 3)
    changed(LIBRARY, ahead)
    after(INTERVAL * 2)
    changed(LIBRARY, anImport("other", imported = 1, total = 3))
    after(INTERVAL * 2)
    socket.taken() shouldBe List(pushed(ahead))
  }

  test("Import status updates preserve their order when fewer files arrive than expected") {

    /**
     * Setup:
     *
     * A socket on a Library, and an upload's Import expecting 10 files, changed with 1 file, then 2 files with 1 settled, then
     * closed with those 2.
     *
     * Assertions:
     *
     * The first change is pushed at once, the second at the interval's end, and the close at once: progress goes by the files the
     * Import has, never by the number it expects.
     *
     * Edge cases:
     *
     * The first state arriving again after the second is not pushed.
     */
    val socket = socketOf(LIBRARY)
    val first = anImport("import", imported = 0, total = 1).copy(expectedFiles = Some(10))
    val second = anImport("import", imported = 1, total = 2).copy(expectedFiles = Some(10))

    changed(LIBRARY, first)
    changed(LIBRARY, second)
    changed(LIBRARY, first)
    settle()
    socket.taken() shouldBe List(pushed(first))

    after(INTERVAL)
    socket.taken() shouldBe List(pushed(second))

    val done = closed(second)
    changed(LIBRARY, done)
    settle()
    socket.taken() shouldBe List(pushed(done))
  }

  test("An Import status message escapes the Import name in its status element") {

    /**
     * Setup:
     *
     * An upload's Import in progress whose name holds markup, with files of every outcome.
     *
     * Assertions:
     *
     * Its message is JSON for `hx-ws`: the Import's status element, replacing the element of that ID, along with the Import's ID
     * and whether it is closed. The content holds the counts and the title to swap out of band, with the name's markup escaped.
     *
     * Edge cases:
     *
     * A closed Import's message says so, and its content names no files remaining.
     */
    val named = Import(
      id = Some("import"),
      source = ImportSource.Upload,
      name = Some("""<img src=x onerror="alert(1)">"""),
      pending = 1200,
      imported = 3281,
      duplicate = 308,
      unsupported = 45,
      failed = 9
    )

    val message = ujson.read(ImportStatusWsActor.statusMessage(named))
    message(Api.Field.ImportStatus.TARGET).str shouldBe s"#${Const.ImportHistory.statusId("import")}"
    message(Api.Field.ImportStatus.SWAP).str shouldBe "outerHTML"
    message(Api.Field.ImportStatus.IMPORT_ID).str shouldBe "import"
    message(Api.Field.ImportStatus.IS_CLOSED).bool shouldBe false

    val content = message(Api.Field.ImportStatus.CONTENT).str
    content should include(s"""id="${Const.ImportHistory.statusId("import")}"""")
    for (count <- List("3,281 imported", "308 already in the Library", "45 unsupported", "9 failed", "1,200 remaining"))
      content should include(count)
    content should include(s"""id="${Const.ImportHistory.titleId("import")}"""")
    content should include("hx-swap-oob")
    content should include("&lt;img src=x onerror=&quot;alert(1)&quot;&gt;")
    (content should not).include("<img")

    val finished = ujson.read(ImportStatusWsActor.statusMessage(closed(named.copy(pending = 0))))
    finished(Api.Field.ImportStatus.IS_CLOSED).bool shouldBe true
    (finished(Api.Field.ImportStatus.CONTENT).str should not).include("remaining")
  }
}
