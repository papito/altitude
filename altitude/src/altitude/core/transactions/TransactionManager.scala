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

  private val HNSW_MAX_EF_SEARCH = 1000

  private val SQLITE_BUSY_TIMEOUT_MS = 10000

  private val HNSW_UNCAPPED_SCAN_TUPLES = Int.MaxValue

  // pgvector silently ends a scan at this multiple of `work_mem`. Reading a whole index of a million 768-dimension vectors
  // takes up to 192 MB, so a low value loses matching rows.
  private val HNSW_SCAN_MEM_MULTIPLIER = 8

  private val SLOW_CONNECTION_WAIT_MS = 30000L

  private val DEADLOCK_DETECTED = "40P01"

  private val LOCK_NOT_AVAILABLE = "55P03"
  private val QUERY_CANCELED = "57014"

  private def isWaitRunOut(e: Throwable): Boolean =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).exists {
      case _: SQLTransientConnectionException | _: SQLTimeoutException | _: QueryTimeoutException => true
      case sql: SQLException => sql.getSQLState == LOCK_NOT_AVAILABLE || sql.getSQLState == QUERY_CANCELED
      case _ => false
    }

  def millisLeft(deadline: Deadline): Long =
    val millis = deadline.timeLeft.toMillis
    if millis <= 0 then throw SQLTimeoutException("The write's time limit has run out")
    millis

  final private class Pool(val source: HikariDataSource):
    // HikariCP has one connection timeout for the whole pool, so only a permit taken first can bound a single borrow's wait.
    private val turns = Semaphore(source.getMaximumPoolSize, true)

    val timeoutMs: Long = source.getConnectionTimeout

    def borrow(waitMs: Long): Connection =
      if !turns.tryAcquire(waitMs, TimeUnit.MILLISECONDS) then
        throw SQLTransientConnectionException(
          s"${source.getPoolName} - Connection is not available, request timed out after ${waitMs}ms.")
      try source.getConnection
      catch
        case ex: Throwable =>
          turns.release()
          throw ex

    def giveBack(conn: Connection): Unit =
      try conn.close()
      finally turns.release()

    def evict(conn: Connection): Unit =
      try source.evictConnection(conn)
      finally turns.release()

  def rowsOf[A](conn: Connection, sql: String)(read: ResultSet => A): List[A] =
    Using.resource(conn.createStatement()) {
      statement =>
        val rows = statement.executeQuery(sql)
        Iterator.continually(rows).takeWhile(_.next()).map(read).toList
    }

  def execute(conn: Connection, sql: String): Unit = Using.resource(conn.createStatement())(_.execute(sql)): Unit

  def brokenReferences(conn: Connection): List[String] =
    rowsOf(conn, """SELECT DISTINCT "table", parent FROM pragma_foreign_key_check LIMIT 5""") {
      row => s"${row.getString(1)} to ${row.getString(2)}"
    }

  private def isDeadlockVictim(e: Throwable): Boolean =
    Iterator.iterate(e)(_.getCause).takeWhile(_ != null).exists {
      case sql: SQLException => sql.getSQLState == DEADLOCK_DETECTED
      case _ => false
    }

  val NATIVE_DIR_PROPERTY = "altitude.native.dir"

  def vectorExtensionPath(nativeDir: Option[String], locate: String => URL = getClass.getResource): String =
    val os = sys.props.getOrElse("os.name", "").toLowerCase
    val arch = sys.props.getOrElse("os.arch", "").toLowerCase

    val (platformDir, extName) =
      if os.contains("mac") || os.contains("darwin") then ("macos-arm64", "vector.dylib")
      else if os.contains("win") then ("windows-x86", "vector.dll")
      else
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

