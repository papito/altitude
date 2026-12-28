package altitude.core.integration

import altitude.test.LoggedLine
import com.typesafe.config.ConfigValueFactory
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.postgresql.PGConnection
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.{ a, be, empty, have, include, not, should, shouldBe }
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import org.sqlite.ProgressHandler
import org.sqlite.SQLiteConfig
import scalasql.core.SqlStr.SqlStringSyntax

import scala.concurrent.duration.DurationLong
import scala.io.Source
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.NativeLibraries
import altitude.core.QueryTimeoutException
import altitude.core.RequestContext
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.dialects.AltitudePostgresDialect
import altitude.core.models.Settings
import altitude.core.suites.TestDatabase
import altitude.core.transactions.TransactionManager

/**
 * What a transaction is on each engine: a read sees one snapshot, a SQLite write holds the write lock from its start, every
 * connection is opened with the engine's settings, and a PostgreSQL read statement has a time limit.
 */
@DoNotDiscover class TransactionManagerTests(override val testApp: Altitude) extends IntegrationTestCore {

  private val isSqlite = testApp.dataSourceType == Const.DbEngineName.SQLITE

  private def countAssets: Int = query("SELECT count(*) AS n FROM asset").head("n").toString.toInt

  /** How many rows the scans of the vector columns find. There are none, but a scan fails on a column that is not registered. */
  private def vectorSearchCount: Int = {
    def noVector(dimensions: Int): String = "[" + List.fill(dimensions)("0.0").mkString(",") + "]"
    List(("face", "features", 512), ("asset", "siglip2_embedding", 768)).map {
      case (table, column, dimensions) =>
        query(s"SELECT count(*) AS n FROM vector_full_scan('$table', '$column', vector_as_f32(?))", noVector(dimensions))
          .head("n")
          .toString
          .toInt
    }.sum
  }

  test("A read transaction reads one snapshot, whatever another transaction commits meanwhile") {

    /**
     * Setup:
     *
     * One asset, then a read transaction that counts the assets, has another thread commit a second asset, and counts again.
     *
     * Assertions:
     *
     * Both counts inside the read transaction agree; a read transaction started afterwards sees the new asset.
     */
    testContext.persistAsset()

    val (before, after) = testApp.txManager.asReadOnly {
      val before = countAssets
      val (thread, failure) = onAnotherThread(testContext.persistAsset(): Unit)
      thread.join()
      failure.get.foreach(throw _)
      (before, countAssets)
    }

    after shouldBe before
    testApp.txManager.asReadOnly(countAssets) shouldBe before + 1
  }

  test("A failed rollback preserves the transaction's original error and allows the next transaction to run") {

    /**
     * Setup:
     *
     * A write transaction that closes its own connection, so its rollback fails, and then throws.
     *
     * Assertions:
     *
     * The caller gets the transaction's own failure rather than the rollback's, no connection is left in the request context, and
     * the next transaction runs normally.
     */
    intercept[IllegalStateException] {
      testApp.txManager.withTransaction {
        RequestContext.getConn.close()
        throw IllegalStateException("The failure of the transaction")
      }
    }

    RequestContext.conn.value shouldBe None
    testApp.txManager.withTransaction(countAssets)
  }

  test("A thread started inside a transaction does not inherit it") {

    /**
     * Setup:
     *
     * A read transaction that starts a thread and records the connection the thread finds in the request context.
     *
     * Assertions:
     *
     * The thread finds no connection: it does not inherit the transaction it was started in.
     */
    var inherited: Option[Connection] = None

    testApp.txManager.asReadOnly {
      val thread = new Thread(() => inherited = RequestContext.conn.value)
      thread.start()
      thread.join()
    }

    inherited shouldBe None
  }

  test("An after-commit action runs once the outermost write commits, and never when it rolls back") {

    /**
     * Setup:
     *
     * An action registered in a nested write transaction, one registered in a write transaction that then fails, and one
     * registered outside any transaction.
     *
     * Assertions:
     *
     * The first action runs once, after the outermost transaction has committed, with no connection in the request context. The
     * second never runs. The third runs at once.
     *
     * Edge cases:
     *
     * An action that throws is logged and swallowed: the actions after it run, and the committed transaction does not fail.
     * Outside a transaction, too, a throwing action does not reach its caller.
     */
    val ran = scala.collection.mutable.ListBuffer[String]()

    testApp.txManager.withTransaction {
      testApp.txManager.withTransaction {
        testApp.txManager.afterCommit(throw IllegalStateException("A failing action"))
        testApp.txManager.afterCommit(ran += s"committed, connection ${RequestContext.conn.value.isDefined}")
      }
      ran shouldBe empty
    }
    ran.toList shouldBe List("committed, connection false")

    intercept[IllegalStateException] {
      testApp.txManager.withTransaction {
        testApp.txManager.afterCommit(ran += "rolled back")
        throw IllegalStateException("The change failed")
      }
    }
    ran.toList shouldBe List("committed, connection false")

    testApp.txManager.afterCommit(ran += "no transaction")
    ran.toList shouldBe List("committed, connection false", "no transaction")

    testApp.txManager.afterCommit(throw IllegalStateException("A failing action outside a transaction"))
  }

