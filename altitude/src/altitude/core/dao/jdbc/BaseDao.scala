package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.sql.BatchUpdateException
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.sql.Types
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.postgresql.util.PSQLException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import scalasql.Bytes
import scalasql.Column
import scalasql.Sc
import scalasql.Table
import scalasql.core.Expr
import scalasql.core.Queryable
import scalasql.core.SqlStr.SqlStringSyntax
import scalasql.dialects.Dialect
import scalasql.query.TableRef

import altitude.core.{ Const => C }
import altitude.core.ConstraintException
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.dao.sql.Columns
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.DynamicAssignments
import altitude.core.dao.sql.DynamicFilter
import altitude.core.models.BaseModel
import altitude.core.models.SceneEmbedding
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.SortKey

object BaseDao:
  final def genId: String = UUID.randomUUID.toString

  /** That the table has no row of the ID, or none in the context repository, which is answered as the same */
  final def notFound(tableName: String, id: String): NotFoundException =
    NotFoundException(s"Cannot find record in '$tableName' with ID [$id]", missingRecordMessage(tableName))

  // The tables whose rows a route reads by ID
  private val ROWS = Map(
    "asset" -> NotFoundException.Row.Asset,
    "person" -> NotFoundException.Row.Person,
    "face" -> NotFoundException.Row.Face,
    "import" -> NotFoundException.Row.Import,
    "album" -> NotFoundException.Row.Album,
    "location" -> NotFoundException.Row.Location,
    "folder" -> NotFoundException.Row.Folder,
    "import_watch_folder" -> NotFoundException.Row.WatchFolder,
    "external_folder" -> NotFoundException.Row.ExternalFolder,
    "custom_field" -> NotFoundException.Row.CustomField,
    "repository" -> NotFoundException.Row.Library,
    "account" -> NotFoundException.Row.Account
  )

  /** What a person reads of a missing row of the table, where the UI names its rows */
  private def missingRecordMessage(tableName: String): Option[String] = ROWS.get(tableName).map(_.gone)

  /** The rows a streaming read kept, and how many it scanned, so a caller reading up to a limit can tell it reached the limit */
  final case class Collected[T](kept: List[T], scanned: Int)

  /**
   * The PostgreSQL driver buffers a whole result unless the fetch size is positive (with autocommit off). Streamed rows are large
   * (a Sequence candidate carries two Scene embeddings, about 6 KB), so a few hundred keep the buffer near a megabyte. SQLite's
   * driver reads row by row regardless.
   */
  private val STREAMING_FETCH_SIZE = 256

  private def incrReadQueryCount(): Unit =
    RequestContext.readQueryCount.value = RequestContext.readQueryCount.value + 1

  /**
   * Binds `values` to a hand-written statement in order: `setObject`, and for a NULL `setNull` with no type (`Types.NULL`), which
   * the database takes from where the parameter stands. Asking the driver for the statement's parameter types instead costs a
   * describe round trip per statement on PostgreSQL: a short read or write took about 300 µs with it and 120 to 190 µs without.
   */
  def bind(statement: PreparedStatement, values: Seq[Any]): Unit =
    values.iterator.zipWithIndex.foreach {
      case (null, i) => statement.setNull(i + 1, Types.NULL)
      case (value, i) => statement.setObject(i + 1, value)
    }

  /**
   * A failed statement's exception as it is rethrown: the driver's message, SQLState and error code with the statement, and the
   * driver's exception as its cause, never the values bound to it (a password hash, an email address). A failed batch is rethrown
   * from the error that ended it (its next exception), since PostgreSQL's driver writes the batch entry into its own message with
   * every value inlined. PostgreSQL's own message can still quote a value: a unique violation's key, the whole row that a NOT
   * NULL or a CHECK refused, a value of the wrong type.
   */
  def statementFailed(sql: String, e: SQLException): SQLException =
    val driver = e match
      case batch: BatchUpdateException => Option(batch.getNextException).getOrElse(batch)
      case other => other
    new SQLException(s"${driver.getMessage} Statement: $sql", driver.getSQLState, driver.getErrorCode, driver)

  /**
   * A unique index, as each engine names the one a write broke: PostgreSQL by its `name`, SQLite by its `columns` (`table.column,
   * …`), or by its name (`index '<name>'`) for an index on an expression. Each is defined beside the DAO of its table;
   * `BaseDaoTests` checks every one against both schemas.
   */
  final case class UniqueIndex(name: String, columns: String)

  // The text sqlite-jdbc wraps SQLite's own message in ends with the unique index a write broke: its columns, or for an index on
  // an expression its name
  private val SqliteUniqueColumns = """\(UNIQUE constraint failed: (.+)\)$""".r.unanchored
  private val SqliteUniqueIndexName = """index '(.+)'""".r

  /** The driver's exception behind `e`: `e` itself, or its cause ([[statementFailed]]) */
  def driverException(e: SQLException): Option[SQLException] =
    Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).collectFirst {
      case postgres: PSQLException => postgres
      case sqlite: SQLiteException => sqlite
    }

  /**
   * Whether `e` is a unique violation, of a unique index or a primary key. SQLite gives every constraint failure the one error
   * code 19, so its extended result code tells a unique one from a NOT NULL, CHECK, foreign key or trigger failure.
   */
  def isUniqueViolation(e: SQLException): Boolean =
    driverException(e) match
      case Some(sqlite: SQLiteException) =>
        sqlite.getResultCode == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE ||
        sqlite.getResultCode == SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY
      case Some(postgres) => postgres.getSQLState == /* unique_violation */ "23505"
      case None => e.getSQLState == "23505"

  /**
   * Whether `e` is a unique violation of `index`. Read from the driver's exception: on PostgreSQL the server's constraint field,
   * on SQLite the index's columns exactly, or its name for an index on an expression. Never a search of the message, which on
   * PostgreSQL quotes the refused value: an email address may hold any index's name.
   */
  def violates(e: SQLException, index: UniqueIndex): Boolean =
    driverException(e).exists {
      case postgres: PSQLException =>
        postgres.getSQLState == /* unique_violation */ "23505" &&
        Option(postgres.getServerErrorMessage).flatMap(error => Option(error.getConstraint)).contains(index.name)
      case sqlite: SQLiteException =>
        sqlite.getResultCode == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE && (sqlite.getMessage match
          case SqliteUniqueColumns(SqliteUniqueIndexName(name)) => name == index.name
          case SqliteUniqueColumns(violated) => violated == index.columns
          case _ => false)
      case _ => false
    }

  /** A unique violation as a `DuplicateException` of `message`; any other failure as it is */
  def newDuplicateExceptionOrRethrow(e: SQLException, message: Option[String] = None): Exception =
    if isUniqueViolation(e) then DuplicateException(message = message) else e

  /** The failure of a statement given another number of values than it has placeholders, as `QueryRunner` reported it */
  private def wrongValueCount(expected: Int, bound: Int): SQLException =
    new SQLException(s"Wrong number of parameters: expected $expected, was given $bound")

