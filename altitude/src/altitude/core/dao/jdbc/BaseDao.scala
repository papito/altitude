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

  final def notFound(tableName: String, id: String): NotFoundException =
    NotFoundException(s"Cannot find record in '$tableName' with ID [$id]", missingRecordMessage(tableName))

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

  private def missingRecordMessage(tableName: String): Option[String] = ROWS.get(tableName).map(_.gone)

  final case class Collected[T](kept: List[T], scanned: Int)

  // PostgreSQL's driver loads the whole result into memory unless the fetch size is positive.
  private val STREAMING_FETCH_SIZE = 256

  private[jdbc] val ID_PAIRS_FETCH_SIZE = 10000

  private def incrReadQueryCount(): Unit =
    RequestContext.readQueryCount.value = RequestContext.readQueryCount.value + 1

  def bind(statement: PreparedStatement, values: Seq[Any]): Unit =
    values.iterator.zipWithIndex.foreach {
      case (null, i) => statement.setNull(i + 1, Types.NULL)
      case (value, i) => statement.setObject(i + 1, value)
    }

  def statementFailed(sql: String, e: SQLException): SQLException =
    // PostgreSQL's driver writes every bound value, secrets included, into the message of a BatchUpdateException.
    val driver = e match
      case batch: BatchUpdateException => Option(batch.getNextException).getOrElse(batch)
      case other => other
    new SQLException(s"${driver.getMessage} Statement: $sql", driver.getSQLState, driver.getErrorCode, driver)

  final case class UniqueIndex(name: String, columns: String)

  private val SqliteUniqueColumns = """\(UNIQUE constraint failed: (.+)\)$""".r.unanchored
  // For an index on an expression, SQLite reports the name of the index instead of its columns.
  private val SqliteUniqueIndexName = """index '(.+)'""".r

  def driverException(e: SQLException): Option[SQLException] =
    Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).collectFirst {
      case postgres: PSQLException => postgres
      case sqlite: SQLiteException => sqlite
    }

  def isUniqueViolation(e: SQLException): Boolean =
    driverException(e) match
      case Some(sqlite: SQLiteException) =>
        sqlite.getResultCode == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE ||
        sqlite.getResultCode == SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY
      case Some(postgres) => postgres.getSQLState == "23505"
      case None => e.getSQLState == "23505"

  def violates(e: SQLException, index: UniqueIndex): Boolean =
    driverException(e).exists {
      case postgres: PSQLException =>
        postgres.getSQLState == "23505" &&
        Option(postgres.getServerErrorMessage).flatMap(error => Option(error.getConstraint)).contains(index.name)
      case sqlite: SQLiteException =>
        sqlite.getResultCode == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE && (sqlite.getMessage match
          case SqliteUniqueColumns(SqliteUniqueIndexName(name)) => name == index.name
          case SqliteUniqueColumns(violated) => violated == index.columns
          case _ => false)
      case _ => false
    }

  def newDuplicateExceptionOrRethrow(e: SQLException, message: Option[String] = None): Exception =
    if isUniqueViolation(e) then DuplicateException(message = message) else e

  private def wrongValueCount(expected: Int, bound: Int): SQLException =
    new SQLException(s"Wrong number of parameters: expected $expected, was given $bound")

