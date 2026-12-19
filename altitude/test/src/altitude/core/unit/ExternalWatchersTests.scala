package altitude.core.unit

import altitude.test.LoggedLine
import altitude.test.StandInWatch
import ch.qos.logback.classic.Level
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import org.apache.pekko.actor.Cancellable
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.collection.mutable
import scala.concurrent.duration.*

import altitude.core.models.Repository
import altitude.core.models.WatchProblem
import altitude.core.service.scan.ExternalWatchers
import altitude.core.service.scan.ExternalWatchers.Extent
import altitude.core.service.scan.ScanPace
import altitude.core.service.scan.ScanRounds

/**
 * Which External folders' directories are watched and what becomes of it, with watches that do what the test says in place of the
 * system's, and a time that passes as the test lets it.
 */
@DoNotDiscover class ExternalWatchersTests extends AnyFunSuite {

  private val library = Repository(id = Some("library"), name = "Library", rootFolderId = "root", fileStoreType = "FS")
  private val photos = extent("/srv/photos")
  private val limit = new IOException("User limit of inotify watches reached")

  private def extent(root: String, key: Int = 1, mounts: Set[String] = Set.empty, closed: Set[String] = Set.empty): Extent =
    Extent(Path.of(root), Some(Int.box(key)), mounts, closed)