  test("A top-level write retries deadlocks up to its attempt limit, and a nested write propagates the deadlock") {

    /**
     * Setup:
     *
     * An asset, and a write that adds one to its size and then fails as a deadlock's victim (SQLState 40P01, wrapped as a failed
     * statement is) on its first two runs, given three attempts. Then one failing on every run, given two; one failing otherwise;
     * and one run inside another transaction.
     *
     * Assertions:
     *
     * The first runs three times and commits once: the size is one more, the failed runs' writes rolled back, and its
     * after-commit action runs once. The second fails with the deadlock after two runs, and the third with its own failure after
     * one. Inside another transaction the write runs once and its deadlock reaches the caller, since the victim's rollback is the
     * whole transaction's.
     */
    val asset = testContext.persistAsset()
    def size: Long = testApp.service.asset.getById(asset.persistedId).sizeBytes
    def grow(): Unit = update("UPDATE asset SET size_bytes = size_bytes + 1 WHERE id = ?", asset.persistedId): Unit
    val before = size
    var runs = 0
    var committed = 0

    testApp.txManager.withTransactionRetryingDeadlocks("A test write", attempts = 3) {
      runs += 1
      grow()
      testApp.txManager.afterCommit(committed += 1)
      if (runs < 3) throw deadlock
    }
    (runs, committed) shouldBe (3, 1)
    size shouldBe before + 1

    runs = 0
    val exhausted = intercept[SQLException](testApp.txManager.withTransactionRetryingDeadlocks("A test write", attempts = 2) {
      runs += 1
      throw deadlock
    })
    exhausted.getCause.asInstanceOf[SQLException].getSQLState shouldBe "40P01"
    runs shouldBe 2

    runs = 0
    intercept[IllegalStateException](testApp.txManager.withTransactionRetryingDeadlocks("A test write", attempts = 3) {
      runs += 1
      throw IllegalStateException("Not a deadlock")
    })
    runs shouldBe 1

    runs = 0
    intercept[SQLException](testApp.txManager.withTransaction {
      testApp.txManager.withTransactionRetryingDeadlocks("A test write", attempts = 3) {
        runs += 1
        grow()
        throw deadlock
      }
    })
    runs shouldBe 1
    size shouldBe before + 1
  }

  test("A SQLite write transaction holds the write lock from the start, even before its first write") {

    /**
     * Setup:
     *
     * A second SQLite connection with no busy timeout, so it is refused when it cannot take the write lock at once, and a write
     * transaction that has only read.
     *
     * Assertions:
     *
     * While the write transaction is open, the other connection cannot begin a write transaction of its own.
     */
    assume(isSqlite)
    val noWaiting = new SQLiteConfig()
    noWaiting.setBusyTimeout(0)
    val other = DriverManager.getConnection(testApp.config.getString(Const.Conf.SQLITE_URL), noWaiting.toProperties)

    try
      testApp.txManager.withTransaction {
        countAssets
        intercept[SQLException](other.createStatement().execute("BEGIN IMMEDIATE"))
      }
    finally other.close()
  }

  /**
   * Runs `second` on this thread while another holds `manager`'s write connection: for `holdFor` milliseconds, or, without it,
   * until `second` has ended. Answers how long `second` took, and rethrows a failure of the holder.
   */
  private def whileWriting[A](manager: TransactionManager, holdFor: Option[Long])(second: => A): (Either[Throwable, A], Long) = {
    val holding = new CountDownLatch(1)
    val secondEnded = new CountDownLatch(1)
    val (holder, failure) = onAnotherThread(manager.withTransaction {
      holding.countDown()
      holdFor.fold(holdUntil(secondEnded))(Thread.sleep)
    })
    holding.await(10, TimeUnit.SECONDS) shouldBe true
    val started = System.nanoTime
    val result =
      try Right(second)
      catch { case e: Exception => Left(e) }
      finally secondEnded.countDown()
    val waited = (System.nanoTime - started).nanos.toMillis
    joined(holder)
    failure.get.foreach(throw _)
    (result, waited)
  }

  test("A SQLite writer can wait longer than HikariCP's 30-second timeout for the write connection", SkipCi) {

    /**
     * Setup:
     *
     * A write transaction held open for 35 seconds on another thread, and a second write transaction begun while it holds the
     * write connection, with the transaction manager's WARN lines captured.
     *
     * Assertions:
     *
     * The second transaction runs once the first ends, after waiting more than 30 seconds, rather than failing for want of a
     * connection: the write pool waits as long as `db.sqlite.write_connection_timeout`, minutes by default. A WARN says how long
     * it waited.
     */
    assume(isSqlite)
    var outcome: (Either[Throwable, Int], Long) = (Left(IllegalStateException("not run")), 0L)
    val lines = LoggedLine.during {
      outcome = whileWriting(testApp.txManager, holdFor = Some(35000))(testApp.txManager.withTransaction(countAssets))
    }

    val (second, waited) = outcome
    second.isRight shouldBe true
    waited should be > 30000L
    lines.map(_.message).filter(_.startsWith("Waited")) should have size 1
  }

  test("A SQLite writer waits for the write connection as long as the configured timeout, and no longer") {

    /**
     * Setup:
     *
     * A transaction manager of its own over a new database file, whose write connection timeout is one second, and a write
     * transaction held open on another thread until a second one, begun while the first holds the write connection, has ended.
     *
     * Assertions:
     *
     * The second transaction fails for want of a connection after waiting the second, while the first still holds it, and long
     * before HikariCP's own 30 seconds.
     */
    assume(isSqlite)
    val testDir = Files.createDirectories(Paths.get(testApp.config.getString(Const.Conf.TEST_DIR)).toAbsolutePath)
    val dbFile = Files.createTempFile(testDir, "timeout", ".sqlite.db")
    val config = testApp.config
      .withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(s"jdbc:sqlite:$dbFile"))
      .withValue(Const.Conf.SQLITE_WRITE_CONNECTION_TIMEOUT, ConfigValueFactory.fromAnyRef("1s"))
    val manager = new TransactionManager(config, None, () => None)