abstract class BaseDao[Model <: BaseModel]:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  val config: Config

  val tableName: String

  protected val repositoryScoped: Boolean = true

  private def scoped(q: Query): Query =
    if repositoryScoped then q.add(FieldConst.REPO_ID -> RequestContext.getRepository.persistedId) else q

  private def requireParams(q: Query, operation: String): Unit =
    if q.params.isEmpty then throw IllegalArgumentException(s"Cannot $operation all of '$tableName' with an empty query")

  protected def columnsForSelect: List[String] = List("*")

  type Row[T[_]]

  protected def table: Table[Row]

  protected def toModel(row: Row[Sc]): Model

  protected def jsonFunc: String

  protected def jsonText(column: String, key: String): String

  protected def containsText(column: String): String

  protected def nativeBool(value: Boolean): Any

  protected def vectorPlaceholder: String

  protected def vectorBind(values: IArray[Float]): Any

  final protected def vectorBind(embedding: Option[SceneEmbedding]): Any = embedding.map(e => vectorBind(e.values)).orNull

  protected def getVectorField(value: AnyRef): Option[SceneEmbedding]

  protected def nativeLocalDateTime(value: LocalDateTime): Any

  protected def nativeUtcTimestamp(value: OffsetDateTime): Any

  protected def nativeLocalDate(value: LocalDate): Any

  protected def dayOf(column: String): String

  protected def plusMinutes(column: String): String

  protected def columnValue(rs: ResultSet, column: Int): AnyRef = rs.getObject(column)

  private def readRow(rs: ResultSet): Map[String, AnyRef] =
    val meta = rs.getMetaData
    (1 to meta.getColumnCount).iterator.map(column => meta.getColumnLabel(column) -> columnValue(rs, column)).toMap

  protected def getBooleanField(value: AnyRef): Boolean

  protected val dialect: Dialect

  final protected[dao] def toLocalDateTime(value: OffsetDateTime): LocalDateTime =
    value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime

  protected def getIntField(value: AnyRef): Int = value match
    case i: java.lang.Integer => i
    case l: java.lang.Long => l.toInt
    case _ => throw IllegalArgumentException(s"Invalid type for integer field: $value")

  protected def getDoubleField(value: AnyRef): Option[Double] = Option(value).map {
    case n: java.lang.Number => n.doubleValue
    case other => throw IllegalArgumentException(s"Invalid type for double field: $other")
  }

  protected def getLongField(value: AnyRef): Option[Long] = Option(value).map {
    case n: java.lang.Number => n.longValue
    case other => throw IllegalArgumentException(s"Invalid type for long field: $other")
  }

  protected def getNextVal(tableName: String): AnyRef

  protected def trace(message: => String): Unit =
    if logger.isTraceEnabled then logger.trace(message)

  private lazy val countsPlaceholdersLocally: Boolean = getDataSourceType == C.DbEngineName.SQLITE

  private def requireValueCount(statement: PreparedStatement, bound: Int): Unit =
    // On PostgreSQL, getParameterMetaData is a round trip to the server, which about doubles the time of a short statement.
    if countsPlaceholdersLocally then
      val expected = statement.getParameterMetaData.getParameterCount
      if expected != bound then throw BaseDao.wrongValueCount(expected, bound)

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

  protected val forKeyShare: String

  protected val forNoKeyUpdate: String

  protected def advisoryLock(key: String): Unit

  protected def gatherStatistics(table: String): Unit

  protected val inIdSet: String

  protected def idSet(ids: Set[String]): Any

  protected def jsonRows(alias: String, columns: List[String], json: Set[String]): String

  protected def jsonRowColumn(alias: String, column: String): String

  protected def jsonRowInstant(alias: String, column: String): String

  protected def jsonRowDateTime(alias: String, column: String): String

  final protected def jsonRowsBind(rows: Iterable[ujson.Obj]): String = ujson.write(ujson.Arr.from(rows))

  protected def newId: String

  def add(modelIn: Model): Model = throw NotImplementedError("add method must be implemented")

  def getJsonFromColumn(column: AnyRef): ujson.Obj =
    val jsonStr: String = if column == null then "{}" else column.toString
    ujson.read(jsonStr).asInstanceOf[ujson.Obj]

  def getOneByQuery(q: Query): Model =
    val rows = Db.read(dialect)(_.run(matching(q)))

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

  protected def queryRecords(q: Query): QueryResult[Model] =
    val rows = Db.read(dialect)(_.run(matching(q)))
    logger.trace(s"Found [${rows.length}] records")
    QueryResult(records = rows.map(toModel).toList)

  protected def addRecord(sql: String, values: List[Any]): Unit =
    trace(s"INSERT SQL: $sql with ${values.length} values")
    runUpdate(sql, values): Unit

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

  protected def locked(id: String, lock: String): Option[Model] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? $lock"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, id)).headOption.map(makeModel)

  protected def idsOf(sql: String, values: List[Any]): Set[String] =
    manyBySqlQuery(sql, values).map(_(FieldConst.ID).toString).toSet

  def collectBySqlQuery[T](sql: String, values: List[Any] = List())(f: Map[String, AnyRef] => Option[T]): BaseDao.Collected[T] =
    val kept = List.newBuilder[T]
    val scanned = foreachBySqlQuery(sql, values)(row => f(row).foreach(kept += _))
    val collected = BaseDao.Collected(kept.result(), scanned)
    trace(s"Kept ${collected.kept.length} of them")
    collected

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

  protected val sortKeyColumns: Map[String, String] = Map.empty

  def updateByQuery(q: Query, data: Map[String, Any]): Int =
    import dialect.*
    requireParams(q, "update")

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

  protected def makeModel(rec: Map[String, AnyRef]): Model

  protected def getDateTimeField(value: Option[AnyRef]): Option[LocalDateTime]
