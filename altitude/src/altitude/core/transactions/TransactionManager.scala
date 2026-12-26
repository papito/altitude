package altitude.core.transactions

import com.typesafe.config.Config
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.net.URL
import java.nio.file.Files
import java.nio.file.Paths
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.SQLTimeoutException
import java.sql.SQLTransientConnectionException
import java.sql.Statement
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteConnection
import org.sqlite.SQLiteDataSource

import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationLong
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.Const
import altitude.core.LibraryBusyException
import altitude.core.NativeLibraries
import altitude.core.QueryTimeoutException
import altitude.core.RequestContext
import altitude.core.ThreadVariable
import altitude.core.models.SceneModel
import altitude.core.models.ServerSettings

object TransactionManager:

  /** The most candidates pgvector lets a scan of an HNSW index keep (`hnsw.ef_search`) */
  private val HNSW_MAX_EF_SEARCH = 1000

  /** How long a SQLite connection waits on a lock another connection of the file holds before it fails with `SQLITE_BUSY` */
  private val SQLITE_BUSY_TIMEOUT_MS = 10000

  /** `hnsw.max_scan_tuples` at its highest: no cap on the tuples a scan visits */
  private val HNSW_UNCAPPED_SCAN_TUPLES = Int.MaxValue

  /**
   * The memory an iterative vector-search scan may hold, as a multiple of `work_mem` (`hnsw.scan_mem_multiplier`); past it the
   * scan stops. Measured on pgvector 0.8.2: a scan to the end of a million-vector, 768-dimension index takes 128-192 MB and about
   * 14 s. With 64 MB of `work_mem`, a multiplier of 1 finds a third of the rows that pass the filter, 2 two thirds, 3 or more all
   * of them. At 8 (512 MB) the read statement timeout ends such a scan long before its memory does.
   */
  private val HNSW_SCAN_MEM_MULTIPLIER = 8

  /** A wait for a pooled connection longer than this, HikariCP's own timeout, is logged */
  private val SLOW_CONNECTION_WAIT_MS = 30000L

  /** PostgreSQL's SQLState for a transaction it ended to break a deadlock */
  private val DEADLOCK_DETECTED = "40P01"

  /** PostgreSQL's SQLStates for a lock wait past `lock_timeout` and a statement past `statement_timeout` */
  private val LOCK_NOT_AVAILABLE = "55P03"
  private val QUERY_CANCELED = "57014"

  /**
   * Whether `e`, or an exception it wraps, is a bounded write's time running out: no connection lent in time
   * (`SQLTransientConnectionException`), no time left for a statement or the commit (`SQLTimeoutException`, [[millisLeft]]), and
   * on PostgreSQL a lock or a statement past the limit it was given (a read turns the second into a `QueryTimeoutException`,
   * `Db.withinTimeLimit`)
   */
  private def isWaitRunOut(e: Throwable): Boolean =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).exists {
      case _: SQLTransientConnectionException | _: SQLTimeoutException | _: QueryTimeoutException => true
      case sql: SQLException => sql.getSQLState == LOCK_NOT_AVAILABLE || sql.getSQLState == QUERY_CANCELED
      case _ => false
    }

  /**
   * The whole milliseconds a write with a `deadline` has left. With none, its time has run out: a `SQLTimeoutException`, which
   * fails what was about to wait (a borrow, a statement, the commit) before it starts. Never 0, which PostgreSQL and HikariCP
   * take for no limit at all.
   */
  def millisLeft(deadline: Deadline): Long =
    val millis = deadline.timeLeft.toMillis
    if millis <= 0 then throw SQLTimeoutException("The write's time limit has run out")
    millis

  /**
   * A pool and its turns: a fair semaphore of a permit per connection, taken before HikariCP is asked for one and given back once
   * the connection is. HikariCP waits for a connection as long as its pool's one timeout; a turn bounds each borrow by its own
   * wait, so a write with a deadline waits no longer than the time it has left, and the borrowers queue in the order they came.
   * With a turn taken a connection is free, and HikariCP lends it at once, unless it is still being opened.
   */
  final private class Pool(val source: HikariDataSource):
    private val turns = Semaphore(source.getMaximumPoolSize, true)

    /** The pool's own wait for a connection: HikariCP's timeout, which a borrow with no wait of its own keeps */
    val timeoutMs: Long = source.getConnectionTimeout

    /** A connection, waiting at most `waitMs` for a turn, then failing as HikariCP does, with no connection taken */
    def borrow(waitMs: Long): Connection =
      if !turns.tryAcquire(waitMs, TimeUnit.MILLISECONDS) then
        throw SQLTransientConnectionException(
          s"${source.getPoolName} - Connection is not available, request timed out after ${waitMs}ms.")
      try source.getConnection
      catch
        case ex: Throwable =>
          turns.release()
          throw ex

    /** Returns a borrowed connection to the pool, and its turn */
    def giveBack(conn: Connection): Unit =
      try conn.close()
      finally turns.release()

    /** Closes a borrowed connection for good, for the pool to replace, and gives its turn back */
    def evict(conn: Connection): Unit =
      try source.evictConnection(conn)
      finally turns.release()

  /** What `read` makes of each row that `sql` answers, for where no DAO can run */
  def rowsOf[A](conn: Connection, sql: String)(read: ResultSet => A): List[A] =
    Using.resource(conn.createStatement()) {
      statement =>
        val rows = statement.executeQuery(sql)
        Iterator.continually(rows).takeWhile(_.next()).map(read).toList
    }

  /** Runs one statement, or a whole script on PostgreSQL, for where no DAO can run */
  def execute(conn: Connection, sql: String): Unit = Using.resource(conn.createStatement())(_.execute(sql)): Unit

  /** A few of the tables of a SQLite database that have a row which refers to one that is not there, each with the table it names */
  def brokenReferences(conn: Connection): List[String] =
    rowsOf(conn, """SELECT DISTINCT "table", parent FROM pragma_foreign_key_check LIMIT 5""") {
      row => s"${row.getString(1)} to ${row.getString(2)}"
    }

  /** Whether `e`, or an exception it wraps (`BaseDao.statementFailed` wraps the driver's), ended its transaction in a deadlock */
  private def isDeadlockVictim(e: Throwable): Boolean =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).exists {
      case sql: SQLException => sql.getSQLState == DEADLOCK_DETECTED
      case _ => false
    }

  /**
   * The system property naming a folder that holds this platform's sqlite-vector build. The Docker image sets it to the folder
   * its native libraries are put in when the image is built, and a native jar's start to the folder it unpacks them into
   * (`NativeLibraries`).
   */
  val NATIVE_DIR_PROPERTY = "altitude.native.dir"

  /**
   * The sqlite-vector build for this platform, as a file SQLite can load: the one in `nativeDir` (the value of
   * [[NATIVE_DIR_PROPERTY]]; an empty one counts as unset), which must hold it, since nothing is then taken from the classpath;
   * without a folder, the build on the classpath, which `locate` finds. That one must be a file, as it is in a classes folder
   * (Mill's `run`, the tests): SQLite loads an extension only from a file, and a build inside a jar is refused, naming the jar. A
   * platform jar's start (`./mill altitude.platformJar`) has unpacked it and set the property; any jar without an
   * `Altitude-Build` in its manifest runs on SQLite only with the property set.
   */
  def vectorExtensionPath(nativeDir: Option[String], locate: String => URL = getClass.getResource): String =
    val os = sys.props.getOrElse("os.name", "").toLowerCase
    val arch = sys.props.getOrElse("os.arch", "").toLowerCase

    // The one Mac build is Apple Silicon's: an Intel Mac runs the Docker image, so nothing loads a build of its own
    val (platformDir, extName) =
      if os.contains("mac") || os.contains("darwin") then ("macos-arm64", "vector.dylib")
      else if os.contains("win") then ("windows-x86", "vector.dll")
      else
        // Linux / other Unix
        val dir = if arch.contains("aarch64") || arch.contains("arm") then "linux-arm64" else "linux-x86"
        (dir, "vector.so")

    nativeDir.filter(_.nonEmpty) match
      case Some(dir) =>
        val file = Paths.get(dir).toAbsolutePath.resolve(extName)
        if !Files.isRegularFile(file) then
          throw IllegalStateException(s"$NATIVE_DIR_PROPERTY names $dir, but the sqlite-vector extension is not there: $file")
        file.toString
      case None =>
        val resource = s"/sqlite-vector/$platformDir/$extName"
        val url = Option(locate(resource)).getOrElse {
          throw IllegalStateException(s"The sqlite-vector extension is not on the classpath: $resource")
        }
        if url.getProtocol != "file" then
          throw IllegalStateException(
            s"The sqlite-vector extension is inside $url, and SQLite loads an extension only from a file. This jar's " +
              s"manifest has no ${NativeLibraries.BUILD}, so nothing unpacked it: start a native jar " +
              s"(./mill altitude.platformJar), or set $NATIVE_DIR_PROPERTY to a folder that holds $extName.")
        Paths.get(url.toURI).toString

