package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDateTime
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.SqlDebugRow
import altitude.core.models.SqlDebugEntry

abstract class SqlDebugDao(override val config: Config) extends BaseDao[SqlDebugEntry] with altitude.core.dao.SqlDebugDao:
  private val C = FieldConst.SqlDebug

  override val tableName = altitude.core.dao.SqlDebugDao.TABLE

  // The table has no repository_id
  final override protected val repositoryScoped = false

  final override type Row[T[_]] = SqlDebugRow[T]
  final override protected def table: Table[Row] = SqlDebugRow

  override protected def toModel(row: SqlDebugRow[Sc]): SqlDebugEntry =
    SqlDebugEntry(
      number = row.number,
      explainedAt = LocalDateTime.parse(row.explainedAt),
      origin = row.origin,
      caller = row.caller,
      statement = row.statement,
      runnable = row.runnable,
      plan = row.plan
    )

  override protected def makeModel(rec: Map[String, AnyRef]): SqlDebugEntry =
    SqlDebugEntry(
      number = getIntField(rec(C.NUMBER)),
      explainedAt = LocalDateTime.parse(rec(C.EXPLAINED_AT).toString),
      origin = Option(rec(C.ORIGIN)).map(_.toString),
      caller = Option(rec(C.CALLER)).map(_.toString),
      statement = rec(C.STATEMENT).toString,
      runnable = Option(rec(C.RUNNABLE)).map(_.toString),
      plan = rec(C.PLAN).toString
    )

  override def drop(): Unit = updateByBySql(s"DROP TABLE IF EXISTS $tableName", Nil): Unit

  override def create(): Unit =
    val sql = s"""
      CREATE TABLE $tableName (
        ${C.NUMBER} INTEGER PRIMARY KEY,
        ${C.EXPLAINED_AT} TEXT NOT NULL,
        ${C.ORIGIN} TEXT,
        ${C.CALLER} TEXT,
        ${C.STATEMENT} TEXT NOT NULL,
        ${C.RUNNABLE} TEXT,
        ${C.PLAN} TEXT NOT NULL
      )
    """
    updateByBySql(sql, Nil): Unit

  override def deleteAll(): Unit = updateByBySql(s"DELETE FROM $tableName", Nil): Unit

  override def add(entry: SqlDebugEntry): SqlDebugEntry =
    val sql = s"""
      INSERT INTO $tableName
                  (${C.NUMBER}, ${C.EXPLAINED_AT}, ${C.ORIGIN}, ${C.CALLER}, ${C.STATEMENT}, ${C.RUNNABLE}, ${C.PLAN})
           VALUES (?, ?, ?, ?, ?, ?, ?)
    """
    addRecord(
      sql,
      List(
        entry.number,
        entry.explainedAt.toString,
        entry.origin.orNull,
        entry.caller.orNull,
        entry.statement,
        entry.runnable.orNull,
        entry.plan))
    entry

  override def byNumber(numbers: List[Int]): Map[Int, SqlDebugEntry] =
    if numbers.isEmpty then return Map.empty

    val placeholders = numbers.map(_ => "?").mkString(", ")
    manyBySqlQuery(s"SELECT * FROM $tableName WHERE ${C.NUMBER} IN ($placeholders)", numbers)
      .map(makeModel)
      .map(entry => entry.number -> entry)
      .toMap