  private def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(5, Millis)))(f)

  /**
   * The watchers of a server whose time the test lets pass ([[pass]]), with the watches they have made and the scans they asked
   * for. For the watches to end, which takes threads, they wait for as long as `closeLimit` says. As the time is asked for,
   * `asked` is done first, and as a watch begins `onBegin`.
   */
  private class Server(
      isHanging: Path => Boolean = _ => false,
      followsMounts: Boolean = true,
      closeLimit: FiniteDuration = 1.minute,
      asked: => Unit = (),
      onBegin: => Unit = ()) {
    private var time = Deadline.now
    private val putOff = mutable.ListBuffer.empty[(Deadline, () => Unit)]
    private val rounds = ScanRounds("External folder", "a.setting", () => 1000.hours, () => ())
    val scans: mutable.ListBuffer[String] = mutable.ListBuffer.empty
    val watches: mutable.ListBuffer[StandInWatch] = mutable.ListBuffer.empty
    val watchers: ExternalWatchers = ExternalWatchers(
      rounds,
      look = (repository, id) => scans += s"${repository.name} $id",
      now = () => {
        asked
        time
      },
      closeLimit)

    rounds.start {
      (delay, work) =>
        putOff.synchronized(putOff += (time + delay) -> work): Unit
        Cancellable.alreadyCancelled
    }

    def start(): Unit = watchers.start {
      root =>
        val watch = new StandInWatch(root, isHanging(root), followsMounts, onBegin)
        watches += watch
        watch
    }

    /** Lets the time pass, and does what was put off until then in its order, what that puts off included */
    def pass(duration: FiniteDuration): Unit = {
      val until = time + duration
      def next(): Option[(Deadline, () => Unit)] = putOff.synchronized {
        val due = putOff.filter(_._1 <= until).minByOption(_._1)
        due.foreach(putOff -= _)
        due
      }
      Iterator.continually(next()).takeWhile(_.isDefined).flatten.foreach {
        (at, work) =>
          if (at > time) time = at
          work()
      }
      time = until
    }

    def follow(id: String, extent: Extent = photos, library: Repository = library): Unit =
      watchers.follow(id, s"External folder [$id]", library, extent)

    /** A scan that finds the directory so, and whether it has another watch begun */
    def isRenewedBy(id: String, extent: Extent = photos): Boolean = {
      val before = watches.size
      follow(id, extent)
      watches.size > before
    }

    /** An External folder whose directory is watched, with the scan made that its beginning asks for */
    def watching(id: String, extent: Extent = photos): StandInWatch = {
      follow(id, extent)
      val watch = watches.last
      watch.begins()
      pass(ScanPace.QUIET)
      watch
    }
  }

  test("A directory that a scan has walked is watched from then on, and its changes start a scan of its External folder") {

    /**
     * Setup:
     *
     * A server that has not started its watches, and an External folder that a scan has walked. Then one that has, with two
     * Libraries that have an External folder each on one directory.
     *
     * Assertions:
     *
     * Before the start nothing is watched. After it each of the two has a watch of its own. Soon after the directory of one is
     * registered, a scan of that one starts, for what changed before that. Then a change that its watch tells starts another, 2
     * seconds later, and one that the other's tells one of the other. A scan that finds the directory as it is watched makes no
     * new watch.
     *
     * Edge cases:
     *
     * A change that comes before the directory is wholly registered starts a scan as well.
     */
    val server = new Server()
    import server.*
    follow("a")
    watches shouldBe empty

    start()
    follow("a")
    val ofA = watches.head
    // Before B is followed, whose watch could otherwise take the turn to register first and keep it
    ofA.begins()
    follow("b", library = library.copy(id = Some("other"), name = "Other"))
    watches.map(_.root).toList shouldBe List.fill(2)(photos.root)
    val ofB = watches.last
    pass(ScanPace.QUIET)
    scans.toList shouldBe List("Library a")

    ofA.changed()
    pass(1.second)
    scans should have size 1
    pass(1.second)
    scans.toList shouldBe List("Library a", "Library a")
    ofB.changed()
    pass(2.seconds)
    scans.last shouldBe "Other b"

    for (_ <- 1 to 3) follow("a")
    watches should have size 2
    watchers.ids shouldBe Set("a", "b")
    server.watchers.stop()
  }

  test("A watch ends with what it was begun for, and what it told before starts no scan any more") {

    /**
     * Setup:
     *
     * Two External folders that are watched. The directory of one changes, and the External folder is dropped before the scan of
     * that is due, as by a pause. Then it is followed again.
     *
     * Assertions:
     *
     * The watch of the dropped one is closed, and no scan starts of it, whether its watch tells another change or not. The other
     * is watched still. Followed again it has a new watch, whose beginning starts a scan.
     *
     * Edge cases:
     *
     * One that is not watched can be dropped too.
     */
    val server = new Server()
    import server.*
    start()
    val (first, other) = (watching("a"), watching("b"))
    scans.clear()

    first.changed()
    watchers.drop("a")
    eventually(first.isClosed shouldBe true)
    first.changed()
    pass(1.hour)
    scans shouldBe empty
    other.isClosed shouldBe false
    watchers.ids shouldBe Set("b")
    watchers.drop("nothing")

    watching("a") should not be first
    scans.toList shouldBe List("Library a")
    watchers.stop()
  }

  test("A directory is watched anew where a scan finds another than is watched, or a watch that may have missed one") {

    /**
     * Setup:
     *
     * A watched External folder whose scans find, one after another: a directory at another path, as where a link above it leads
     * elsewhere; another directory at the same path; a volume mounted in it; and one that could not be looked into before and can
     * now. Then the watch loses events, and the next one ends by itself.
     *
     * Assertions:
     *
     * Each of these takes a new watch, which begins once the one before it has ended. One that loses events or ends asks for a
     * scan, as a change does, and stays until that has walked the directory.
     *
     * Edge cases:
     *
     * Once a new watch has begun in the place of another, it asks for a scan as a change does, and has to wait for its turn: a
     * directory whose events are always lost would else be scanned without end.
     */
    val server = new Server()
    import server.*
    start()
    val found = List(
      extent("/srv/photos", closed = Set("Private")),
      extent("/mnt/photos", closed = Set("Private")),
      extent("/mnt/photos", key = 2, closed = Set("Private")),
      extent("/mnt/photos", key = 2, mounts = Set("Card"), closed = Set("Private")),
      extent("/mnt/photos", key = 2, mounts = Set("Card"))
    )
    for (extent <- found) {
      follow("a", extent)
      watches.last.begins()
      watches.init.forall(_.isClosed) shouldBe true
    }
    watches should have size 5
    pass(1.hour)
    scans.clear()

    watches.last.tell(_.lost())
    pass(ScanPace.QUIET)
    scans should have size 1
    watches should have size 5
    follow("a", found.last)
    watches should have size 6
    watches.last.begins()
    pass(ScanPace.QUIET)
    scans should have size 1
    pass(ScanPace.FIRST_GAP)
    scans should have size 2

    pass(1.hour)
    watches.last.letGo()
    eventually {
      pass(ScanPace.QUIET)
      scans should have size 3
    }
    watchers.problemOf("a") shouldBe None
    follow("a", found.last)
    watches should have size 7
    watchers.stop()
  }

  test("Where a directory cannot be watched, that is told with why, its scans go on, and it is tried again after an hour") {

    /**
     * Setup:
     *
     * An External folder whose watch fails as Linux has no more watches for the server, whose next fails for another reason, and
     * whose third begins and fails later.
     *
     * Assertions:
     *
     * Each failure is the External folder's problem from then on, and ends nothing but the watch. The scans of the next hour make
     * no other, since each try takes what the system has left, and the first after it does. Once one begins, there is no problem.
     * What came as it failed later is for a scan to find, which it asks for.
     *
     * Edge cases:
     *
     * A library that cannot be loaded, which is an error and no exception, is a failure like any. An External folder that was
     * dropped is tried at once, as its path or the directory may be another.
     */
    val server = new Server()
    import server.*
    start()
    follow("a")
    watchers.problemOf("a") shouldBe None
    watches.last.fail(limit)
    eventually(watchers.problemOf("a") shouldBe Some(WatchProblem.AtLimit))
    pass(59.minutes)
    follow("a")
    watches should have size 1

    pass(1.minute)
    follow("a")
    watches should have size 2
    watches.last.fail(new UnsatisfiedLinkError("no jnidispatch"))
    eventually(watchers.problemOf("a") shouldBe Some(WatchProblem.Other))

    watchers.drop("a")
    val third = watching("a")
    watchers.problemOf("a") shouldBe None
    scans.clear()
    third.fail(new IOException("The disk does not answer"))
    eventually(watchers.problemOf("a") shouldBe Some(WatchProblem.Other))
    eventually {
      pass(ScanPace.QUIET)
      scans should have size 1
    }
    watchers.stop()
  }

  test("A directory that takes long to register is told of as not watched until it is") {

    /**
     * Setup:
     *
     * An External folder whose directories take over a minute to register.
     *
     * Assertions:
     *
     * Within the minute nothing is said. After it the External folder is one that is not watched yet. Scans that follow leave the
     * watch alone, however long it takes. Once the last directory is registered there is no problem any more, and a scan starts.
     */
    val server = new Server()
    import server.*
    start()
    follow("a")
    pass(59.seconds)
    watchers.problemOf("a") shouldBe None
    pass(1.second)
    watchers.problemOf("a") shouldBe Some(WatchProblem.Slow)
    pass(5.hours)
    follow("a")
    watches should have size 1
    watches.last.begins()
    watchers.problemOf("a") shouldBe None
    pass(ScanPace.QUIET)
    scans should have size 1
    watchers.stop()
  }

  test("A watch that begins as it is about to be told of as slow is one that works") {

    /**
     * Setup:
     *
     * An External folder whose last directory is registered at the very moment at which the minute is over: as the server asks
     * for the time, to say since when the directory is not watched.
     *
     * Assertions:
     *
     * It is watched, and has no problem, however long that goes on.
     */
    var isAtTheMoment = false
    lazy val server: Server = new Server(asked = if (isAtTheMoment) {
      isAtTheMoment = false
      server.watches.last.begins()
    })
    import server.*
    start()
    follow("a")
    pass(59.seconds)
    isAtTheMoment = true
    pass(1.second)
    // Where the time was not asked for
    if (isAtTheMoment) watches.last.begins()
    watchers.problemOf("a") shouldBe None
    pass(5.hours)
    isRenewedBy("a") shouldBe false
    watchers.problemOf("a") shouldBe None
    watchers.stop()
  }

  test("A directory that a watch does not see into has another begun once a scan could list it, and none before") {

    /**
     * Setup:
     *
     * An External folder that is watched, to which a directory comes that the server may not list, as one that another user
     * copies there is until the end of that. Then one whose first watch could not list a directory which the scan before it had.
     *
     * Assertions:
     *
     * A scan that could list the directory has the External folder watched anew. After that its scans leave the watch alone.
     *
     * Edge cases:
     *
     * A directory that stays closed takes one new watch, as the first scan finds it so, and none after that. Neither does one
     * whose path is too long for a scan to say that it is closed. One that closes and opens again later takes one each time.
     */
    val server = new Server()
    import server.*
    start()
    val first = watching("a")
    first.hides("Card")
    isRenewedBy("a") shouldBe true
    watches.last.begins()
    for (_ <- 1 to 3) isRenewedBy("a") shouldBe false

    val closed = extent("/srv/photos", closed = Set("Card"))
    watches.last.hides("Card")
    isRenewedBy("a", closed) shouldBe true
    watches.last.hides("Card")
    watches.last.begins()
    for (_ <- 1 to 3) {
      pass(1.hour)
      isRenewedBy("a", closed) shouldBe false
    }
    isRenewedBy("a") shouldBe true
    watches.last.hides(List.fill(20)("a-long-name-" * 20).mkString("/"))
    watches.last.begins()
    pass(1.hour)
    isRenewedBy("a") shouldBe false

    follow("b")
    watches.last.hides("Card")
    watches.last.begins()
    isRenewedBy("b") shouldBe true
    watches.last.begins()
    isRenewedBy("b") shouldBe false
    watchers.stop()
  }

  test("Where volumes are mounted in the directory, a watch that may lose them is begun anew once an hour, and no other is") {

    /**
     * Setup:
     *
     * An External folder with a volume mounted in its directory and one with none, on a system whose watch ends for a volume that
     * is unmounted, as Linux' does, and on one that tells by the path. Scans find the volume there each time, as where it was
     * unmounted and mounted again between two of them.
     *
     * Assertions:
     *
     * On the first system the scan after an hour has the directory with the volume watched anew, the scans before it and after it
     * do not, and so on with each hour. The directory without a volume, and either one on the other system, has one watch all the
     * while.
     */
    for (followsMounts <- List(false, true)) withClue(s"follows mounts: $followsMounts: ") {
      val server = new Server(followsMounts = followsMounts)
      import server.*
      start()
      val withCard = extent("/srv/photos", mounts = Set("Card"))
      watching("a", withCard)
      watching("b")
      for (_ <- 1 to 3) {
        pass(59.minutes)
        (isRenewedBy("a", withCard), isRenewedBy("b")) shouldBe (false, false)
        pass(1.minute)
        (isRenewedBy("a", withCard), isRenewedBy("b")) shouldBe (!followsMounts, false)
        if (!followsMounts) watches.last.begins()
      }
      watchers.stop()
    }
  }

  test("A directory that the system has no watch left for costs the others of the External folder nothing, and is told of") {

    /**
     * Setup:
     *
     * An External folder that is watched as the system has no watch left, and to which two directories come then. An hour later
     * it is still so, and an hour after that it is not. Another one whose directory has never been watched meets the limit at
     * once, and a third has a directory that cannot be watched for another reason.
     *
     * Assertions:
     *
     * The watch goes on without the two directories, tells of changes as before, and its problem is that a part is not watched.
     * The scans of the next hour leave it alone. The one after that has a new one begun, which keeps what it gets, as that is
     * what the one before it had, also where another is begun in its place before it watches. Once the system has enough, there
     * is no problem any more. It is logged as a warning once.
     *
     * Edge cases:
     *
     * The directory that was not watched before gives back what it has, so it does not take the last watches of the system. The
     * third is watched but for that directory, also from the first time on.
     */
    val server = new Server()
    import server.*
    start()
    val lines = LoggedLine.during {
      val first = watching("a")
      scans.clear()
      for (_ <- 1 to 2) first.refuses(limit) shouldBe true
      watchers.problemOf("a") shouldBe Some(WatchProblem.PartlyAtLimit)
      pass(1.minute)
      first.changed()
      pass(ScanPace.QUIET)
      scans should have size 1
      first.isClosed shouldBe false

      pass(58.minutes)
      isRenewedBy("a") shouldBe false
      pass(1.minute)
      isRenewedBy("a") shouldBe true
      isRenewedBy("a", photos.copy(key = None)) shouldBe true
      isRenewedBy("a") shouldBe true
      watches.last.refuses(limit) shouldBe true
      watches.last.begins()
      watchers.problemOf("a") shouldBe Some(WatchProblem.PartlyAtLimit)
      pass(59.minutes)
      isRenewedBy("a") shouldBe false
      pass(1.minute)
      isRenewedBy("a") shouldBe true
      watches.last.begins()
      watchers.problemOf("a") shouldBe None
      pass(2.hours)
      isRenewedBy("a") shouldBe false
    }
    lines.count(_.level == Level.WARN) shouldBe 1

    follow("b")
    watches.last.refuses(limit) shouldBe false
    watches.last.fail(limit)
    eventually(watchers.problemOf("b") shouldBe Some(WatchProblem.AtLimit))

    follow("c")
    watches.last.refuses(new AccessDeniedException("/srv/photos/System")) shouldBe true
    watches.last.begins()
    watchers.problemOf("c") shouldBe Some(WatchProblem.Partly)
    watchers.stop()
  }

  test(
    "One External folder after another is registered, and a watch that is to be replaced watches until it is the other's turn") {

    /**
     * Setup:
     *
     * Three External folders whose first scans end at once, as after a start of the server. Each of them is registered in the
     * end. Then one that has no watch yet is being registered as a scan finds another volume in the directory of one that has.
     *
     * Assertions:
     *
     * No two are registered at once, so that at the limit of the system none takes what another is about to have or has just
     * given back. The watch that is to be replaced goes on until the new one has its turn: a change that it tells starts a scan.
     * Then it ends, and the new one begins.
     *
     * Edge cases:
     *
     * One whose directories take over 10 seconds to register, as where the directory hangs, keeps no other from its turn for
     * longer. One that is dropped while it waits for its turn is never begun.
     */
    val (atOnce, most) = (AtomicInteger(0), AtomicInteger(0))
    val server = new Server(onBegin = most.accumulateAndGet(atOnce.incrementAndGet(), _ max _): Unit)
    import server.*
    def begin(watch: StandInWatch): Unit = {
      eventually(watch.hasBegun shouldBe true)
      atOnce.decrementAndGet()
      watch.begins()
    }
    start()
    for (id <- List("a", "b", "c")) follow(id)
    var left = watches.toList
    while (left.nonEmpty) {
      eventually(left.exists(_.hasBegun) shouldBe true)
      val (one, others) = left.partition(_.hasBegun)
      one should have size 1
      begin(one.head)
      left = others
    }
    most.get shouldBe 1
    pass(1.hour)
    scans.clear()

    val ofA = watches.head
    follow("d")
    val ofD = watches.last
    eventually(ofD.hasBegun shouldBe true)
    isRenewedBy("a", extent("/srv/photos", mounts = Set("Card"))) shouldBe true
    ofA.changed()
    pass(ScanPace.QUIET)
    scans.toList shouldBe List("Library a")
    (ofA.isClosed, watches.last.hasBegun) shouldBe (false, false)
    begin(ofD)
    begin(watches.last)
    ofA.isClosed shouldBe true
    most.get shouldBe 1

    follow("hanging")
    eventually(watches.last.hasBegun shouldBe true)
    follow("e")
    val ofE = watches.last
    follow("f")
    val ofF = watches.last
    watchers.drop("e")
    eventually(ofE.isClosed shouldBe true)
    pass(ExternalWatchers.TURN)
    eventually(ofF.hasBegun shouldBe true)
    ofE.hasBegun shouldBe false
    watchers.stop()
  }

  test("The log calls an External folder by the name it has now") {

    /**
     * Setup:
     *
     * An External folder that is watched, whose name is edited then. A scan follows, and its watch fails after that.
     *
     * Assertions:
     *
     * The warning has the new name.
     */
    val server = new Server()
    import server.*
    start()
    val lines = LoggedLine.capturing {
      lines =>
        watching("a")
        watchers.follow("a", "External folder [a] \"Scans of 2026\"", library, photos)
        watches.last.fail(new IOException("The disk does not answer"))
        eventually(lines().filter(_.level == Level.WARN) should have size 1)
        lines().filter(_.level == Level.WARN)
    }
    lines.head.message should startWith("External folder [a] \"Scans of 2026\"")
    watchers.stop()
  }

  test("A watch that does not end is waited for by nobody, and none is begun beside it") {

    /**
     * Setup:
     *
     * A server that waits for no more than a moment for a watch to end. Two of its External folders have watches that do not, as
     * on a mount whose server is gone, and one has one that does.
     *
     * Assertions:
     *
     * While the watch of the one hangs, no other is begun of its directory, and it says so. Led to another directory, it has a
     * watch there. Once the hanging one has ended, the directory has a watch again. Neither a drop nor the stop waits for those
     * that hang: each has returned while they do.
     *
     * Edge cases:
     *
     * A watch that hangs only as another is to take its place, since a scan found other volumes there, has that one not begun
     * either. After the stop nothing is watched any more.
     */
    @volatile var isAway = true
    val server = new Server(isHanging = root => isAway && root != Path.of("/srv/other"), closeLimit = 10.millis)
    import server.*
    start()
    val hanging = watching("a")
    watchers.drop("a")
    eventually(hanging.isClosed shouldBe true)
    hanging.hasEnded shouldBe false

    follow("a")
    eventually(watchers.problemOf("a") shouldBe Some(WatchProblem.Other))
    watches.last.hasBegun shouldBe false
    val replaced = watching("f")
    follow("f", extent("/srv/photos", mounts = Set("usb")))
    eventually(watchers.problemOf("f") shouldBe Some(WatchProblem.Other))
    watches.last.hasBegun shouldBe false
    eventually(replaced.isClosed shouldBe true)

    watching("a", extent("/srv/other"))
    watchers.problemOf("a") shouldBe None

    isAway = false
    hanging.letGo()
    replaced.letGo()
    // Its threads take a moment to end, which is more than the server may wait for
    eventually {
      watchers.drop("a")
      follow("a")
      eventually((watches.last.hasBegun || watchers.problemOf("a").isDefined) shouldBe true)
      watchers.problemOf("a") shouldBe None
    }
    watches.last.begins()
    isAway = true
    val all = List("b", "c").map(watching(_)) :+ watching("d", extent("/srv/other"))
    watchers.stop()
    all.take(2).map(_.hasEnded) shouldBe List(false, false)
    eventually(all.last.hasEnded shouldBe true)
    eventually(watches.forall(_.isClosed) shouldBe true)
    val before = watches.size
    follow("e")
    watchers.ids shouldBe empty
    watches should have size before
    watches.foreach(_.letGo())
  }

  test("A watch that takes a moment to end is waited for by the one that is to take its place") {

    /**
     * Setup:
     *
     * An External folder whose watch does not end as it is closed, until the test lets it. A scan has found another volume there.
     *
     * Assertions:
     *
     * As the other watch begins, the first has ended. There is no problem.
     */
    @volatile var slow = Option.empty[StandInWatch]
    @volatile var hadEnded = Option.empty[Boolean]
    val server = new Server(isHanging = _ => true, onBegin = hadEnded = slow.map(_.hasEnded))
    import server.*
    start()
    slow = Some(watching("g"))
    follow("g", extent("/srv/photos", mounts = Set("usb")))
    eventually(slow.get.isClosed shouldBe true)
    hadEnded shouldBe None
    slow.get.letGo()
    watches.last.begins()
    hadEnded shouldBe Some(true)
    watchers.problemOf("g") shouldBe None
    watches.foreach(_.letGo())
    watchers.stop()
  }
}
