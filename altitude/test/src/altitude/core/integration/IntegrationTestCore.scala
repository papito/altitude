package altitude.core.integration

import altitude.test.{
  IntegrationTestUtil,
  ModelSwitch,
  SwitchableDescribeEmbedder,
  SwitchableFileStores,
  SwitchableSceneEmbedder,
  TestAltitudeApp,
  TestContext,
  TestFocus
}
import java.sql.SQLException
import java.util.HexFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.{ ConcurrentLinkedQueue, CountDownLatch, TimeUnit }
import java.util.concurrent.atomic.AtomicReference
import org.apache.commons.dbutils.QueryRunner
import org.apache.commons.dbutils.handlers.MapListHandler
import org.apache.pekko.actor.typed.Scheduler
import org.apache.pekko.util.Timeout
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import org.scalatest.*
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.shouldBe
import org.scalatest.time.{ Millis, Seconds, Span }
import org.slf4j.{ Logger, LoggerFactory }

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.language.implicitConversions

import altitude.core.*
import altitude.core.dao.sqlite.SqliteOverrides
import altitude.core.models.*
import altitude.core.service.AccountChanges
import altitude.core.util.SortKey

abstract class IntegrationTestCore
  extends funsuite.AnyFunSuite
  with AltitudeTestApp
  with BeforeAndAfter
  with BeforeAndAfterEach
  with BeforeAndAfterAll
  with OptionValues
  with TestFocus {
  final protected val log: Logger = LoggerFactory.getLogger(getClass)

  var testContext: TestContext = new TestContext(testApp)

  implicit val scheduler: Scheduler = testApp.actorSystem.scheduler
  implicit val timeout: Timeout = 3.seconds

  def query(sql: String, values: Any*): List[Map[String, AnyRef]] = {
    val res =
      new QueryRunner()
        .query(RequestContext.getConn, sql, new MapListHandler(), values.map(_.asInstanceOf[Object])*)
        .asScala
        .toList

    res.map(_.asScala.toMap[String, AnyRef])
  }

  def update(sql: String, values: Any*): Unit = {
    new QueryRunner().update(RequestContext.getConn, sql, values.map(_.asInstanceOf[Object])*)
  }

  /** A timestamp in the engine's storage form; SQLite's is the canonical text every writer must produce */
  def getSqlDateTime(t: java.sql.Timestamp): Any = {
    testApp.dataSourceType match {
      case Const.DbEngineName.POSTGRES => t
      case Const.DbEngineName.SQLITE => t.toLocalDateTime.format(SqliteOverrides.DATETIME_FORMATTER)
      case _ => throw new IllegalArgumentException("Unsupported data source type")
    }
  }

  /**
   * Whether the suite's tests run the real Scene models. When off, a fixture import carries no Scene embedding, so its frames
   * pair by hash only, saving about 0.75 s per import. The models open when the switch is first turned on, so one that fails to
   * open fails the suite or test with its own error.
   */
  protected def usesSceneModels: Boolean = false

  /** The test instance's Scene embedder, which the test bundles build switched off (`TestAltitudeApp.build`) */
  private def sceneModels: SwitchableSceneEmbedder = testApp.sceneEmbedder match {
    case switchable: SwitchableSceneEmbedder => switchable
    case other =>
      throw new IllegalStateException(
        s"The test instance's Scene embedder is a ${other.getClass.getName}, which cannot be switched: build the instance with " +
          "TestAltitudeApp.build")
  }

  /**
   * Whether the suite's tests embed descriptions with the real SigLIP 2 text tower. When off, a description has no embedding. The
   * tower opens on the first description embedded with the switch on.
   */
  protected def usesDescribeModel: Boolean = false

  /** The test instance's Describe embedder, which the test bundles build switched off (`TestAltitudeApp.build`) */
  private def describeModel: SwitchableDescribeEmbedder = testApp.describeEmbedder match {
    case switchable: SwitchableDescribeEmbedder => switchable
    case other =>
      throw new IllegalStateException(
        s"The test instance's Describe embedder is a ${other.getClass.getName}, which cannot be switched: build the instance " +
          "with TestAltitudeApp.build")
  }

  /** The test instance's file stores, by which a test cuts its Object store off or answers for it */
  protected def fileStores: SwitchableFileStores = TestAltitudeApp.fileStoresOf(testApp)

  // The suites of a bundle run one after another, so the switches set here affect only this suite until afterAll turns them
  // off
  override def beforeAll(): Unit = {
    if (usesSceneModels) sceneModels.turnOn() else sceneModels.turnOff()
    if (usesDescribeModel) describeModel.turnOn() else describeModel.turnOff()
    super.beforeAll()
  }

  override def afterAll(): Unit = {
    try super.afterAll()
    finally {
      sceneModels.turnOff()
      describeModel.turnOff()
    }
  }

  /** Runs `f` with the real Scene models on, for one test of a suite that leaves them off, and puts the switch back as it was */
  def withSceneModels[T](f: => T): T = withSwitchOn(sceneModels)(f)

  /** Runs `f` with the Scene embedder refusing every image as a closed one does, as during a stop whose drain timed out */
  def withSceneEmbedderClosed[T](f: => T): T = sceneModels.closedWhile(f)

  /** Runs `f` with the real Describe model on, for one test of a suite that leaves it off, and puts the switch back as it was */
  def withDescribeModel[T](f: => T): T = withSwitchOn(describeModel)(f)

  private def withSwitchOn[T](switch: ModelSwitch)(f: => T): T = {
    val was = switch.on
    switch.turnOn()
    try f
    finally if (!was) switch.turnOff()
  }

  override def beforeEach(): Unit = {
    testApp.clearState()
    testApp.isInitialized = false
    testContext = new TestContext(testApp)

    // A bundle's database keeps every test's accounts, and a new Library grants each account whose new-Library switch is on, so
    // no switch outlives its test. Every test starts on an instance not yet set up, in the database as in memory, so a test of
    // Setup is not refused for an earlier test's.
    //
    // No earlier test's asset waits for its duplicate check, or a check of every Library (the daily tasks, Triage turned on for
    // all) would go through them all while later tests run.
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
      testApp.service.nearDuplicateCheck.isIdle shouldBe true
    }
    testApp.txManager.withTransaction {
      new QueryRunner().update(RequestContext.getConn, "UPDATE account SET grants_new_libraries = ?", Boolean.box(false))
      update("UPDATE asset SET needs_duplicate_check = FALSE WHERE needs_duplicate_check = TRUE")
      testApp.DAO.systemMetadata.setUninitialized()
    }

    // One repository and one account (a User with no grant), since every asset has an owner
    testContext.persistRepository()
    // Every Permission, as an Admin's request has; a test of a rule that reads them narrows them with
    // `RequestContext.permissions.withValue`
    RequestContext.permissions.value = Permissions.all

    // nuke the data dir tree
    IntegrationTestUtil.createFileStoreDir(testApp)
  }

  /**
   * The IDs among more unknown ones than a PostgreSQL statement takes parameters for (65,535): a selection that only a statement
   * binding its ID set as one value can run
   */
  def amongManyUnknownIds(ids: Set[String]): Set[String] =
    ids ++ (1 to 70000).map(n => f"unknown-$n%028d")

  /**
   * Replaces the repository's `files` directory, or another `directory` of its store, with a plain file, so storing any file
   * there fails
   */
  def breakFileStore(repository: Repository, directory: String = Const.DataStore.FILES): Unit = {
    val files = java.nio.file.Paths.get(testApp.dataPath, Const.DataStore.REPOSITORIES, repository.persistedId, directory)
    org.apache.commons.io.FileUtils.deleteDirectory(files.toFile)
    java.nio.file.Files.createDirectories(files.getParent)
    java.nio.file.Files.createFile(files): Unit
  }

  /** Puts the directory of the repository's store back after [[breakFileStore]] */
  def restoreFileStore(repository: Repository, directory: String = Const.DataStore.FILES): Unit =
    java.nio.file.Files
      .delete(java.nio.file.Paths.get(testApp.dataPath, Const.DataStore.REPOSITORIES, repository.persistedId, directory))

  /** What a move did, but for the change that its Undo takes back, which is `UndoServiceTests`' */
  protected def toldOf(move: MoveResult): (Folder, Set[String], RestoreResult, Set[String]) =
    (move.destination, move.moved, move.fromTrash, move.external)

  def switchContextUser(user: User): Unit = {
    testApp.service.user.switchContextToUser(user)
  }

  def switchContextRepo(repository: Repository): Unit = {
    testApp.service.repository.switchContextToRepository(repository)
  }

  /**
   * Moves the assets into the folder, out of the Trash too, and then sorts them out of triage: a fixture's sorted assets in a
   * folder of the test's choosing, which a sort alone never picks
   */
  def sortIntoFolder(assetIds: Set[String], folderId: String): Unit = {
    testApp.service.library.moveAssetsToFolder(assetIds, folderId): Unit
    testApp.service.triage.sortAssets(assetIds): Unit
  }

  /**
   * Starts `f` on a thread of its own, under the test thread's repository, account, Permissions and grants as they are now (a
   * thread inherits none of them) but outside its transaction. Returns the thread and what `f` threw, which is set by the time
   * the thread is joined.
   */
  protected def onAnotherThread(f: => Unit): (Thread, AtomicReference[Option[Throwable]]) = {
    val failure = new AtomicReference[Option[Throwable]](None)
    val inContext = underThisContext(f)
    val thread = new Thread(
      () =>
        try inContext()
        catch { case ex: Throwable => failure.set(Some(ex)) })
    thread.start()
    (thread, failure)
  }

  /** `f`, to run on another thread under this thread's repository, account, Permissions and grants as they are now */
  def underThisContext[T](f: => T): () => T = {
    val (repository, account) = (RequestContext.repository.value, RequestContext.account.value)
    val (permissions, grants) = (RequestContext.permissions.value, RequestContext.grants.value)
    () =>
      RequestContext.repository.withValue(repository) {
        RequestContext.account.withValue(account) {
          RequestContext.permissions.withValue(permissions)(RequestContext.grants.withValue(grants)(f))
        }
      }
  }

  /**
   * How long a test waits for a thread it started, or a holder for its release, before it fails rather than hanging: the test
   * database's `lock_timeout` is 0, so a lock wait never ends by itself
   */
  val THREAD_WAIT_SECONDS = 60

  /** The changes to accounts that are told of while `f` runs (`AccountChanges`), as account ID to change, in order */
  def accountChangesDuring(f: => Any): List[(String, AccountChanges.Change)] = {
    val told = new ConcurrentLinkedQueue[(String, AccountChanges.Change)]()
    testApp.service.accountChanges.onChange((accountId, change) => told.add(accountId -> change): Unit)
    val _ = f
    told.asScala.toList
  }

  /** Waits for the thread to end, failing the test when it still runs after [[THREAD_WAIT_SECONDS]] */
  def joined(thread: Thread): Unit = {
    thread.join(THREAD_WAIT_SECONDS * 1000L)
    withClue(s"${thread.getName} still runs: ")(thread.isAlive shouldBe false)
  }

  /**
   * Holds the caller's transaction open until `release` is counted down, failing the holder (so the test) when it is not by
   * [[THREAD_WAIT_SECONDS]]: a holder that let go on its own would commit before the writers it holds off, and the test would
   * pass without the interleaving it names
   */
  def holdUntil(release: CountDownLatch): Unit =
    if (!release.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS))
      throw new IllegalStateException(s"The holder was not released within $THREAD_WAIT_SECONDS seconds")

  /**
   * Deletes the row of every External folder there is, while its folders and its assets stay as their Library's own: a
   * Recoverable asset as one marked for purging, with no row of where its file was, as only an External asset is recoverable. The
   * rows are written before those of the folders, as when the app deletes a removed one (**Lock order** in
   * `docs/concurrency.md`): a test that removes one may leave the purge queue about to do that.
   */
  protected def forgetExternalFolders(): Unit = testApp.txManager.withTransaction {
    update("UPDATE external_folder SET is_paused = is_paused")
    update("UPDATE folder SET external_folder_id = NULL WHERE external_folder_id IS NOT NULL")
    update("UPDATE asset SET external_folder_id = NULL, is_recoverable = FALSE WHERE external_folder_id IS NOT NULL")
    update("DELETE FROM recoverable_asset")
    update("DELETE FROM external_folder")
  }

  /**
   * Runs `first` and `second` on threads of their own, each in its transaction, `first` holding its open until `second` waits on
   * it: for a row lock on PostgreSQL (seen by the holder's backend PID), for the one write connection on SQLite (a thread parked
   * in the pool).
   */
  def contend(first: => Unit, second: => Unit): Unit = contendOutside(first)(testApp.txManager.withTransaction(second))

  /** [[contend]] for a second that opens its transactions itself, as work does that also writes files */
  def contendOutside(first: => Unit)(second: => Unit): Unit = {
    val isPostgres = testApp.dataSourceType == Const.DbEngineName.POSTGRES
    val holding = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val holderPid = new AtomicReference[AnyRef]()
    var secondThread: Option[Thread] = None

    val (firstThread, firstFailure) = onAnotherThread {
      testApp.txManager.withTransaction {
        first
        if (isPostgres) holderPid.set(backendPid())
        holding.countDown()
        holdUntil(release)
      }
    }

    try {
      // A first that failed never holds: its failure is the reason, where the timeout alone would say nothing
      val held = holding.await(30, TimeUnit.SECONDS)
      firstFailure.get.foreach(throw _)
      held shouldBe true

      val (thread, secondFailure) = onAnotherThread(second)
      secondThread = Some(thread)

      def secondIsWaiting: Boolean =
        if (isPostgres) backendsWaitingOn(holderPid.get) > 0
        else thread.getState == Thread.State.TIMED_WAITING || thread.getState == Thread.State.WAITING

      Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
        // If the second failed before it waited, its failure is the reason
        if (!thread.isAlive) secondFailure.get.foreach(throw _)
        secondIsWaiting shouldBe true
      }
      release.countDown()
      joined(thread)
      secondFailure.get.foreach(throw _)
    } finally {
      release.countDown()
      secondThread.foreach(_.join(THREAD_WAIT_SECONDS * 1000L))
      firstThread.join(THREAD_WAIT_SECONDS * 1000L)
    }
    withClue("The first still runs: ")(firstThread.isAlive shouldBe false)
    firstFailure.get.foreach(throw _)
  }

  /** A failed statement of a deadlock's victim, as the PostgreSQL driver reports it */
  def deadlock: SQLException = new SQLException("Statement failed", new SQLException("deadlock detected", "40P01"))

  /** A new asset in two albums and at a Location; [[delete]] deletes one of the `kind`, "album" or "Location" */
  final class InAlbumsAndLocation(kind: String) {
    val id: String = testContext.insertAsset().persistedId
    private val albums =
      List.fill(2)(testApp.service.album.addAssetsToNewAlbum(s"Album ${UUID.randomUUID()}", Set(id)).album.persistedId)
    private val location = testApp.service.location.addLocation(s"Place ${UUID.randomUUID()}", 1, 2).persistedId
    testApp.service.location.setLocation(location, Set(id))
    private val gone = if (kind == "album") albums.head else location

    /** The albums and Locations that [[delete]] leaves */
    val left: Set[String] = (location :: albums).toSet - gone

    def delete(): Unit =
      if (kind == "album") testApp.service.album.delete(gone): Unit else testApp.service.location.delete(gone): Unit

    /** The albums and Locations that hold the asset now */
    def holding: Set[String] =
      testApp.service.album.getMemberships(Set(id)).keySet ++ testApp.service.location.getMemberships(Set(id)).keySet
  }

  /**
   * A writer of [[whileHolding]] that must end before the holder lets go, waiting on no lock: one whose fix lets it through,
   * where without the fix it would wait. Any other writer must wait.
   */
  final class Ends(writer: () => Unit) extends (() => Unit) {
    def apply(): Unit = writer()
  }

  /** `writer`, as a writer of [[whileHolding]] that must end without waiting on a lock ([[Ends]]) */
  def ends(writer: => Unit): () => Unit = new Ends(() => writer)

  /**
   * On PostgreSQL, an interleaving of more writers than [[contend]] takes: runs `first` in a transaction of its own and holds it
   * open, then starts each of `writers` in order, each on a thread of its own in a transaction of its own, once the one before
   * waits on a lock, or has ended when it is one that [[ends]]. A writer that ends without waiting, or one that [[ends]] and
   * still runs after 30 seconds, fails the test, so the interleaving the test names is the one it ran. Then lets `first` commit,
   * waits for every writer and rethrows the first failure.
   */
  def whileHolding(first: => Unit)(writers: (() => Unit)*): Unit = {
    require(testApp.dataSourceType == Const.DbEngineName.POSTGRES, "Row locks to wait on are PostgreSQL's")
    require(writers.headOption.exists(!_.isInstanceOf[Ends]), "The first writer waits on the holder")
    val holding = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val started = scala.collection.mutable.ListBuffer[(Thread, AtomicReference[Option[Throwable]])]()

    val (holder, holderFailure) = onAnotherThread {
      testApp.txManager.withTransaction {
        first
        holding.countDown()
        holdUntil(release)
      }
    }

    try {
      val held = holding.await(30, TimeUnit.SECONDS)
      holderFailure.get.foreach(throw _)
      held shouldBe true

      writers.zipWithIndex.foreach {
        (writer, index) =>
          val backend = new AtomicReference[Option[AnyRef]](None)
          val (thread, failure) = onAnotherThread {
            testApp.txManager.withTransaction {
              backend.set(Some(backendPid()))
              writer()
            }
          }
          started += ((thread, failure))
          if (writer.isInstanceOf[Ends]) {
            thread.join(30000)
            withClue(s"Writer ${index + 1} still waits: ")(thread.isAlive shouldBe false)
          } else {
            var waited = false
            Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
              waited = backend.get.exists(waitsOnLock)
              (waited || !thread.isAlive) shouldBe true
            }
            if (!waited) {
              failure.get.foreach(throw _)
              fail(s"Writer ${index + 1} ended without waiting on a lock")
            }
          }
      }

      release.countDown()
      started.foreach(started => joined(started._1))
      started.foreach(_._2.get.foreach(throw _))
    } finally {
      release.countDown()
      started.foreach(_._1.join(THREAD_WAIT_SECONDS * 1000L))
      holder.join(THREAD_WAIT_SECONDS * 1000L)
    }
    withClue("The holder still runs: ")(holder.isAlive shouldBe false)
    holderFailure.get.foreach(throw _)
  }

  /**
   * On PostgreSQL, [[whileHolding]] for work whose transactions run on threads the test cannot name (a scan): runs `first` in a
   * transaction of its own and holds it open while `work` starts and waits on a lock that `first` holds ([[backendsWaitingOn]]),
   * then while each of `meanwhile` starts, on a thread of its own in a transaction of its own, and waits on a lock too. Then lets
   * `first` commit. Returns what `work` came to and what each of `meanwhile` threw. One of `meanwhile` that ends without waiting
   * fails the test.
   */
  def workWhileHolding[T](first: => Unit)(work: => scala.concurrent.Future[T])(
      meanwhile: (() => Unit)*): (T, List[Option[Throwable]]) = {
    require(testApp.dataSourceType == Const.DbEngineName.POSTGRES, "Row locks to wait on are PostgreSQL's")
    val holding = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val holderPid = new AtomicReference[AnyRef]()
    val (holder, holderFailure) = onAnotherThread {
      testApp.txManager.withTransaction {
        first
        holderPid.set(backendPid())
        holding.countDown()
        holdUntil(release)
      }
    }
    val others = scala.collection.mutable.ListBuffer[(Thread, AtomicReference[Option[Throwable]])]()

    try {
      holding.await(30, TimeUnit.SECONDS) shouldBe true
      val working = work
      Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
        backendsWaitingOn(holderPid.get) shouldBe 1
      }
      meanwhile.zipWithIndex.foreach {
        (other, index) =>
          val backend = new AtomicReference[Option[AnyRef]](None)
          val started = onAnotherThread {
            testApp.txManager.withTransaction {
              backend.set(Some(backendPid()))
              other()
            }
          }
          others += started
          Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
            (backend.get.exists(waitsOnLock) || !started._1.isAlive) shouldBe true
          }
          if (!backend.get.exists(waitsOnLock)) {
            started._2.get.foreach(throw _)
            fail(s"Writer ${index + 1} ended without waiting on a lock")
          }
      }
      release.countDown()

      others.foreach(other => joined(other._1))
      (scala.concurrent.Await.result(working, 60.seconds), others.map(_._2.get).toList)
    } finally {
      release.countDown()
      others.foreach(_._1.join(THREAD_WAIT_SECONDS * 1000L))
      holder.join(THREAD_WAIT_SECONDS * 1000L)
      holderFailure.get.foreach(throw _)
    }
  }

  /** The context repository's Faces whose Person is merged away: none, as no path leaves a Face on one */
  def facesOfPeopleMergedAway: List[Map[String, AnyRef]] =
    testApp.txManager.asReadOnly {
      query(
        "SELECT face.id FROM face JOIN person ON person.id = face.person_id WHERE face.repository_id = ? AND person.is_deleted = ?",
        testContext.repository.persistedId,
        true
      )
    }

  /** The PostgreSQL backend of the calling thread's transaction, for another thread to watch with [[waitsOnLock]] */
  def backendPid(): AnyRef = query("SELECT pg_backend_pid() AS pid").head("pid")

  /** Whether the PostgreSQL backend waits on a lock. pg_stat_activity is read once per transaction, so each call is one. */
  def waitsOnLock(pid: AnyRef): Boolean =
    testApp.txManager.asReadOnly {
      query("SELECT wait_event_type FROM pg_stat_activity WHERE pid = ?", pid).exists(_("wait_event_type") == "Lock")
    }

  /**
   * How many PostgreSQL backends wait on a lock that the backend `holder` holds, for work running on threads the test cannot name
   * (a scan, a pipeline stage): counted by the holder the test started, so another bundle's or suite's waits never count
   */
  def backendsWaitingOn(holder: AnyRef): Int =
    testApp.txManager.asReadOnly {
      query(
        "SELECT count(*) AS n FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND ?::int = ANY(pg_blocking_pids(pid))",
        holder).head("n").toString.toInt
    }

  /** The advisory key [[pausingInserts]] waits on, which a holder takes with `SELECT pg_advisory_xact_lock(...)` */
  val INSERT_PAUSE_KEY = 4242

  /**
   * On PostgreSQL, until the cleanup runs: an insert into `table` of the row whose `asset_id` the inserting transaction names in
   * `test.pause_on` (`SET LOCAL`) first waits for a shared hold of [[INSERT_PAUSE_KEY]], so a holder of the key stops a multi-row
   * insert between two of its rows
   */
  protected def pausingInserts(table: String): () => Unit = {
    require(testApp.dataSourceType == Const.DbEngineName.POSTGRES, "Advisory locks to wait on are PostgreSQL's")
    testApp.txManager.withTransaction {
      update(
        "CREATE FUNCTION paused_by_test() RETURNS trigger AS $$ BEGIN " +
          "IF NEW.asset_id = current_setting('test.pause_on', true) " +
          s"THEN PERFORM pg_advisory_xact_lock_shared($INSERT_PAUSE_KEY); END IF; RETURN NEW; END $$$$ LANGUAGE plpgsql")
      update(s"CREATE TRIGGER paused_by_test BEFORE INSERT ON $table FOR EACH ROW EXECUTE FUNCTION paused_by_test()")
    }
    () =>
      testApp.txManager.withTransaction {
        update(s"DROP TRIGGER paused_by_test ON $table")
        update("DROP FUNCTION paused_by_test()")
      }
  }

  /**
   * On PostgreSQL, two of the context repository's assets, the first with a higher ID and a higher checksum but earlier in the
   * table's physical order, so a sequential scan reaches them in the opposite order of a read by an index, whether by ID (the
   * primary key) or by content (`asset_01`, which the planner may take for a few rows); assets are imported until two qualify.
   * Each writer of the test picks its read with `SET LOCAL enable_<scan> = off`.
   */
  def assetsOutOfIdOrder(): (Asset, Asset) = {
    val assets = scala.collection.mutable.ListBuffer[Asset]()
    def pair: Option[(String, String)] = {
      val physical = testApp.txManager.asReadOnly {
        query(
          "SELECT id, checksum FROM asset WHERE id = ANY(?) ORDER BY ctid",
          RequestContext.getConn.createArrayOf("varchar", assets.map(_.persistedId).toArray[AnyRef])
        )
          .map(row => (row("id").toString, row("checksum").toString))
      }
      physical.combinations(2).collectFirst {
        case List((first, firstContent), (second, secondContent)) if first > second && firstContent > secondContent =>
          (first, second)
      }
    }
    while (pair.isEmpty) {
      require(assets.size < 40, "No two assets out of ID order")
      assets += testContext.persistAsset()
    }
    val (first, second) = pair.get
    (assets.find(_.persistedId == first).get, assets.find(_.persistedId == second).get)
  }

  /**
   * Has the database refuse `event` (`DELETE`, `UPDATE OF <column>`, `UPDATE`) on the row of `table` with the ID until the
   * cleanup runs, or the `INSERT` of a row whose `asset_id` is the ID, since a new row's own ID is not known beforehand. A table
   * whose rows have no `id` of their own is matched by their `key` column, as `recoverable_asset` by `asset_id`, and so is an
   * `INSERT` given one, as `external_history` by `external_folder_id`. On PostgreSQL the refusal can carry a `sqlState` (`40P01`,
   * as a deadlock's victim fails) and hold for the first such statement only (`once`), so a transaction run again gets through. A
   * run killed before its cleanup leaves the trigger behind in PostgreSQL's test database, which keeps its schema between runs,
   * so the next call there replaces it.
   */
  protected def refuse(
      event: String,
      table: String,
      rowId: String,
      sqlState: Option[String] = None,
      once: Boolean = false,
      key: String = "id"): () => Unit = {
    val isPostgres = testApp.dataSourceType == Const.DbEngineName.POSTGRES
    require(isPostgres || (sqlState.isEmpty && !once), "Only PostgreSQL refuses with a SQLState or once")
    val row =
      if (event != "INSERT") s"OLD.$key = '$rowId'" else s"NEW.${if (key == "id") "asset_id" else key} = '$rowId'"
    val (create, drop) =
      if (isPostgres) {
        val raise = s"RAISE EXCEPTION 'Refused by the test'${sqlState.fold("")(state => s" USING ERRCODE = '$state'")};"
        val body = if (once) s"IF nextval('refused_by_test') = 1 THEN $raise END IF; RETURN COALESCE(NEW, OLD);" else raise
        (
          List(
            s"DROP TRIGGER IF EXISTS refused_by_test ON $table",
            "DROP SEQUENCE IF EXISTS refused_by_test",
            "CREATE SEQUENCE refused_by_test",
            s"CREATE OR REPLACE FUNCTION refused_by_test() RETURNS trigger AS $$$$ BEGIN $body END $$$$ LANGUAGE plpgsql",
            s"CREATE TRIGGER refused_by_test BEFORE $event ON $table FOR EACH ROW WHEN ($row) " +
              "EXECUTE FUNCTION refused_by_test()"
          ),
          List(s"DROP TRIGGER refused_by_test ON $table", "DROP FUNCTION refused_by_test()", "DROP SEQUENCE refused_by_test"))
      } else
        (
          List(
            s"CREATE TRIGGER refused_by_test BEFORE $event ON $table WHEN $row " +
              "BEGIN SELECT RAISE(ABORT, 'Refused by the test'); END"),
          List("DROP TRIGGER refused_by_test"))

    testApp.txManager.withTransaction(create.foreach(update(_)))
    () => testApp.txManager.withTransaction(drop.foreach(update(_)))
  }

  /** Recycles the assets as a recycle by ID does, but leaves the covers on their Faces, as when moving the covers off them fails */
  protected def recycledHoldingCovers(assetIds: Set[String]): Unit = {
    val allowMovingCovers =
      refuse("UPDATE OF cover_face_id", "person", testContext.repository.persistedId, key = "repository_id")
    try testApp.service.library.recycleAssets(assetIds): Unit
    finally allowMovingCovers()
  }

  /**
   * The covers of the people that were moved off the Faces of assets in the Trash or of Recoverable assets: the Person, the cover
   * they had, the one given
   */
  protected def coversMovedOf(people: Person*): Set[(String, String, Option[String])] = testApp.txManager.asReadOnly {
    query(
      "SELECT person_id, face_id, given_face_id FROM recoverable_cover WHERE repository_id = ?",
      testContext.repository.persistedId)
      .map(row => (row("person_id").toString, row("face_id").toString, Option(row("given_face_id")).map(_.toString)))
      .filter((personId, _, _) => people.exists(_.id.contains(personId)))
      .toSet
  }

  /** Runs `f` with the Setting saved as `value`, and saves its default back afterwards, so the other suites see the seed */
  def withSetting[T](name: String, value: String)(f: => T): T = {
    testApp.settings.save(Map(name -> value))
    try f
    finally testApp.settings.save(Map(name -> testApp.settings.defaults.default(name)))
  }

  /** Runs the block with the Feature turned off in the context Library alone */
  def withoutFeature[T](feature: Feature)(f: => T): T = {
    testApp.settings.saveOverrides(Map(feature.setting -> Some("false")))
    try f
    finally testApp.settings.saveOverrides(Map(feature.setting -> None))
  }

  /** Deletes the overrides of the test's Libraries from the database, then reloads the Settings from it */
  def deleteOverrides(): Unit = {
    testApp.txManager.withTransaction {
      testContext.repositories.foreach(repo => update("DELETE FROM setting_override WHERE repository_id = ?", repo.persistedId))
    }
    testApp.settings.load()
  }

  /**
   * A Location group's path key as the engine spells it (`SearchDialect.pathKey`): the sort keys of its category's name and its
   * own, or its own alone, in the engine's hex
   */
  def pathKeyOf(names: String*): String = {
    val hex = if (testApp.dataSourceType == Const.DbEngineName.POSTGRES) HexFormat.of() else HexFormat.of().withUpperCase()
    names.map(name => hex.formatHex(SortKey.of(name).bytes)).mkString
  }

  /** Runs `f` with the JVM's default locale set to `locale`, and sets the previous one back afterwards */
  def withDefaultLocale[T](locale: Locale)(f: => T): T = {
    val previous = Locale.getDefault
    Locale.setDefault(locale)
    try f
    finally Locale.setDefault(previous)
  }

  /**
   * A name of `length` UTF-16 units, as a form counts it, that is three times as long in NFC: U+FB2C, a composition exclusion, is
   * three code points once normalized
   */
  def lengthenedByNfc(length: Int): String = "\uFB2C" * length

  /** A name of `length` characters whose name key is 33 UTF-8 bytes a character: NFKC spells U+FDFA out as 18 code points */
  def longKeyName(length: Int): String = "\uFDFA" * length

  /** Runs `f`, which must refuse a name with a `ValidationException` saying `message`, its own and the name field's (`field`) */
  def refusesName(field: String, message: String)(f: => Any): Unit = {
    val ex = intercept[ValidationException](f)
    ex.errors.get(field) shouldBe Some(message)
    ex.message shouldBe message
  }

  /** The context repository's six stored stats by dimension, without the totals, which are summed on read */
  def storedStats: Map[String, Long] =
    testApp.service.stats.getStats.stats
      .filterNot(stat => stat.dimension == Stats.TOTAL_ASSETS || stat.dimension == Stats.TOTAL_BYTES)
      .map(stat => stat.dimension -> stat.dimVal)
      .toMap

  /**
   * Starts to collect the reports of the Background tasks in `phase` that belong to `scope`, by default the context repository,
   * and answers a function that reads those collected so far, in the order sent. The listener outlives the test on the bundle's
   * instance, so it only collects.
   */
  def reportsOf(
      phase: TaskPhase,
      scope: TaskScope = TaskScope.Library(testContext.repository.persistedId)): () => List[Report] = {
    val reports = new ConcurrentLinkedQueue[Report]()
    testApp.service.progress.onReport(report => if (report.phase == phase && report.scope == scope) reports.add(report): Unit)
    () => reports.asScala.toList
  }
}