class TransactionManager(val config: Config, explainer: Option[SqlExplainer], settings: () => Option[ServerSettings]):

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  private val engine: String = config.getString(Const.Conf.DB_ENGINE)

  private val vectorSearchLimit = new ThreadVariable[Option[Int]](None)

  private val afterCommitActions = new ThreadVariable[Option[ListBuffer[() => Unit]]](None)

  private val snapshots = mutable.Set[Connection]()

  @volatile private var isOpen = false

  private val vectorReady =
    java.util.Collections.synchronizedSet(
      java.util.Collections.newSetFromMap(java.util.WeakHashMap[Connection, java.lang.Boolean]()))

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

  def maxReadConnections: Int = pools._1.source.getMaximumPoolSize

  private def poolFor(readOnly: Boolean): TransactionManager.Pool = if readOnly then pools._1 else pools._2

  def withConnection[A](readOnly: Boolean)(f: Connection => A): A =
    val pool = poolFor(readOnly)
    val conn = connection(pool, readOnly, deadline = None)
    try f(conn)
    finally pool.giveBack(conn)

  private def connection(pool: TransactionManager.Pool, readOnly: Boolean, deadline: Option[Deadline]): Connection =
    val waitStarted = System.nanoTime
    val conn = pool.borrow(deadline.fold(pool.timeoutMs)(TransactionManager.millisLeft))
    val waitedMs = (System.nanoTime - waitStarted).nanos.toMillis
    if waitedMs > TransactionManager.SLOW_CONNECTION_WAIT_MS then
      logger.warn(s"Waited ${waitedMs / 1000} s for a connection of the ${pool.source.getPoolName} pool")
    logger.trace(s"Borrowed connection $conn. Read-only: $readOnly")

    try
      conn.setAutoCommit(false)
      if engine == Const.DbEngineName.POSTGRES then
        val loaded = settings()
        if readOnly then beginPostgresRead(conn, loaded.fold(0)(_.dbPostgresReadStatementTimeout))
        else if loaded.isEmpty then liftTimeLimit(conn)
      // sqlite-vector registers columns per connection, and this one may have been opened before its tables existed.
      if engine == Const.DbEngineName.SQLITE then registerVectorColumns(conn.unwrap(classOf[SQLiteConnection]))
      val bounded = deadline.fold(conn)(DeadlineConnection(conn, _, isPostgres = engine == Const.DbEngineName.POSTGRES))
      explainer.fold(bounded)(ExplainingConnection(bounded, _))
    catch
      case ex: Exception =>
        pool.evict(conn)
        throw ex

  private def beginPostgresRead(conn: Connection, timeLimitSeconds: Int): Unit =
    val statement = conn.createStatement()
    try
      statement.execute(
        "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY; " +
          s"SET LOCAL statement_timeout = ${timeLimitSeconds * 1000L}")
    finally statement.close()

  private def liftTimeLimit(conn: Connection): Unit =
    TransactionManager.execute(conn, "SET LOCAL statement_timeout = 0")

  def withTransaction[A](f: => A): A =
    if isInTransaction then f else transaction(readOnly = false)(f)

  def withTransactionWithin[A](limit: java.time.Duration)(f: => A): A =
    if isInTransaction then f
    else
      try transaction(readOnly = false, deadline = Some(Deadline.now + limit.toNanos.nanos))(f)
      catch
        case ex: Exception if TransactionManager.isWaitRunOut(ex) =>
          logger.info(s"A write gave up after waiting up to ${limit.toMillis} ms for the database: ${ex.getMessage}")
          throw LibraryBusyException(Const.Msg.Err.LIBRARY_BUSY)

  def withTransactionRetryingDeadlocks[A](what: => String, attempts: Int)(f: => A): A =
    def run(attempt: Int): A =
      try withTransaction(f)
      catch
        case e: Exception if attempt < attempts && TransactionManager.isDeadlockVictim(e) =>
          logger.warn(s"$what was ended to break a deadlock; running it again, attempt ${attempt + 1} of $attempts", e)
          run(attempt + 1)

    if isInTransaction then f else run(attempt = 1)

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

  private def setUpTableRebuilds(): Unit =
    // HikariCP does not reset PRAGMAs: without this, later transactions would get the connection with foreign keys off.
    pools._2.source.getHikariPoolMXBean.softEvictConnections()

    val conn = RequestContext.getConn
    // SQLite ignores `PRAGMA foreign_keys` inside a transaction. With foreign keys on, dropping a table deletes the rows that
    // refer to it (`ON DELETE CASCADE`).
    conn.setAutoCommit(true)
    TransactionManager.execute(conn, "PRAGMA foreign_keys = OFF")
    TransactionManager.execute(conn, "PRAGMA temp_store = FILE")
    conn.setAutoCommit(false)

  private def requireReferences(): Unit =
    val broken = TransactionManager.brokenReferences(RequestContext.getConn)
    if broken.nonEmpty then
      throw IllegalStateException(s"The change would leave broken references between tables: ${broken.mkString(", ")}")

  def withFaceVector[A](f: => A): A = withTransaction(settingUpVectorSearch(limit = 0)(f))

  def withFaceVectorReadOnly[A](f: => A): A = asReadOnly(settingUpVectorSearch(limit = 0)(f))

  def withVectorSearch[A](limit: Int)(f: => A): A = asReadOnly(settingUpVectorSearch(limit)(f))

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

  private def vectorSearchSetup(limit: Int): List[String] = engine match
    case Const.DbEngineName.SQLITE => Nil
    case Const.DbEngineName.POSTGRES =>
      val candidates = (settings().map(_.faceRecognitionHnswEfSearch).toList ++ Option.when(limit > 0)(limit)).maxOption
      // pgvector filters rows after its index scan and stops the scan at default caps, so a filtered search would return
      // fewer than `limit` rows while more match.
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

  def undoingIf[A](f: => A)(undo: A => Boolean): A =
    require(isInTransaction, "A savepoint needs a transaction")
    val conn = RequestContext.getConn
    val savepoint = conn.setSavepoint()
    val result = f
    if undo(result) then conn.rollback(savepoint)
    conn.releaseSavepoint(savepoint)
    result

  def afterCommit(action: => Unit): Unit =
    afterCommitActions.value match
      case Some(actions) => actions += (() => action)
      case None => runAfterCommit(List(() => action))

  private def transaction[A](readOnly: Boolean, deadline: Option[Deadline] = None)(f: => A): A =
    val pool = poolFor(readOnly)
    val conn = connection(pool, readOnly, deadline)
    val actions = ListBuffer[() => Unit]()

    val res =
      try
        val res = RequestContext.conn.withValue(Some(conn))(afterCommitActions.withValue(Some(actions))(f))
        if readOnly then rollback(conn)
        else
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

  private def rollback(conn: Connection): Unit =
    try conn.rollback()
    catch case NonFatal(ex) => logger.warn(s"Could not roll back a transaction: ${ex.getMessage}")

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

  def withSnapshot[A](f: Connection => A): A =
    Using.resource(openOutsidePools(readOnly = true)) {
      conn =>
        // SQLite stays in autocommit: `VACUUM INTO` cannot run inside a transaction.
        if engine == Const.DbEngineName.POSTGRES then
          conn.setAutoCommit(false)
          beginPostgresRead(conn, timeLimitSeconds = 0)
        snapshots.synchronized(snapshots += conn)
        try f(conn)
        finally snapshots.synchronized(snapshots -= conn): Unit
    }

  // The lock keeps `withSnapshot` from closing a connection meanwhile: SQLite may crash when interrupted as it closes.
  def endSnapshots(): Unit = snapshots.synchronized {
    snapshots.filterNot(_.isClosed).foreach {
      conn =>
        // SQLite's `close` waits for the running statement, and JDBC's `abort` does nothing there.
        if engine == Const.DbEngineName.SQLITE then conn.unwrap(classOf[SQLiteConnection]).getDatabase.interrupt()
        conn.close()
    }
  }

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
      // PostgreSQL's error detail can quote the whole row being loaded, password hash included, and errors are logged.
      if !readOnly then properties.setProperty("logServerErrorDetail", "false")
      DriverManager.getConnection(config.getString(Const.Conf.POSTGRES_URL), properties)
    case _ =>
      val sqliteConfig = SQLiteConfig()
      // `PRAGMA query_only` would also refuse to write the copy that `VACUUM INTO` makes.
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

  private def poolConfig(name: String, size: Int): HikariConfig =
    val hikari = new HikariConfig()
    hikari.setPoolName(name)
    hikari.setMaximumPoolSize(size)
    hikari.setLeakDetectionThreshold(config.getDuration(Const.Conf.DB_POOL_LEAK_DETECTION_THRESHOLD).toMillis)
    hikari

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

  private def sqlitePool(name: String, size: Int, isReadPool: Boolean): HikariDataSource =
    val sqliteConfig = new SQLiteConfig()
    sqliteConfig.setJournalMode(SQLiteConfig.JournalMode.WAL)
    sqliteConfig.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
    sqliteConfig.enforceForeignKeys(true)
    sqliteConfig.setBusyTimeout(TransactionManager.SQLITE_BUSY_TIMEOUT_MS)
    sqliteConfig.setTempStore(SQLiteConfig.TempStore.MEMORY)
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
    if !isReadPool then hikari.setConnectionTimeout(config.getDuration(Const.Conf.SQLITE_WRITE_CONNECTION_TIMEOUT).toMillis)
    logger.trace(s"Opening a SQLite pool [$name] of $size connections")
    new HikariDataSource(hikari)

  private def setUpSqliteConnection(conn: SQLiteConnection, isReadPool: Boolean): Unit =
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

  private def refreshStatisticsAtOpen(statement: Statement): Unit =
    statement.execute("PRAGMA busy_timeout=0")
    // SQLite's plain `optimize` skips tables this connection has not queried yet, which at open is all of them.
    try statement.execute("PRAGMA optimize=0x10002")
    catch case NonFatal(ex) => logger.debug(s"SQLite statistics not refreshed as the write connection opened: ${ex.getMessage}")
    finally statement.execute(s"PRAGMA busy_timeout=${TransactionManager.SQLITE_BUSY_TIMEOUT_MS}")

  private def hasColumn(statement: Statement, table: String, name: String): Boolean =
    val columns = statement.executeQuery(s"SELECT 1 FROM pragma_table_info('$table') WHERE name = '$name'")
    try columns.next()
    finally columns.close()

  private lazy val vectorExtensionPath: String =
    val path = TransactionManager.vectorExtensionPath(sys.props.get(TransactionManager.NATIVE_DIR_PROPERTY))
    logger.debug(s"The sqlite-vector extension is at: $path")
    path