    try {
      val (second, waited) = whileWriting(manager, holdFor = None)(manager.withTransaction(()))
      second.left.toOption.get shouldBe a[SQLTransientConnectionException]
      waited should be >= 1000L
      waited should be < 30000L
    } finally {
      manager.shutdown()
      List("", "-wal", "-shm").foreach(suffix => Files.deleteIfExists(Paths.get(s"$dbFile$suffix")))
    }
  }

  // On SQLite the write gives up about 3.5 s in, against a bound of 3.9 s
  test("A write abandons changes when its cumulative waits exceed the time limit", Flaky) {

    /**
     * Setup:
     *
     * An asset, and a write within a limit of three seconds that adds one to its size. On PostgreSQL another transaction holds an
     * advisory turn (the Library's Sequence turn) for two seconds and another the asset's row for four, and the write takes the
     * turn before it writes the row. On SQLite another transaction holds the one write connection for two seconds, and the write,
     * once it has the connection, works for a second and a half before its statement: a transaction there waits on nothing else.
     *
     * Assertions:
     *
     * Each wait fits in the limit, but together they pass it: the write gives up with the busy refusal, on PostgreSQL at the
     * limit and before the row is let go, on SQLite at its statement, and the size is unchanged.
     *
     * Edge cases:
     *
     * A write whose work alone runs past a limit of half a second, with no statement after it, is rolled back at its commit with
     * the same refusal, and nothing is saved.
     */
    val asset = testContext.persistAsset()
    def size: Long = testApp.service.asset.getById(asset.persistedId).sizeBytes
    // On the transaction's connection, as a DAO writes: the test's `update` rethrows a failure without its cause
    def grow(): Unit = {
      val statement = RequestContext.getConn.prepareStatement("UPDATE asset SET size_bytes = size_bytes + 1 WHERE id = ?")
      try {
        statement.setString(1, asset.persistedId)
        statement.executeUpdate(): Unit
      } finally statement.close()
    }
    val before = size
    val limit = java.time.Duration.ofSeconds(3)

    // A transaction on another thread that takes its locks, says so, and holds them until `millis` after `start` counts down
    val start = new CountDownLatch(1)
    def holding(millis: Long)(locks: => Unit): (Thread, AtomicReference[Option[Throwable]], CountDownLatch) = {
      val held = new CountDownLatch(1)
      val (thread, failure) = onAnotherThread(testApp.txManager.withTransaction {
        locks
        held.countDown()
        start.await(10, TimeUnit.SECONDS)
        Thread.sleep(millis)
      })
      (thread, failure, held)
    }
    val holders =
      if (isSqlite) List(holding(2000)(()))
      else
        List(
          holding(2000)(testApp.DAO.asset.lockSequences()),
          holding(4000)(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", asset.persistedId): Unit))
    holders.foreach(_._3.await(10, TimeUnit.SECONDS) shouldBe true)

    val started = System.nanoTime
    start.countDown()
    val refused = intercept[altitude.core.LibraryBusyException](testApp.txManager.withTransactionWithin(limit) {
      if (isSqlite) Thread.sleep(1500)
      else testApp.DAO.asset.lockSequences()
      grow()
    })
    val waited = (System.nanoTime - started).nanos.toMillis
    holders.foreach { case (thread, failure, _) => joined(thread); failure.get.foreach(throw _) }

    refused.getMessage shouldBe Const.Msg.Err.LIBRARY_BUSY
    waited should be >= limit.toMillis
    waited should be < 3900L
    size shouldBe before

    intercept[altitude.core.LibraryBusyException](testApp.txManager.withTransactionWithin(java.time.Duration.ofMillis(500)) {
      grow()
      Thread.sleep(700)
    })
    size shouldBe before
  }

  test("A write waits for a pooled connection only up to its time limit") {

    /**
     * Setup:
     *
     * A transaction manager whose writes have one connection: the test application's on SQLite, its one write connection, and on
     * PostgreSQL one of its own over a pool of one. A write transaction holds that connection on another thread until a write
     * within a limit of one second, begun meanwhile, has ended.
     *
     * Assertions:
     *
     * The bounded write gives up with the busy refusal after the second, long before HikariCP's own 30 seconds. Once the holder
     * has let go, the next bounded write has the connection: the refused borrow used up no turn.
     */
    val ownManager = Option.when(!isSqlite)(
      new TransactionManager(
        testApp.config.withValue(Const.Conf.POSTGRES_POOL_SIZE, ConfigValueFactory.fromAnyRef(1)),
        None,
        () => None))
    val manager = ownManager.getOrElse(testApp.txManager)
    val limit = java.time.Duration.ofSeconds(1)

    try {
      val (bounded, waited) = whileWriting(manager, holdFor = None)(manager.withTransactionWithin(limit)(()))
      bounded.left.toOption.get shouldBe a[altitude.core.LibraryBusyException]
      // The limit runs from the call, a moment before `whileWriting` starts its clock
      waited should be >= limit.toMillis - 100
      waited should be < 30000L

      manager.withTransactionWithin(limit)(1) shouldBe 1
    } finally ownManager.foreach(_.shutdown())
  }

  test("SQLite read and write connections are in WAL mode, enforce foreign keys and keep temporary storage in memory") {

    /**
     * Setup:
     *
     * The journal mode, foreign key and temporary storage settings, read in a read and in a write transaction.
     *
     * Assertions:
     *
     * Both kinds of connection have WAL, foreign keys on and temporary storage in memory.
     */
    assume(isSqlite)
    def settings: List[String] =
      List("journal_mode", "foreign_keys", "temp_store").map(name => query(s"PRAGMA $name").head(name).toString)

    testApp.txManager.asReadOnly(settings) shouldBe List("wal", "1", "2")
    testApp.txManager.withTransaction(settings) shouldBe List("wal", "1", "2")
  }

  test("A SQLite read connection refuses writes, which its closing rollback would otherwise discard") {

    /**
     * Setup:
     *
     * The query_only setting, read in a read and in a write transaction.
     *
     * Assertions:
     *
     * Only the read connection is query-only, so a write cannot slip into a read transaction and be silently rolled back.
     */
    assume(isSqlite)
    testApp.txManager.asReadOnly(query("PRAGMA query_only").head("query_only").toString) shouldBe "1"
    testApp.txManager.withTransaction(query("PRAGMA query_only").head("query_only").toString) shouldBe "0"
  }

  test("A SQLite connection opened before the vector columns existed searches them once a script has created them") {

    /**
     * Setup:
     *
     * A transaction manager of its own over a new database file. Its read and write connections are opened while the file has no
     * tables, as on a fresh install, or has an older version's `face` and `asset`, without the vector columns. The schema is then
     * created on the write connection; the connections stay in their pools.
     *
     * Assertions:
     *
     * Plain read and write transactions search the face vectors and the SigLIP 2 Scene embeddings: the connections opened before
     * the two columns existed register them at their first transaction afterwards, so no connection, however it raced the script,
     * is left unable to scan them.
     */
    assume(isSqlite)
    val dbFile = new File(testApp.config.getString(Const.Conf.TEST_DIR), "fresh.sqlite.db")
    dbFile.getParentFile.mkdirs()
    val url = s"jdbc:sqlite:${dbFile.getPath}"
    val config = testApp.config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(url))

    def execute(conn: Connection, script: String): Unit =
      Using.resource(conn.createStatement())(_.executeUpdate(script)): Unit

    for (older <- List("", "CREATE TABLE face (id INT); CREATE TABLE asset (id INT);")) withClue(s"[$older] ") {
      List("", "-wal", "-shm").foreach(suffix => new File(dbFile.getPath + suffix).delete())
      Using.resource(DriverManager.getConnection(url))(execute(_, older))
      val manager = new TransactionManager(config, None, () => None)

      try {
        manager.asReadOnly(())
        manager.withTransaction {
          val schema = Source.fromURL(getClass.getResource("/migrations/sqlite/all.sql")).mkString
          execute(RequestContext.getConn, "DROP TABLE IF EXISTS face; DROP TABLE IF EXISTS asset;" + schema)
        }

        manager.asReadOnly(vectorSearchCount) shouldBe 0
        manager.withTransaction(vectorSearchCount) shouldBe 0
      } finally manager.shutdown()
    }
  }

  test("A SQLite connection opened on a wiped test database searches the vector columns once the database is reset") {

    /**
     * Setup:
     *
     * The test database wiped of its tables, and a transaction manager of its own over it. Its read and write connections open
     * while there is no vector column to register. The database is then reset: wiped once more, and its schema created.
     *
     * Assertions:
     *
     * The manager's read and write transactions search the face vectors and the SigLIP 2 Scene embeddings: the wipe leaves
     * sqlite-vector's own table, without which a connection can register no column.
     */
    assume(isSqlite)
    TestDatabase.wipe(testApp)
    val manager = new TransactionManager(testApp.config, None, () => None)

    try {
      try {
        manager.asReadOnly(())
        manager.withTransaction(())
      } finally TestDatabase.reset(testApp)

      manager.asReadOnly(vectorSearchCount) shouldBe 0
      manager.withTransaction(vectorSearchCount) shouldBe 0
    } finally manager.shutdown()
  }

  test("A SQLite table rebuild keeps the rows that refer to the table, and is undone if it breaks a reference") {

    /**
     * Setup:
     *
     * A parent table with two rows, and a child table with a row for each (`ON DELETE CASCADE`). The parent is rebuilt and gets a
     * third row. A second rebuild leaves a row out.
     *
     * Assertions:
     *
     * The first rebuild is kept, with both children. The second fails with an error that names the child table, and nothing is
     * kept of it. After each, a write enforces foreign keys again.
     *
     * Edge cases:
     *
     * A rebuild keeps SQLite's temporary data in files, and a write after it keeps it in memory again.
     */
    assume(isSqlite)
    val txManager = testApp.txManager

    def rebuild(firstId: Int): Unit = List(
      "CREATE TABLE new_parent (id INT PRIMARY KEY)",
      s"INSERT INTO new_parent SELECT id FROM parent WHERE id >= $firstId",
      "DROP TABLE parent",
      "ALTER TABLE new_parent RENAME TO parent"
    ).foreach(update(_))

    def stored: Map[String, Any] = txManager.withTransaction {
      query("""SELECT (SELECT count(*) FROM parent) AS parents, (SELECT count(*) FROM child) AS children, foreign_keys
                 FROM pragma_foreign_keys""").head
    }
    val rebuilt = Map("parents" -> 3, "children" -> 2, "foreign_keys" -> 1)

    def tempStore: Any = query("PRAGMA temp_store").head("temp_store")
    val (inFiles, inMemory) = (1, 2)

    try {
      txManager.withTransaction {
        update("CREATE TABLE parent (id INT PRIMARY KEY)")
        update("CREATE TABLE child (parent_id INT REFERENCES parent (id) ON DELETE CASCADE)")
        update("INSERT INTO parent VALUES (1), (2)")
        update("INSERT INTO child VALUES (1), (2)")
      }

      txManager.withTableRebuilds {
        rebuild(firstId = 1)
        update("INSERT INTO parent VALUES (3)")
        tempStore shouldBe inFiles
      }
      stored shouldBe rebuilt
      txManager.withTransaction(tempStore) shouldBe inMemory

      val broken = intercept[IllegalStateException](txManager.withTableRebuilds(rebuild(firstId = 2)))
      broken.getMessage should include("child")
      stored shouldBe rebuilt
    } finally
      txManager.withTransaction {
        update("DROP TABLE IF EXISTS child")
        update("DROP TABLE IF EXISTS parent")
      }
  }

  test("A SQLite read connection opens while another connection holds the write lock, and writes no statistics") {

    /**
     * Setup:
     *
     * A new database file holding a table of 5,000 rows with an index and no statistics, which `PRAGMA optimize` would analyze,
     * and the vector extension's table, and a connection of its own holding the file's write lock in an open transaction, as
     * another process might. A transaction manager of its own over the file then runs a read.
     *
     * Assertions:
     *
     * The read answers at once, well within the 10 seconds a connection waits on a lock: no read connection refreshes the
     * statistics, which would write the file outside the one write connection, and the write connection's own refresh at open
     * gives up on a locked file rather than wait. Once the lock is let go, no read connection has written statistics.
     */
    assume(isSqlite)
    val testDir = Files.createDirectories(Paths.get(testApp.config.getString(Const.Conf.TEST_DIR)).toAbsolutePath)
    val dbFile = Files.createTempFile(testDir, "stats", ".sqlite.db")
    val url = s"jdbc:sqlite:$dbFile"
    val sqliteConfig = new SQLiteConfig()
    sqliteConfig.setJournalMode(SQLiteConfig.JournalMode.WAL)
    sqliteConfig.enableLoadExtension(true)
    def execute(conn: Connection, sql: String): Unit = {
      val statement = conn.createStatement()
      try statement.execute(sql): Unit
      finally statement.close()
    }

    val holder = sqliteConfig.createConnection(url)
    try {
      // The extension's first load into a file writes its own table, which a later load finds
      val loading = holder.prepareStatement("SELECT load_extension(?)")
      try {
        loading.setString(1, TransactionManager.vectorExtensionPath(None))
        loading.execute(): Unit
      } finally loading.close()
      execute(holder, "CREATE TABLE numbers (n INTEGER, flag INTEGER NOT NULL)")
      execute(
        holder,
        "WITH RECURSIVE s(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM s WHERE i < 5000) INSERT INTO numbers SELECT i % 50, i % 2 FROM s")
      execute(holder, "CREATE INDEX numbers_1 ON numbers (n)")
      holder.setAutoCommit(false)
      execute(holder, "INSERT INTO numbers VALUES (1, 1)")

      val config = testApp.config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(url))
      val manager = new TransactionManager(config, None, () => None)
      try {
        val started = System.nanoTime
        manager.asReadOnly(query("SELECT count(*) AS n FROM numbers").head("n").toString) shouldBe "5000"
        (System.nanoTime - started) / 1000000 should be < 5000L
        holder.rollback()
        manager
          .asReadOnly(query("SELECT count(*) AS n FROM sqlite_master WHERE name = 'sqlite_stat1'"))
          .head("n")
          .toString shouldBe "0"
      } finally manager.shutdown()
    } finally {
      holder.close()
      List("", "-wal", "-shm").foreach(suffix => Files.deleteIfExists(Paths.get(s"$dbFile$suffix")))
    }
  }

  test("sqlite-vector loads from altitude.native.dir when set and falls back to the classpath when unset") {

    /**
     * Setup:
     *
     * A folder holding a copy of this platform's sqlite-vector build, and an empty folder. A transaction manager of its own over
     * a new database file is built three times: with the `altitude.native.dir` property unset, naming the first folder, and
     * naming the empty one.
     *
     * Assertions:
     *
     * Unset, the extension is the build on the classpath; set, it is the file in the folder. A connection of either manager
     * answers with the extension's version.
     *
     * Edge cases:
     *
     * The folder that holds no build fails the connection, naming the property and the missing file: with the property set,
     * nothing is taken from the classpath. An empty property counts as unset, and a relative folder is under the working
     * directory. A folder named `o'brien`, as a home folder such as `C:\Users\O'Brien` is, loads the build: the path is bound,
     * never spliced into the statement. A build on the classpath inside a jar, as in one that is no platform jar, fails naming
     * the jar, the property and the platform jar: SQLite loads an extension from a file alone, and nothing extracts it.
     */
    assume(isSqlite)
    val testDir = Paths.get(testApp.config.getString(Const.Conf.TEST_DIR)).toAbsolutePath
    Files.createDirectories(testDir)
    val onClasspath = Paths.get(TransactionManager.vectorExtensionPath(None))
    val nativeDir = Files.createTempDirectory(testDir, "native")
    val emptyDir = Files.createTempDirectory(testDir, "native-empty")
    val inFolder = nativeDir.resolve(onClasspath.getFileName)
    Files.copy(onClasspath, inFolder)

    // The version a connection of a new manager answers with, built while the property has the value
    def versionWith(nativeDir: Option[String]): String = {
      val property = TransactionManager.NATIVE_DIR_PROPERTY
      // Put back afterwards, should the test run itself have been started with one
      val before = Option(System.getProperty(property))
      nativeDir.fold(System.clearProperty(property))(System.setProperty(property, _))
      val dbFile = Files.createTempFile(testDir, "native", ".sqlite.db")
      val config = testApp.config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(s"jdbc:sqlite:$dbFile"))
      val manager = new TransactionManager(config, None, () => None)
      try manager.asReadOnly(query("SELECT vector_version() AS version").head("version").toString)
      finally {
        manager.shutdown()
        before.fold(System.clearProperty(property))(System.setProperty(property, _))
      }
    }

    // The classpath holds a folder per platform under sqlite-vector/
    onClasspath.getParent.getParent.getFileName.toString shouldBe "sqlite-vector"
    Files.isRegularFile(onClasspath) shouldBe true
    TransactionManager.vectorExtensionPath(Some(nativeDir.toString)) shouldBe inFolder.toString
    val relativeDir = Paths.get("").toAbsolutePath.relativize(nativeDir)
    TransactionManager.vectorExtensionPath(Some(relativeDir.toString)) shouldBe inFolder.toString
    TransactionManager.vectorExtensionPath(Some("")) shouldBe onClasspath.toString

    val version = versionWith(None)
    version should not be empty
    versionWith(Some(nativeDir.toString)) shouldBe version

    val quotedDir = Files.createDirectories(Files.createTempDirectory(testDir, "native").resolve("o'brien"))
    Files.copy(onClasspath, quotedDir.resolve(onClasspath.getFileName))
    versionWith(Some(quotedDir.toString)) shouldBe version

    val refusal = intercept[Exception](versionWith(Some(emptyDir.toString)))
    val reasons = Iterator.iterate[Throwable](refusal)(_.getCause).takeWhile(_ != null).map(_.getMessage).mkString(" / ")
    reasons should include(TransactionManager.NATIVE_DIR_PROPERTY)
    reasons should include(emptyDir.resolve(onClasspath.getFileName).toString)

    val inJar =
      new java.net.URI(s"jar:file:/opt/altitude/altitude.jar!/sqlite-vector/linux-x86/${onClasspath.getFileName}").toURL
    val inside = intercept[IllegalStateException](TransactionManager.vectorExtensionPath(None, _ => inJar))
    inside.getMessage should include("/opt/altitude/altitude.jar")
    inside.getMessage should include(TransactionManager.NATIVE_DIR_PROPERTY)
    inside.getMessage should include(NativeLibraries.BUILD)
  }
  test("PostgreSQL reads are planned as the config says and enforce the statement timeout") {

    /**
     * Setup:
     *
     * A read transaction that reads the planner settings, then, with the read statement timeout at one second, a read statement
     * that sleeps for two.
     *
     * Assertions:
     *
     * JIT is off, plans are custom, a random page costs half as much again as the next one, and workers share no hash table. The
     * statement past the time limit fails with a query timeout.
     */
    assume(!isSqlite)
    import AltitudePostgresDialect.*

    testApp.txManager.asReadOnly {
      List("jit", "plan_cache_mode", "random_page_cost", "enable_parallel_hash")
        .map(name => query(s"SELECT current_setting('$name') AS v").head("v").toString) shouldBe
        List("off", "force_custom_plan", "1.5", "off")
    }

    withSetting(Settings.DB_POSTGRES_READ_STATEMENT_TIMEOUT, "1") {
      intercept[QueryTimeoutException] {
        testApp.txManager.asReadOnly(Db.read(AltitudePostgresDialect)(_.runSql[Int](sql"SELECT 1 FROM pg_sleep(2)")))
      }
    }
  }

  test("A PostgreSQL read accepts the largest configured statement timeout") {

    /**
     * Setup:
     *
     * The read statement timeout saved at its most, 2,147,483 seconds.
     *
     * Assertions:
     *
     * A read transaction begins, and its statement timeout is that many seconds: the milliseconds it is set in fit PostgreSQL's
     * limit. This guards the Setting's bound: at the bound the product fits an `Int` too, so the test does not tell the `Long`
     * product from an `Int` one.
     */
    assume(!isSqlite)
    withSetting(Settings.DB_POSTGRES_READ_STATEMENT_TIMEOUT, "2147483") {
      testApp.txManager.asReadOnly(query("SHOW statement_timeout").head("statement_timeout")) shouldBe "2147483s"
    }
  }

  test("PostgreSQL's own statement timeout ends no statement of a transaction manager without Settings") {

    /**
     * Setup:
     *
     * On PostgreSQL alone, two transaction managers whose connections start with a `statement_timeout` of 100 ms. One has the
     * Settings. The other has none, as in a Migration. Both run statements that take 300 ms.
     *
     * Assertions:
     *
     * Without Settings the statement finishes in a script's transaction, in a write and in a read.
     *
     * Edge cases:
     *
     * With Settings the timeout ends a write, so it does apply to these connections.
     */
    assume(!isSqlite)
    val config = testApp.config
      .withValue(
        Const.Conf.POSTGRES_OPTIONS,
        ConfigValueFactory.fromAnyRef(s"${testApp.config.getString(Const.Conf.POSTGRES_OPTIONS)} -c statement_timeout=100"))
      .withValue(Const.Conf.POSTGRES_POOL_SIZE, ConfigValueFactory.fromAnyRef(1))
    val limited = new TransactionManager(config, None, () => Some(testApp.settings.server))
    val unlimited = new TransactionManager(config, None, () => None)
    def sleep: Int = query("SELECT 1 AS n FROM pg_sleep(0.3)").size

    try {
      intercept[SQLException](limited.withTransaction(sleep)).getSQLState shouldBe "57014"

      unlimited.withTableRebuilds(sleep) shouldBe 1
      unlimited.withTransaction(sleep) shouldBe 1
      unlimited.asReadOnly(sleep) shouldBe 1
    } finally List(limited, unlimited).foreach(_.shutdown())
  }

  test("A PostgreSQL vector search scans until it meets its candidate limit, up to pgvector's cap") {

    /**
     * Setup:
     *
     * pgvector's four index scan settings, read in face vector transactions (write and read-only) and in vector searches for 400,
     * 5,000 and 10 rows, with the search width Setting at its default of 100 and then at 150.
     *
     * Assertions:
     *
     * A face vector transaction keeps the Setting's candidates and scans in relaxed order under pgvector's own caps. A vector
     * search is read-only, keeps as many candidates as its limit, lifts the cap on scanned tuples and raises the memory one, so
     * the scan ends only when the limit is met.
     *
     * Edge cases:
     *
     * pgvector caps candidates at 1,000, so a search for 5,000 keeps 1,000; a search for fewer rows than the Setting keeps the
     * Setting's. A face vector transaction nested in a vector search runs under the search's setup, and a vector search nested in
     * a face vector transaction raises the setup to its own.
     */
    assume(!isSqlite)
    def scanSettings: List[String] = {
      // pgvector's settings are known to a session once it has used the extension
      query("SELECT '[1]'::vector AS loaded")
      List("ef_search", "iterative_scan", "max_scan_tuples", "scan_mem_multiplier").map(
        name => query(s"SELECT current_setting('hnsw.$name') AS v").head("v").toString)
    }
    def faces(candidates: Int): List[String] = List(candidates.toString, "relaxed_order", "20000", "1")
    def search(candidates: Int): List[String] = List(candidates.toString, "relaxed_order", "2147483647", "8")

    testApp.txManager.withFaceVector(scanSettings) shouldBe faces(100)
    testApp.txManager.withFaceVectorReadOnly(scanSettings) shouldBe faces(100)
    testApp.txManager.withVectorSearch(limit = 400)(scanSettings) shouldBe search(400)
    testApp.txManager.withVectorSearch(limit = 5000)(scanSettings) shouldBe search(1000)
    testApp.txManager.withVectorSearch(limit = 10)(scanSettings) shouldBe search(100)
    testApp.txManager.withVectorSearch(limit = 10) {
      query("SELECT current_setting('transaction_read_only') AS v").head("v")
    } shouldBe "on"

    withSetting(Settings.FACE_RECOGNITION_HNSW_EF_SEARCH, "150") {
      testApp.txManager.withFaceVector(scanSettings) shouldBe faces(150)
      testApp.txManager.withVectorSearch(limit = 10)(scanSettings) shouldBe search(150)
    }

    testApp.txManager.withVectorSearch(limit = 400) {
      testApp.txManager.withFaceVectorReadOnly(scanSettings) shouldBe search(400)
    }
    testApp.txManager.withFaceVector {
      scanSettings shouldBe faces(100)
      testApp.txManager.withVectorSearch(limit = 400)(scanSettings) shouldBe search(400)
    }
  }

  test("A nested search joins the vector search's read transaction") {

    /**
     * Setup:
     *
     * A vector search with a second vector search and a plain read transaction nested in it, each reading its connection.
     *
     * Assertions:
     *
     * The three run on one connection, which refuses writes, and none is left behind once the outermost ends.
     */
    def refusesWrites: Boolean =
      if (isSqlite) query("PRAGMA query_only").head("query_only").toString == "1"
      else query("SELECT current_setting('transaction_read_only') AS v").head("v") == "on"

    val connections = testApp.txManager.withVectorSearch(limit = 10) {
      refusesWrites shouldBe true
      List(
        RequestContext.getConn,
        testApp.txManager.withVectorSearch(limit = 20)(RequestContext.getConn),
        testApp.txManager.asReadOnly(RequestContext.getConn))
    }
    connections.distinct.size shouldBe 1
    RequestContext.conn.value shouldBe None
  }

  /** What `sql` copies out through the driver's `CopyManager`, and the rows it says it wrote, as the database copy does it */
  private def copyOut(conn: Connection, sql: String, to: OutputStream = OutputStream.nullOutputStream): Long =
    conn.unwrap(classOf[PGConnection]).getCopyAPI.copyOut(s"COPY ($sql) TO STDOUT", to)

  private def vacuumInto(conn: Connection, file: Path): Unit = {
    val statement = conn.prepareStatement("VACUUM INTO ?")
    try {
      statement.setString(1, file.toString)
      statement.execute(): Unit
    } finally statement.close()
  }

  /** A path in the test folder for a copy of a SQLite database, which `VACUUM INTO` creates */
  private def withCopyPath[A](f: Path => A): A = {
    val dir = Files.createDirectories(Paths.get(testApp.config.getString(Const.Conf.TEST_DIR)).toAbsolutePath)
    val file = Files.createTempDirectory(dir, "snapshot").resolve("copy.db")
    try f(file)
    finally {
      List("", "-journal", "-wal", "-shm").foreach(suffix => Files.deleteIfExists(Paths.get(s"$file$suffix")))
      Files.delete(file.getParent)
    }
  }

  test("A snapshot holds one moment of the database while writers commit, and takes no pooled connection") {

    /**
     * Setup:
     *
     * A transaction manager of its own, with one connection to read and one to write (the same one on PostgreSQL), and a thread
     * that adds assets, one per transaction, through it for as long as the snapshot is open. On PostgreSQL the snapshot copies
     * the Library's assets out twice, on SQLite it copies the whole database into a file, in both cases with commits before and
     * after.
     *
     * Assertions:
     *
     * The writer goes on, so the snapshot holds none of the manager's connections. PostgreSQL's two copies hold the same assets,
     * fewer than there are at the end, and no statement has a time limit. SQLite's file has every table of the database and
     * passes the integrity checks, the full-text index's against its documents included, and each asset in it has its document.
     */
    val config = List(Const.Conf.POSTGRES_POOL_SIZE, Const.Conf.SQLITE_READ_POOL_SIZE).foldLeft(testApp.config) {
      (config, key) => config.withValue(key, ConfigValueFactory.fromAnyRef(1))
    }
    val manager = new TransactionManager(config, None, () => Some(testApp.settings.server))
    val libraryId = testContext.repository.persistedId
    def countIn(table: String): Int =
      query(s"SELECT count(*) AS n FROM $table WHERE repository_id = ?", libraryId).head("n").toString.toInt
    def tables: Set[String] = query("SELECT name FROM sqlite_master WHERE type = 'table'").map(_("name").toString).toSet

    val committed = new AtomicInteger()
    val isDone = new AtomicBoolean()
    def awaitCommit(): Unit = {
      val before = committed.get
      Eventually.eventually(Eventually.timeout(Span(20, Seconds)))(committed.get should be > before): Unit
    }

    try
      withCopyPath {
        copy =>
          val (writer, failure) = onAnotherThread {
            while (!isDone.get) {
              manager.withTransactionWithin(java.time.Duration.ofSeconds(5))(testContext.insertAsset())
              committed.incrementAndGet()
            }
          }
          val copied =
            try
              manager.withSnapshot {
                conn =>
                  awaitCommit()
                  if (isSqlite) {
                    vacuumInto(conn, copy)
                    awaitCommit()
                    None
                  } else {
                    def assets = copyOut(conn, s"SELECT id FROM asset WHERE repository_id = '$libraryId'")
                    val first = assets
                    awaitCommit()
                    assets shouldBe first
                    RequestContext.conn.withValue(Some(conn)) {
                      query("SHOW statement_timeout").head("statement_timeout") shouldBe "0"
                    }
                    Some(first.toInt)
                  }
              }
            finally {
              isDone.set(true)
              joined(writer)
            }
          failure.get.foreach(throw _)

          val inSnapshot = copied.getOrElse {
            val tablesCopied = manager.asReadOnly(tables)
            val copyConfig = config.withValue(Const.Conf.SQLITE_URL, ConfigValueFactory.fromAnyRef(s"jdbc:sqlite:$copy"))
            val ofCopy = new TransactionManager(copyConfig, None, () => None)
            try
              ofCopy.withTransaction {
                tables shouldBe tablesCopied
                query("PRAGMA integrity_check").head("integrity_check") shouldBe "ok"
                // Rank 1 has FTS5 compare the index with the documents it was made from; a difference fails the statement
                update("INSERT INTO search_document_fts (search_document_fts, rank) VALUES ('integrity-check', 1)")
                countIn("search_document") shouldBe countIn("asset")
                countIn("asset")
              }
            finally ofCopy.shutdown()
          }
          inSnapshot should be > 0
          inSnapshot should be < manager.asReadOnly(countIn("asset"))
      }
    finally manager.shutdown()
  }

  // On SQLite the copy sometimes goes on for minutes, for a reason not known: seen on macOS and Linux in CI only
  test("Ending the snapshots stops a database copy that is under way", Flaky) {

    /**
     * Setup:
     *
     * A copy that takes minutes, made in a snapshot on another thread: on PostgreSQL a `COPY` whose rows come slowly, on SQLite a
     * `VACUUM INTO` held back at each of its steps. The snapshots are ended once it is under way.
     *
     * Assertions:
     *
     * The copy fails within seconds, and so does a later statement of its snapshot. The next snapshot opens.
     */
    val underWay = new CountDownLatch(1)
    val later = new AtomicReference[Option[Throwable]](None)
    withCopyPath {
      copy =>
        val (copying, failure) = onAnotherThread(testApp.txManager.withSnapshot {
          conn =>
            try
              if (isSqlite) {
                ProgressHandler.setHandler(
                  conn,
                  1,
                  new ProgressHandler {
                    override def progress(): Int = {
                      underWay.countDown()
                      Thread.sleep(50)
                      0
                    }
                  })
                vacuumInto(conn, copy)
              } else
                copyOut(
                  conn,
                  // Rows wide enough for the server to send each as it comes
                  "SELECT repeat('x', 10000), pg_sleep(0.1) FROM generate_series(1, 3000)",
                  new OutputStream {
                    override def write(byte: Int): Unit = underWay.countDown()
                  }
                )
            finally
              later.set(try { conn.createStatement().execute("SELECT 1"); None }
              catch { case e: SQLException => Some(e) })
        })
        underWay.await(20, TimeUnit.SECONDS) shouldBe true

        val started = System.nanoTime
        testApp.txManager.endSnapshots()
        joined(copying)
        (System.nanoTime - started).nanos.toSeconds should be < 10L
        failure.get.get shouldBe a[SQLException]
        later.get.isDefined shouldBe true
    }

    testApp.txManager.withSnapshot(_.createStatement().executeQuery("SELECT 1").next()) shouldBe true
  }
}