/**
 * Connections and transactions. A transaction runs on a connection borrowed from a HikariCP pool and carried by
 * `RequestContext.conn`; one started inside another on the same thread joins it, and a thread started inside one is outside it.
 *
 * PostgreSQL has one pool. A read transaction is `REPEATABLE READ, READ ONLY` (one snapshot), limited by the read statement
 * timeout Setting; a write is the default `READ COMMITTED`.
 *
 * SQLite has a read pool and a one-connection write pool over the same file. Writes begin `IMMEDIATE`, so the single write
 * connection queues writers in the process instead of failing them with `SQLITE_BUSY`; a writer that waits longer than
 * `db.sqlite.write_connection_timeout` for it fails. Read connections refuse writes (`query_only`): a write nested in a read
 * transaction would otherwise be discarded by its closing rollback. Only the write connection refreshes the statistics.
 *
 * Read transactions end with a rollback. An `explainer` (development only) wraps each connection in an [[ExplainingConnection]].
 * `settings` is read as each transaction begins. It is None before the first load, when a fresh database's schema is created, and
 * throughout a Migration. No statement has a time limit then, whatever the PostgreSQL server, the role or `db.postgres.options`
 * say.
 */
class TransactionManager(val config: Config, explainer: Option[SqlExplainer], settings: () => Option[ServerSettings]):

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val engine: String = config.getString(Const.Conf.DB_ENGINE)

  // The vector search limit this thread's transaction is set up for ([[settingUpVectorSearch]]); 0 for face vectors
  private val vectorSearchLimit = new ThreadVariable[Option[Int]](None)

  // The actions `afterCommit` registered in the thread's outermost transaction, which runs them once it has committed
  private val afterCommitActions = new ThreadVariable[Option[ListBuffer[() => Unit]]](None)

  // The connections that `withSnapshot` has lent, for `endSnapshots`
  private val snapshots = mutable.Set[Connection]()

  // Whether the pools were opened, so that a manager that never ran a transaction has nothing to close
  @volatile private var isOpen = false

  // The SQLite connections, as opened, whose vector columns are registered ([[registerVectorColumns]]). Weak, so a connection its
  // pool closes leaves it.
  private val vectorReady =
    java.util.Collections.synchronizedSet(
      java.util.Collections.newSetFromMap(java.util.WeakHashMap[Connection, java.lang.Boolean]()))

  /**
   * The read pool and the write pool, the same one on PostgreSQL. Opened on first use, as a manager that only lends connections
   * outside the pools needs neither.
   */
  private lazy val pools: (TransactionManager.Pool, TransactionManager.Pool) =
    val opened = engine match
      case Const.DbEngineName.POSTGRES =>
        val pool = TransactionManager.Pool(postgresPool())
        (pool, pool)
      case Const.DbEngineName.SQLITE =>
        val readPoolSize = config.getInt(Const.Conf.SQLITE_READ_POOL_SIZE)
        (
          TransactionManager.Pool(sqlitePool("sqlite-read", readPoolSize, isReadPool = true)),
          TransactionManager.Pool(sqlitePool("sqlite-write", 1, isReadPool = false)))
      case other => throw IllegalArgumentException(s"Unknown datasource [$other]")
    isOpen = true
    opened

  private def poolFor(readOnly: Boolean): TransactionManager.Pool = if readOnly then pools._1 else pools._2

  /**
   * Lends `f` a connection of the read or the write pool with a transaction of its own begun, and returns it to its pool once `f`
   * ends: `f` commits or rolls back.
   */
  def withConnection[A](readOnly: Boolean)(f: Connection => A): A =
    val pool = poolFor(readOnly)
    val conn = connection(pool, readOnly, deadline = None)
    try f(conn)
    finally pool.giveBack(conn)

  /**
   * A connection borrowed from `pool` with a transaction of its own begun, for the caller to give back. A write with a `deadline`
   * waits for it no longer than the time left, and its statements are bounded by it ([[DeadlineConnection]]); any other borrow
   * waits as long as its pool's timeout.
   */
  private def connection(pool: TransactionManager.Pool, readOnly: Boolean, deadline: Option[Deadline]): Connection =
    val waitStarted = System.nanoTime
    val conn = pool.borrow(deadline.fold(pool.timeoutMs)(TransactionManager.millisLeft))
    val waitedMs = (System.nanoTime - waitStarted).nanos.toMillis
    // SQLite's writers queue for the one write connection, so a long write holds up every writer behind it
    if waitedMs > TransactionManager.SLOW_CONNECTION_WAIT_MS then
      logger.warn(s"Waited ${waitedMs / 1000} s for a connection of the ${pool.source.getPoolName} pool")
    logger.trace(s"Borrowed connection $conn. Read-only: $readOnly")

    try
      // On SQLite this begins the transaction, IMMEDIATE on the write connection
      conn.setAutoCommit(false)
      if engine == Const.DbEngineName.POSTGRES then
        val loaded = settings()
        if readOnly then beginPostgresRead(conn, loaded.fold(0)(_.dbPostgresReadStatementTimeout))
        else if loaded.isEmpty then liftTimeLimit(conn)
      if engine == Const.DbEngineName.SQLITE then registerVectorColumns(conn.unwrap(classOf[SQLiteConnection]))
      val bounded = deadline.fold(conn)(DeadlineConnection(conn, _, isPostgres = engine == Const.DbEngineName.POSTGRES))
      explainer.fold(bounded)(ExplainingConnection(bounded, _))
    catch
      case ex: Exception =>
        // Closed and replaced rather than returned: a connection whose setup failed (a vector column it cannot register) would
        // fail every transaction it is lent to
        pool.evict(conn)
        throw ex

  /**
   * The transaction's own settings, before its first statement; `SET LOCAL` ends with the transaction. A limit of 0 is none,
   * whatever `db.postgres.options` or the server's own default says.
   */
  private def beginPostgresRead(conn: Connection, timeLimitSeconds: Int): Unit =
    val statement = conn.createStatement()
    try
      statement.execute(
        "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY; " +
          s"SET LOCAL statement_timeout = ${timeLimitSeconds * 1000L}")
    finally statement.close()

  /** Lifts the time limit of a PostgreSQL write's statements until its transaction ends */
  private def liftTimeLimit(conn: Connection): Unit =
    TransactionManager.execute(conn, "SET LOCAL statement_timeout = 0")

  def withTransaction[A](f: => A): A =
    if isInTransaction then f else transaction(readOnly = false)(f)

  /**
   * [[withTransaction]] for a write a client waits on with a time limit of its own (Curation's): the whole transaction has
   * `limit` from its call, a deadline the borrow of its connection, each statement and its commit share, so it gives up rather
   * than run past it, and then nothing of it is saved. The client hears a refusal and never gives up on a write that then
   * commits. The borrow waits for its pool no longer than the time left (on SQLite the one write connection, behind the writers
   * queued for it). Before each statement the time left is checked, and on PostgreSQL it becomes the statement's `lock_timeout`
   * and `statement_timeout`, so the waits on its rows and turns (advisory locks) together stay within it
   * ([[DeadlineConnection]]); a commit with none left rolls back. A wait run out rolls the transaction back and is a
   * [[LibraryBusyException]]. Joined to an outer transaction, it is bounded as that one is.
   */
  def withTransactionWithin[A](limit: java.time.Duration)(f: => A): A =
    if isInTransaction then f
    else
      try transaction(readOnly = false, deadline = Some(Deadline.now + limit.toNanos.nanos))(f)
      catch
        case ex: Exception if TransactionManager.isWaitRunOut(ex) =>
          logger.info(s"A write gave up after waiting up to ${limit.toMillis} ms for the database: ${ex.getMessage}")
          throw LibraryBusyException(Const.Msg.Err.LIBRARY_BUSY)

  /**
   * [[withTransaction]] for a write whose failure costs more than running it again (an import's completion, whose failure
   * discards the asset): when PostgreSQL ends it as a deadlock's victim it runs again, after its rollback, up to `attempts` runs
   * in all, each retry a WARN naming `what` and the deadlock, so a lock-order bug still shows. Joined to an outer transaction it
   * runs once: the victim's rollback is the whole transaction's, so only the outermost wrapper can run it again.
   */
  def withTransactionRetryingDeadlocks[A](what: => String, attempts: Int)(f: => A): A =
    def run(attempt: Int): A =
      try withTransaction(f)
      catch
        case e: Exception if attempt < attempts && TransactionManager.isDeadlockVictim(e) =>
          logger.warn(s"$what was ended to break a deadlock; running it again, attempt ${attempt + 1} of $attempts", e)
          run(attempt + 1)

    if isInTransaction then f else run(attempt = 1)

  /**
   * [[withTransaction]] for a script that may rebuild a table, SQLite's way to change a constraint: the rows are copied to a new
   * table, the old one is dropped, and the new one gets its name. With foreign keys on, the drop would delete every row that
   * refers to the old table (`ON DELETE CASCADE`). On SQLite they are therefore off for this transaction, and a broken reference
   * fails it before its commit. SQLite's temporary data is in files, as it can grow as large as the table that a statement
   * rewrites.
   */
  def withTableRebuilds[A](f: => A): A = engine match
    case Const.DbEngineName.SQLITE =>
      require(!isInTransaction, "Foreign keys cannot be turned off inside a transaction")
      transaction(readOnly = false) {
        setUpTableRebuilds()
        val result = f
        requireReferences()
        result
      }
    case _ => withTransaction(f)

  /**
   * Turns foreign keys off and puts temporary data in files for the thread's SQLite write transaction, before it does anything.
   * The pool then replaces the connection rather than lend it again, so no other transaction runs so.
   */
  private def setUpTableRebuilds(): Unit =
    pools._2.source.getHikariPoolMXBean.softEvictConnections()

    // SQLite does not turn foreign keys off inside a transaction, so this one ends and another begins
    val conn = RequestContext.getConn
    conn.setAutoCommit(true)
    TransactionManager.execute(conn, "PRAGMA foreign_keys = OFF")
    TransactionManager.execute(conn, "PRAGMA temp_store = FILE")
    conn.setAutoCommit(false)

  /** Fails, naming a few of the tables, if a row of the SQLite database refers to one that is not there */
  private def requireReferences(): Unit =
    val broken = TransactionManager.brokenReferences(RequestContext.getConn)
    if broken.nonEmpty then
      throw IllegalStateException(s"The change would leave broken references between tables: ${broken.mkString(", ")}")

  /**
   * A write transaction set up to search face vectors ([[vectorSearchSetup]]). On SQLite, whose connections register the vector
   * columns themselves ([[registerVectorColumns]]), it is a plain write transaction.
   */
  def withFaceVector[A](f: => A): A = withTransaction(settingUpVectorSearch(limit = 0)(f))

  /**
   * [[withFaceVector]] as a read transaction (`SET LOCAL` is allowed in one), for a search that stores nothing: one snapshot on
   * PostgreSQL, and SQLite's write connection stays free.
   */
  def withFaceVectorReadOnly[A](f: => A): A = asReadOnly(settingUpVectorSearch(limit = 0)(f))

  /**
   * A read transaction set up to find the `limit` nearest rows that pass the statement's filters (Describe search, merge
   * suggestions)
   */
  def withVectorSearch[A](limit: Int)(f: => A): A = asReadOnly(settingUpVectorSearch(limit)(f))

  /**
   * Runs `f` with the thread's transaction set up for a vector search of up to `limit` rows (0 for face vectors). A nested call
   * sets it up again only for a higher limit, which then stays: `SET LOCAL` lasts until the transaction ends, and a setup for
   * more rows serves a smaller search too.
   */
  private def settingUpVectorSearch[A](limit: Int)(f: => A): A =
    if vectorSearchLimit.value.exists(_ >= limit) then f
    else
      vectorSearchSetup(limit) match
        case Nil => f
        case statements =>
          val statement = RequestContext.getConn.createStatement()
          try statements.foreach(statement.execute)
          finally statement.close()
          vectorSearchLimit.withValue(Some(limit))(f)

  /**
   * The statements a transaction runs before searching a vector column for up to `limit` rows. On PostgreSQL a scan keeps the
   * larger of the vector index search width Setting and `limit` as candidates (`hnsw.ef_search`, capped at pgvector's most), and
   * goes on past them (`hnsw.iterative_scan`), since the statement's filters (repository, bad matches, trash) apply after the
   * index is read. The Setting is read as the setup runs, so a save later in the same transaction can leave a face's match count
   * out of step with it, which `relaxed_order` tolerates.
   *
   * A search with a limit must not stop short while matching rows remain, as pgvector's scan caps would have it (20,000 tuples,
   * which a wide search's candidates alone can pass, and `work_mem`): it lifts the first and raises the second
   * ([[TransactionManager.HNSW_SCAN_MEM_MULTIPLIER]]). A search with none (`limit` 0), for the few nearest Faces, keeps the caps.
   * SQLite's scans are exact and need nothing.
   */
  private def vectorSearchSetup(limit: Int): List[String] = engine match
    case Const.DbEngineName.SQLITE => Nil
    case Const.DbEngineName.POSTGRES =>
      // Nothing is known of the Setting before the Settings are first loaded: a search of the face vectors then sets none
      val candidates = (settings().map(_.faceRecognitionHnswEfSearch).toList ++ Option.when(limit > 0)(limit)).maxOption
      val uncapped =
        if limit > 0 then
          List(
            s"SET LOCAL hnsw.max_scan_tuples = ${TransactionManager.HNSW_UNCAPPED_SCAN_TUPLES}",
            s"SET LOCAL hnsw.scan_mem_multiplier = ${TransactionManager.HNSW_SCAN_MEM_MULTIPLIER}"
          )
        else Nil
      candidates.map(count => s"SET LOCAL hnsw.ef_search = ${count.min(TransactionManager.HNSW_MAX_EF_SEARCH)}").toList ++
        ("SET LOCAL hnsw.iterative_scan = relaxed_order" :: uncapped)

  def asReadOnly[A](f: => A): A =
    if isInTransaction then f else transaction(readOnly = true)(f)

  /**
   * Runs `f` under a savepoint of the thread's transaction and answers what it returns. When `undo` holds of that, the
   * transaction is rolled back to the savepoint first, undoing what `f` did, the row locks it took on PostgreSQL included, so a
   * caller that locked the wrong rows can take them again in its order rather than add to what it holds. On SQLite, whose one
   * write connection serializes the writers, there are no row locks to give back.
   */
  def undoingIf[A](f: => A)(undo: A => Boolean): A =
    require(isInTransaction, "A savepoint needs a transaction")
    val conn = RequestContext.getConn
    val savepoint = conn.setSavepoint()
    val result = f
    if undo(result) then conn.rollback(savepoint)
    conn.releaseSavepoint(savepoint)
    result

  /**
   * Runs `action` once the thread's outermost transaction has committed, with no connection held, or at once outside a
   * transaction; a rollback (as every read transaction ends) drops it. For what must not happen unless the change does, such as a
   * log line. A throwing action is logged, never thrown: it fails neither its caller, nor the transaction, nor the actions after
   * it.
   */
  def afterCommit(action: => Unit): Unit =
    afterCommitActions.value match
      case Some(actions) => actions += (() => action)
      case None => runAfterCommit(List(() => action))

  /**
   * Runs `f` in a transaction of its own, on a connection the thread holds until `f` ends. A write is committed; a read has
   * nothing to keep and is rolled back, as is a transaction that failed.
   */
  private def transaction[A](readOnly: Boolean, deadline: Option[Deadline] = None)(f: => A): A =
    val pool = poolFor(readOnly)
    val conn = connection(pool, readOnly, deadline)
    val actions = ListBuffer[() => Unit]()

    val res =
      try
        val res = RequestContext.conn.withValue(Some(conn))(afterCommitActions.withValue(Some(actions))(f))
        if readOnly then rollback(conn)
        else
          // A write past its deadline is rolled back, unsaved: its client has given up on it
          deadline.foreach(TransactionManager.millisLeft)
          conn.commit()
        res
      catch
        case ex: Exception =>
          rollback(conn)
          throw ex
      finally pool.giveBack(conn)

    if !readOnly then runAfterCommit(actions.toList)
    res

  private def runAfterCommit(actions: List[() => Unit]): Unit =
    actions.foreach {
      action =>
        try action()
        catch case NonFatal(ex) => logger.warn(s"An action after a commit failed: ${ex.getMessage}", ex)
    }

  /** A failure is logged, never thrown: the caller gets the failure of the transaction, not of its rollback */
  private def rollback(conn: Connection): Unit =
    try conn.rollback()
    catch case NonFatal(ex) => logger.warn(s"Could not roll back a transaction: ${ex.getMessage}")

  /**
   * Lets SQLite refresh the statistics of the tables that need them, on the write connection between transactions; PostgreSQL's
   * autovacuum analyzes on its own. A failure is logged, never thrown: the statistics are a planner's aid.
   */
  def optimize(): Unit =
    if engine != Const.DbEngineName.SQLITE then return

    try
      val writePool = pools._2
      val conn = writePool.borrow(writePool.timeoutMs)
      try
        val statement = conn.createStatement()
        try statement.execute("PRAGMA optimize")
        finally statement.close()
      finally writePool.giveBack(conn)
      logger.trace("SQLite statistics optimized")
    catch case NonFatal(ex) => logger.warn(s"Could not optimize SQLite statistics: ${ex.getMessage}")

  /**
   * Lends `f` a read-only connection opened outside the pools and closed after it, for a copy of the whole database: however long
   * that takes, no transaction waits for the connection and no leak is reported. It is not the thread's transaction, so a DAO
   * cannot run on it.
   *
   * On PostgreSQL a `REPEATABLE READ, READ ONLY` transaction with no statement timeout has begun, so every statement sees the
   * database as of the first. On SQLite the connection is in autocommit, since `VACUUM INTO`, a snapshot in itself, cannot run in
   * a transaction, and it has no vector extension, which `VACUUM INTO` does not need.
   */
  def withSnapshot[A](f: Connection => A): A =
    Using.resource(openOutsidePools(readOnly = true)) {
      conn =>
        if engine == Const.DbEngineName.POSTGRES then
          conn.setAutoCommit(false)
          beginPostgresRead(conn, timeLimitSeconds = 0)
        snapshots.synchronized(snapshots += conn)
        try f(conn)
        finally snapshots.synchronized(snapshots -= conn): Unit
    }

  /**
   * Ends every open snapshot from another thread, for a stop: the statement under way fails, and so does any later one. A
   * snapshot opened afterwards is not ended, so its caller checks for a stop once it has the connection. The lock keeps
   * [[withSnapshot]] from closing a connection meanwhile: SQLite may crash when one is interrupted as it closes.
   */
  def endSnapshots(): Unit = snapshots.synchronized {
    snapshots.filterNot(_.isClosed).foreach {
      conn =>
        // SQLite's `close` waits for the statement under way, PostgreSQL's cuts it off. JDBC's `abort` does nothing on SQLite,
        // and on PostgreSQL throws under a JDK without a security manager.
        if engine == Const.DbEngineName.SQLITE then conn.unwrap(classOf[SQLiteConnection]).getDatabase.interrupt()
        conn.close()
    }
  }

  /**
   * Lends `f` a connection opened outside the pools, as [[withSnapshot]] does, with a write transaction begun that has no time
   * limit, for loading a whole database. It is committed once `f` ends, and rolled back if `f` fails. On SQLite nothing is left
   * beside the file, which can then be moved. The vector extension is not loaded.
   */
  def withLoading[A](f: Connection => A): A =
    Using.resource(openOutsidePools(readOnly = false)) {
      conn =>
        conn.setAutoCommit(false)
        if engine == Const.DbEngineName.POSTGRES then liftTimeLimit(conn)
        try
          val result = f(conn)
          conn.commit()
          result
        catch
          case e: Throwable =>
            rollback(conn)
            throw e
    }

  private def openOutsidePools(readOnly: Boolean): Connection = engine match
    case Const.DbEngineName.POSTGRES =>
      val properties = java.util.Properties()
      properties.setProperty("user", config.getString(Const.Conf.POSTGRES_USER))
      properties.setProperty("password", config.getString(Const.Conf.POSTGRES_PASSWORD))
      properties.setProperty("options", config.getString(Const.Conf.POSTGRES_OPTIONS))
      // The detail of an error can quote the whole row that is loaded, a password hash included, and errors are logged
      if !readOnly then properties.setProperty("logServerErrorDetail", "false")
      DriverManager.getConnection(config.getString(Const.Conf.POSTGRES_URL), properties)
    case _ =>
      val sqliteConfig = SQLiteConfig()
      // Not `query_only`, which would refuse to write the copy too
      if readOnly then sqliteConfig.setReadOnly(true)
      else sqliteConfig.setJournalMode(SQLiteConfig.JournalMode.DELETE)
      sqliteConfig.setBusyTimeout(TransactionManager.SQLITE_BUSY_TIMEOUT_MS)
      sqliteConfig.createConnection(config.getString(Const.Conf.SQLITE_URL))

  def shutdown(): Unit =
    if !isOpen then return

    val (readPool, writePool) = pools
    Set(readPool, writePool).foreach(_.source.close())
    logger.debug("Connection pools closed")

  private def isInTransaction: Boolean = RequestContext.conn.value.isDefined

  /** What every pool has: its name, its size, and the time after which a connection still held is reported as a leak */
  private def poolConfig(name: String, size: Int): HikariConfig =
    val hikari = new HikariConfig()
    hikari.setPoolName(name)
    hikari.setMaximumPoolSize(size)
    hikari.setLeakDetectionThreshold(config.getDuration(Const.Conf.DB_POOL_LEAK_DETECTION_THRESHOLD).toMillis)
    hikari

  /**
   * The PostgreSQL pool. Unless `db.postgres.pool_size` says otherwise, it has a connection per core, for requests running at
   * once, plus six for the import pipeline (a transaction at most per database stage of a repository's import), and never fewer
   * than 10.
   */
  private def postgresPool(): HikariDataSource =
    val hikari = poolConfig(
      "postgres",
      if config.hasPath(Const.Conf.POSTGRES_POOL_SIZE) then config.getInt(Const.Conf.POSTGRES_POOL_SIZE)
      else math.max(10, Runtime.getRuntime.availableProcessors + 6)
    )
    hikari.setJdbcUrl(config.getString(Const.Conf.POSTGRES_URL))
    hikari.setUsername(config.getString(Const.Conf.POSTGRES_USER))
    hikari.setPassword(config.getString(Const.Conf.POSTGRES_PASSWORD))
    hikari.addDataSourceProperty("options", config.getString(Const.Conf.POSTGRES_OPTIONS))
    logger.trace(s"Opening a PostgreSQL pool of ${hikari.getMaximumPoolSize} connections")
    new HikariDataSource(hikari)

  /** A SQLite pool over the database file. Each connection is set up once, as the pool opens it. */
  private def sqlitePool(name: String, size: Int, isReadPool: Boolean): HikariDataSource =
    val sqliteConfig = new SQLiteConfig()
    sqliteConfig.setJournalMode(SQLiteConfig.JournalMode.WAL)
    sqliteConfig.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
    sqliteConfig.enforceForeignKeys(true)
    sqliteConfig.setBusyTimeout(TransactionManager.SQLITE_BUSY_TIMEOUT_MS)
    sqliteConfig.setTempStore(SQLiteConfig.TempStore.MEMORY)
    // Negative: 64 MiB, in kibibytes rather than pages
    sqliteConfig.setCacheSize(-65536)
    sqliteConfig.setPragma(SQLiteConfig.Pragma.MMAP_SIZE, "1073741824")
    sqliteConfig.enableLoadExtension(true)
    if !isReadPool then sqliteConfig.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE)

    val dataSource = new SQLiteDataSource(sqliteConfig) {
      override def getConnection(username: String, password: String): SQLiteConnection =
        val conn = super.getConnection(username, password)
        setUpSqliteConnection(conn, isReadPool)
        conn
    }
    dataSource.setUrl(config.getString(Const.Conf.SQLITE_URL))

    val hikari = poolConfig(name, size)
    hikari.setDataSource(dataSource)
    // The writers queue for the one write connection, so a writer waits for every write ahead of it, not for HikariCP's 30 s
    if !isReadPool then hikari.setConnectionTimeout(config.getDuration(Const.Conf.SQLITE_WRITE_CONNECTION_TIMEOUT).toMillis)
    logger.trace(s"Opening a SQLite pool [$name] of $size connections")
    new HikariDataSource(hikari)

  /**
   * Sets a SQLite connection up past its PRAGMAs: loads the vector extension and registers the columns it scans
   * ([[registerVectorColumns]]). The write connection refreshes stale statistics, cheaply, before it plans anything, and
   * checkpoints the WAL every 500 pages. A read connection refreshes none: a refresh writes the statistics, which on a read
   * connection would be a write outside the one write connection, waiting out the busy timeout behind a writer and then failing
   * the connection; under `query_only`, which a read connection then sets, it is refused.
   */
  private def setUpSqliteConnection(conn: SQLiteConnection, isReadPool: Boolean): Unit =
    // Bound, never spliced into the statement: a native jar unpacks it under the home folder, whose name may hold a quote
    // (`C:\Users\O'Brien`)
    val loading = conn.prepareStatement("SELECT load_extension(?)")
    try
      loading.setString(1, vectorExtensionPath)
      loading.execute()
    finally loading.close()

    registerVectorColumns(conn)
    val statement = conn.createStatement()
    try
      if isReadPool then statement.execute("PRAGMA query_only=1")
      else
        refreshStatisticsAtOpen(statement)
        statement.execute("PRAGMA wal_autocheckpoint=500")
    finally statement.close()
    logger.trace(s"SQLite connection set up. Read pool: $isReadPool")

  /**
   * Registers the vector columns a scan reads (`face.features`, `asset.siglip2_embedding`) with sqlite-vector, which keeps them
   * per connection, once they exist. A connection opened before them (a fresh database's, opened before or while its schema is
   * created, or that of an older schema version) registers them at its first transaction that finds them, so none is left that
   * cannot scan them. A connection already set up costs a lookup.
   */
  private def registerVectorColumns(conn: SQLiteConnection): Unit =
    if vectorReady.contains(conn) then return

    val statement = conn.createStatement()
    try
      val hasFace = hasColumn(statement, "face", "features")
      val hasAsset = hasColumn(statement, "asset", SceneModel.Siglip2.column)
      if hasFace then statement.execute("SELECT vector_init('face', 'features', 'dimension=512,type=FLOAT32,distance=cosine')")
      if hasAsset then
        statement.execute(
          s"SELECT vector_init('asset', '${SceneModel.Siglip2.column}', " +
            s"'dimension=${SceneModel.Siglip2.dimensions},type=FLOAT32,distance=cosine')")
      if hasFace && hasAsset then
        vectorReady.add(conn): Unit
        logger.trace("SQLite connection's vector columns registered")
    finally statement.close()

  /**
   * `PRAGMA optimize=0x10002`, what SQLite advises a long-lived connection to run as it opens: every table checked, since the
   * connection has no history of its own. It gives up at once on a file another connection holds the write lock of (another
   * process; a second instance over the file, as the controller tests run), rather than wait out the busy timeout: the statistics
   * are a planner's aid, and the hourly [[optimize]] refreshes them.
   */
  private def refreshStatisticsAtOpen(statement: Statement): Unit =
    statement.execute("PRAGMA busy_timeout=0")
    try statement.execute("PRAGMA optimize=0x10002")
    catch case NonFatal(ex) => logger.debug(s"SQLite statistics not refreshed as the write connection opened: ${ex.getMessage}")
    finally statement.execute(s"PRAGMA busy_timeout=${TransactionManager.SQLITE_BUSY_TIMEOUT_MS}")

  private def hasColumn(statement: Statement, table: String, name: String): Boolean =
    val columns = statement.executeQuery(s"SELECT 1 FROM pragma_table_info('$table') WHERE name = '$name'")
    try columns.next()
    finally columns.close()

  /** The sqlite-vector build this process loads into each SQLite connection */
  private lazy val vectorExtensionPath: String =
    val path = TransactionManager.vectorExtensionPath(sys.props.get(TransactionManager.NATIVE_DIR_PROPERTY))
    logger.debug(s"The sqlite-vector extension is at: $path")
    path