abstract class BaseDao[Model <: BaseModel]:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  val config: Config

  val tableName: String

  /**
   * Whether rows belong to one repository each (`repository_id`). If so, every generic read and write here is limited to the
   * context repository and throws when there is none, so another repository's row is as unreachable as a missing one. A
   * hand-written statement on a scoped table binds `repository_id = ?` itself.
   */
  protected val repositoryScoped: Boolean = true

  private def scoped(q: Query): Query =
    if repositoryScoped then q.add(FieldConst.REPO_ID -> RequestContext.getRepository.persistedId) else q

  /** A write by an empty query would change every row (of the repository, for a scoped DAO) */
  private def requireParams(q: Query, operation: String): Unit =
    if q.params.isEmpty then throw IllegalArgumentException(s"Cannot $operation all of '$tableName' with an empty query")

  /** The columns of `RepositoryDao`'s hand-written `SELECT`s; typed reads go through [[table]] */
  protected def columnsForSelect: List[String] = List("*")

  type Row[T[_]]

  protected def table: Table[Row]

  /** The typed twin of [[makeModel]]: the two must agree while both a typed and a hand-written path return the same record */
  protected def toModel(row: Row[Sc]): Model

  // The placeholder of a bound JSON text: cast to jsonb on PostgreSQL, plain on SQLite
  protected def jsonFunc: String

  /**
   * A top-level key of a JSON object column, spelled as its index is (`asset_importer`) so a comparison uses the index:
   * `((column->>'key') COLLATE "C")` on PostgreSQL, `json_extract(column, '$.key')` on SQLite
   */
  protected def jsonText(column: String, key: String): String

  /**
   * The bind value of a flag in a hand-written statement: a boolean on PostgreSQL, the number 0 or 1 on SQLite, which matches a
   * partial index's predicate on the flag
   */
  protected def nativeBool(value: Boolean): Any

  /**
   * The placeholder of a bound vector (a Scene embedding, a Face's features): `?::vector` on PostgreSQL (pgvector), plain `?` on
   * SQLite (a BLOB)
   */
  protected def vectorPlaceholder: String

  /** The bind value for [[vectorPlaceholder]]: the pgvector literal on PostgreSQL, little-endian float32 bytes on SQLite */
  protected def vectorBind(values: IArray[Float]): Any

  /** [[vectorBind]] of a Scene embedding; `None` binds NULL */
  final protected def vectorBind(embedding: Option[SceneEmbedding]): Any = embedding.map(e => vectorBind(e.values)).orNull

  /** A vector column as read: a `PGobject` holding the literal on PostgreSQL, the BLOB's bytes on SQLite */
  protected def getVectorField(value: AnyRef): Option[SceneEmbedding]

  /** Bind value for a wall-clock timestamp column (no zone): stored and read back verbatim, never converted through an instant */
  protected def nativeLocalDateTime(value: LocalDateTime): Any

  /** Bind value for an instant column: the UTC moment, independent of the JVM or server zone */
  protected def nativeUtcTimestamp(value: OffsetDateTime): Any

  /** Bind value for a calendar day compared with [[dayOf]] a wall-clock timestamp column */
  protected def nativeLocalDate(value: LocalDate): Any

  /**
   * The calendar day of a wall-clock timestamp column, spelled as the capture-day indexes are (`SearchDialect.dayOf`) so a
   * comparison uses the index
   */
  protected def dayOf(column: String): String

  /** SQL for a wall-clock timestamp column plus a number of minutes, bound to its single `?` */
  protected def plusMinutes(column: String): String

  /** Engines override it to read temporal columns without an instant round trip */
  protected def columnValue(rs: ResultSet, column: Int): AnyRef = rs.getObject(column)

  /** The current row of `rs`, keyed by column label exactly as the driver spells it */
  private def readRow(rs: ResultSet): Map[String, AnyRef] =
    val meta = rs.getMetaData
    (1 to meta.getColumnCount).iterator.map(column => meta.getColumnLabel(column) -> columnValue(rs, column)).toMap

  protected def getBooleanField(value: AnyRef): Boolean

  protected val dialect: Dialect

  /**
   * An instant column as the model's `LocalDateTime`: its UTC wall clock on both engines, whatever the JVM's zone, so a time in a
   * zone's repeated autumn hour reads back as itself. PostgreSQL reads a `timestamptz` as an offset date-time, SQLite stores the
   * UTC text; `getDateTimeField` reads the raw paths alike.
   */
  final protected[dao] def toLocalDateTime(value: OffsetDateTime): LocalDateTime =
    value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime

  // Aggregates such as COUNT(*) come back as Long on Postgres and Integer on SQLite
  protected def getIntField(value: AnyRef): Int = value match
    case i: java.lang.Integer => i
    case l: java.lang.Long => l.toInt
    case _ => throw IllegalArgumentException(s"Invalid type for integer field: $value")

  protected def getDoubleField(value: AnyRef): Option[Double] = Option(value).map {
    case n: java.lang.Number => n.doubleValue
    case other => throw IllegalArgumentException(s"Invalid type for double field: $other")
  }

  // A nullable integer column, which SQLite hands back as Integer or Long by the value's size
  protected def getLongField(value: AnyRef): Option[Long] = Option(value).map {
    case n: java.lang.Number => n.longValue
    case other => throw IllegalArgumentException(s"Invalid type for long field: $other")
  }

  protected def getNextVal(tableName: String): AnyRef

  /**
   * A TRACE line, its text built only with TRACE on: a raw statement's line names how many values it binds, never the values,
   * which can be a password hash or an embedding
   */
  protected def trace(message: => String): Unit =
    if logger.isTraceEnabled then logger.trace(message)

  /**
   * Whether the driver counts a statement's placeholders without asking the database. SQLite's does, so the values given are
   * checked against the count; PostgreSQL's would answer with a describe round trip, and refuses a wrong count itself: a value
   * past the last placeholder as it is bound, a missing one as the statement runs.
   */
  private lazy val countsPlaceholdersLocally: Boolean = getDataSourceType == C.DbEngineName.SQLITE

  private def requireValueCount(statement: PreparedStatement, bound: Int): Unit =
    if countsPlaceholdersLocally then
      val expected = statement.getParameterMetaData.getParameterCount
      if expected != bound then throw BaseDao.wrongValueCount(expected, bound)

  /**
   * Runs `sql` with `values`: prepared, its values bound ([[BaseDao.bind]]) and checked against its placeholders, then run by
   * `prepared`; with no values, as a plain statement run by `plain`, as `QueryRunner` sends one, so the dev SQL explain log never
   * runs a bind-less `SELECT nextval(...)` again. The statement is closed after, and a failure is rethrown without the values
   * ([[BaseDao.statementFailed]]).
   */
  private def runStatement[T](sql: String, values: Seq[Any])(prepared: PreparedStatement => T, plain: Statement => T): T =
    try
      if values.isEmpty then
        val statement = RequestContext.getConn.createStatement()
        try plain(statement)
        finally statement.close()
      else
        val statement = RequestContext.getConn.prepareStatement(sql)
        try
          requireValueCount(statement, values.length)
          BaseDao.bind(statement, values)
          prepared(statement)
        finally statement.close()
    catch case e: SQLException => throw BaseDao.statementFailed(sql, e)

  private def runUpdate(sql: String, values: Seq[Any]): Int = runStatement(sql, values)(_.executeUpdate(), _.executeUpdate(sql))

  /**
   * Reads the result of `sql` with `read`, fetching `fetchSize` rows at a time when it is positive (the driver's default when 0).
   * Cancelled at its time limit, it is a `QueryTimeoutException`, as a typed read is ([[Db.withinTimeLimit]]).
   */
  private def runQuery[T](sql: String, values: Seq[Any], fetchSize: Int = 0)(read: ResultSet => T): T =
    def reading(statement: Statement)(execute: => ResultSet): T =
      if fetchSize > 0 then statement.setFetchSize(fetchSize)
      val rs = execute
      try read(rs)
      finally rs.close()

    Db.withinTimeLimit(
      runStatement(sql, values)(
        statement => reading(statement)(statement.executeQuery()),
        statement => reading(statement)(statement.executeQuery(sql))))

  protected def getDataSourceType: String = config.getString(C.Conf.DB_ENGINE)

  protected val forUpdate: String

  /**
   * Keeps a read row from being deleted or changed in its key until the transaction ends, without blocking writes that leave the
   * key alone: `FOR KEY SHARE` (a foreign key check's lock) on PostgreSQL; nothing on SQLite, whose one write connection
   * serializes the writers
   */
  protected val forKeyShare: String

  /**
   * Locks a row to write it, short of its key: `FOR NO KEY UPDATE` on PostgreSQL, which does not block a foreign key's check, so
   * a writer of a referencing row never waits on it; nothing on SQLite
   */
  protected val forNoKeyUpdate: String

  /**
   * Serializes the transactions that take the same key until they end, where row locks cannot: a row one of them will insert is
   * not there to lock yet. `pg_advisory_xact_lock` on PostgreSQL; nothing on SQLite.
   */
  protected def advisoryLock(key: String): Unit

  /**
   * Tells the planner about rows that the transaction has just added to a table: `ANALYZE` on PostgreSQL. Its lock on the table
   * lasts until the transaction ends. It lets every read and write of rows through, and holds off only another `ANALYZE` and the
   * like. Nothing on SQLite.
   */
  protected def gatherStatistics(table: String): Unit

  /**
   * `column $inIdSet` tests a column against a set of IDs bound as one [[idSet]] parameter, so any selection size neither grows
   * the statement nor hits the engine's parameter limit. The typed twin is `Columns.isInSet`. Any set of strings binds so, a
   * Watch folder's paths too (`WatchFolderFileDao.seenAgain`): a column of IDs or of `COLLATE "C"` text compares by its own
   * collation, so its index is used.
   */
  protected val inIdSet: String

  protected def idSet(ids: Set[String]): Any

  /**
   * A FROM item of rows held in memory, bound as one parameter ([[jsonRowsBind]]): a JSON array of objects, each a row of the
   * `columns`, those among `json` read as JSON and the others as text. A key that an object lacks, or has as null, is NULL. A
   * column of a row is read as [[jsonRowColumn]] has it. So an insert of rows from memory is one statement however many they are,
   * and neither grows with them nor meets the engine's parameter limit, as [[idSet]] binds a set. `jsonb_to_recordset` on
   * PostgreSQL, `json_each` on SQLite.
   */
  protected def jsonRows(alias: String, columns: List[String], json: Set[String]): String

  /** The column of a row of [[jsonRows]] named `alias` */
  protected def jsonRowColumn(alias: String, column: String): String

  /** [[jsonRowColumn]] for an instant, which the row holds as the text of its [[nativeUtcTimestamp]] */
  protected def jsonRowInstant(alias: String, column: String): String

  /** The one bind value of [[jsonRows]] */
  final protected def jsonRowsBind(rows: Iterable[ujson.Obj]): String = ujson.write(ujson.Arr.from(rows))

  /**
   * A new ID for each row that an `INSERT … SELECT` writes, of the form of `BaseDao.genId`, where the rows come from the database
   * and the code has none to give them
   */
  protected def newId: String

  def add(modelIn: Model): Model = throw NotImplementedError("add method must be implemented")

  def getJsonFromColumn(column: AnyRef): ujson.Obj =
    val jsonStr: String = if column == null then "{}" else column.toString
    ujson.read(jsonStr).asInstanceOf[ujson.Obj]

  def getOneByQuery(q: Query): Model =
    val rows = Db.read(dialect)(_.run(matching(q)))

    // The fields read by, never their values
    if rows.isEmpty then
      throw NotFoundException(
        s"Cannot find record in '$tableName' by ${q.params.keys.toList.sorted.mkString(", ")}",
        BaseDao.missingRecordMessage(tableName))

    if rows.length > 1 then throw ConstraintException("getById should return only a single result")

    toModel(rows.head)

  def executeAndGetOne(sql: String, values: List[Any] = List()): Map[String, AnyRef] =
    val res = executeAndGetMany(sql, values)

    if res.isEmpty then throw NotFoundException(s"Cannot find record with SQL: $sql", BaseDao.missingRecordMessage(tableName))

    if res.length > 1 then throw ConstraintException("getById should return only a single result")

    res.head

  def getOneBySql(sql: String, values: List[Any] = List()): Model =
    val rec = executeAndGetOne(sql, values)
    makeModel(rec)

  def getById(id: String): Model =
    logger.trace(s"Getting by ID '$id' from '$tableName'")
    val q: Query = new Query().add(FieldConst.ID -> id)
    getOneByQuery(q)

  def deleteById(id: String): Int =
    val q: Query = new Query().add(FieldConst.ID -> id)
    deleteByQuery(q)

  def updateById(id: String, data: Map[String, Any]): Int =
    val q: Query = new Query().add(FieldConst.ID -> id)
    updateByQuery(q, data)

  def deleteByQuery(q: Query): Int =
    import dialect.*
    requireParams(q, "delete")

    val filter = scoped(q)
    val numDeleted = Db.write(dialect)(_.run(table.delete(row => DynamicFilter(table, writeColumns(row), filter, dialect))))
    logger.trace(s"Deleted records: $numDeleted")
    numDeleted

  def query(q: Query): QueryResult[Model] = queryRecords(q)

  /**
   * The generic read behind [[query]], kept separate for DAOs that close [[query]] off (assets are read view-scoped): every
   * match, in no order. A page of a list is the search's (`SearchDao`), which orders by its sort and the ID.
   */
  protected def queryRecords(q: Query): QueryResult[Model] =
    val rows = Db.read(dialect)(_.run(matching(q)))
    logger.trace(s"Found [${rows.length}] records")
    QueryResult(records = rows.map(toModel).toList)

  protected def addRecord(sql: String, values: List[Any]): Unit =
    trace(s"INSERT SQL: $sql with ${values.length} values")
    runUpdate(sql, values): Unit

  /**
   * Runs `sql` once for each row of values, in one batch; answers each run's row count. Every row has as many values as the
   * statement has placeholders, and a row's values never carry over to the next.
   */
  def batchBySql(sql: String, rows: Seq[Seq[Any]]): Array[Int] =
    if rows.isEmpty then return Array.empty

    trace(s"BATCH SQL: $sql with ${rows.length} rows of values")
    val width = rows.head.length
    try
      val statement = RequestContext.getConn.prepareStatement(sql)
      try
        requireValueCount(statement, width)
        rows.foreach {
          row =>
            if row.length != width then throw BaseDao.wrongValueCount(width, row.length)
            statement.clearParameters()
            BaseDao.bind(statement, row)
            statement.addBatch()
        }
        statement.executeBatch()
      finally statement.close()
    catch case e: SQLException => throw BaseDao.statementFailed(sql, e)

  private def executeAndGetMany(sql: String, values: List[Any]): List[Map[String, AnyRef]] =
    BaseDao.incrReadQueryCount()
    trace(s"SELECT SQL: $sql with ${values.length} values")
    val res = runQuery(sql, values)(rs => Iterator.continually(rs).takeWhile(_.next()).map(readRow).toList)
    trace(s"Found ${res.length} records")
    res

  def manyBySqlQuery(sql: String, values: List[Any] = List()): List[Map[String, AnyRef]] =
    executeAndGetMany(sql, values)

  /** The row of a Library's table, read under `lock` ([[forUpdate]] or another), which holds it until the transaction ends */
  protected def locked(id: String, lock: String): Option[Model] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? $lock"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, id)).headOption.map(makeModel)

  /** The IDs in the rows of the statement, a read or a write that returns the rows it wrote */
  protected def idsOf(sql: String, values: List[Any]): Set[String] =
    manyBySqlQuery(sql, values).map(_(FieldConst.ID).toString).toSet

  /**
   * A read whose rows are judged as they are fetched and mostly dropped: `f` sees each row as [[manyBySqlQuery]] would return it,
   * and only what it keeps stays in memory, however large the result. A failure is rethrown as [[manyBySqlQuery]]'s is, naming
   * the statement and not its values.
   */
  def collectBySqlQuery[T](sql: String, values: List[Any] = List())(f: Map[String, AnyRef] => Option[T]): BaseDao.Collected[T] =
    val kept = List.newBuilder[T]
    val scanned = foreachBySqlQuery(sql, values)(row => f(row).foreach(kept += _))
    val collected = BaseDao.Collected(kept.result(), scanned)
    trace(s"Kept ${collected.kept.length} of them")
    collected

  /**
   * A read whose rows `f` takes one at a time as they are fetched, as [[manyBySqlQuery]] would return each, into whatever it
   * builds (a map), so no list of the rows is held beside it; answers how many rows it read. Fails as [[collectBySqlQuery]].
   */
  def foreachBySqlQuery(sql: String, values: List[Any] = List())(f: Map[String, AnyRef] => Unit): Int =
    BaseDao.incrReadQueryCount()
    trace(s"STREAMING SELECT SQL: $sql with ${values.length} values")
    runQuery(sql, values, fetchSize = BaseDao.STREAMING_FETCH_SIZE) {
      rs =>
        var scanned = 0
        while rs.next() do
          scanned += 1
          f(readRow(rs))
        trace(s"Scanned $scanned records")
        scanned
    }

  /**
   * The rows of a membership table (an album's or a Location's, `groupColumn` naming the row holding the assets) that hold any of
   * the assets, by the holding row's ID, each with those of the assets it holds
   */
  protected def membershipsIn(
      membershipTable: String,
      groupColumn: String,
      assetColumn: String,
      assetIds: Set[String]): Map[String, Set[String]] =
    if assetIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT $groupColumn, $assetColumn
        FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND $assetColumn $inIdSet
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .groupMap(_(groupColumn).toString.trim)(_(assetColumn).toString.trim)
      .view
      .mapValues(_.toSet)
      .toMap

  /**
   * A FROM item of how many `hidden` members each row of a membership table holds beside their Stack's primary, by the row's ID:
   * those that a search of it leaves out, and so the count of what it holds does. It binds the Library. One read for all rows,
   * from the assets that a Stack hides (`asset_stack`), rather than a test of each member.
   */
  protected def hiddenMembers(alias: String, membershipTable: String, groupColumn: String, assetColumn: String): String = s"""(
        SELECT member.$groupColumn, COUNT(*) AS hidden
          FROM asset stacked
               JOIN $membershipTable member ON member.$assetColumn = stacked.${FieldConst.ID}
               JOIN $membershipTable beside ON beside.$assetColumn = stacked.${FieldConst.Asset.STACK_PRIMARY_ID}
                AND beside.$groupColumn = member.$groupColumn
         WHERE stacked.${FieldConst.REPO_ID} = ? AND stacked.${FieldConst.Asset.STACK_PRIMARY_ID} IS NOT NULL
      GROUP BY member.$groupColumn
      ) AS $alias"""

  def getByIds(ids: Set[String]): List[Model] =
    if ids.isEmpty then return List()

    val q = new Query().add(FieldConst.ID -> Query.IN(ids.asInstanceOf[Set[Any]]))
    val rows = Db.read(dialect)(_.run(matching(q)))
    logger.trace(s"Found ${rows.length} records")
    rows.map(toModel).toList

  /**
   * The name columns whose `SortKey` a `*_sort` column keeps, each to its sort column: every DAO of a table with one declares it.
   * A generic write of a name writes its key with it ([[updateByQuery]]), so no caller can leave a list's order stale; an insert
   * or a hand-written write binds it itself.
   */
  protected val sortKeyColumns: Map[String, String] = Map.empty

  def updateByQuery(q: Query, data: Map[String, Any]): Int =
    import dialect.*
    requireParams(q, "update")

    // A sort column need be in no row class, so its assignment names it on its own: a `SET` renders a column by its name alone
    val keys = sortKeyColumns.toSeq.collect {
      case (name, sortColumn) if data.contains(name) =>
        val key = data(name) match
          case value: String => Bytes(SortKey.of(value).bytes)
          case other => throw IllegalArgumentException(s"A name to sort by is text, not [$other]")
        (_: Row[Column]) => Column.Assignment(Column[Bytes](TableRef(table), sortColumn), Expr[Bytes](implicit ctx => sql"$key"))
    }
    val assignments = data.toSeq.map {
      (name, value) => (row: Row[Column]) => DynamicAssignments.one(table, writeColumns(row), name, value, dialect)
    } ++ keys

    val filter = scoped(q)
    val update = table.update(row => DynamicFilter(table, writeColumns(row), filter, dialect)).set(assignments*)
    val numUpdated = Db.write(dialect)(_.run(update))
    logger.trace("Updated records: " + numUpdated)
    numUpdated

  def updateByBySql(sql: String, values: List[Any]): Int =
    trace(s"WRITE SQL: $sql with ${values.length} values")
    val numAffected = runUpdate(sql, values)
    trace(s"Affected records: $numAffected")
    numAffected

  def getFloatListByJsonKey(jsonStr: String, key: String): List[Float] =
    val json = ujson.read(jsonStr)
    json(key).arr.map(_.num.toFloat).toList

  /** Returns the rows changed: 0 for a missing row or, for a scoped DAO, another repository's */
  def increment(id: String, field: String, count: Int = 1): Int =
    val repositoryClause = if repositoryScoped then s" AND ${FieldConst.REPO_ID} = ?" else ""
    val sql = s"""
      UPDATE $tableName
         SET $field = $field + $count
       WHERE id = ?$repositoryClause
      """
    val values = if repositoryScoped then List(id, RequestContext.getRepository.persistedId) else List(id)
    updateByBySql(sql, values)

  private def matching(q: Query) =
    import dialect.*
    val filter = scoped(q)
    table.select.filter(row => DynamicFilter(table, selectColumns(row), filter, dialect))

  private def selectColumns(row: Row[Expr]): Map[String, Expr[?]] =
    Columns.byName(table, rowQueryable.walkExprs(row))

  private def writeColumns(row: Row[Column]): Map[String, Expr[?]] =
    Columns.byName(table, rowQueryable.asInstanceOf[Queryable.Row[Row[Column], Row[Sc]]].walkExprs(row))

  protected given rowQueryable: Queryable.Row[Row[Expr], Row[Sc]] = table.containerQr(using dialect)

  /** A result-set row map as the model, for the hand-written SQL paths; [[toModel]] is the typed twin */
  protected def makeModel(rec: Map[String, AnyRef]): Model

  protected def getDateTimeField(value: Option[AnyRef]): Option[LocalDateTime]
