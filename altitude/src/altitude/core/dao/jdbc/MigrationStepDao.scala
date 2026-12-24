package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.MigrationStepRow
import altitude.core.models.StepProgress
import altitude.core.util.Util

abstract class MigrationStepDao(override val config: Config)
  extends BaseDao[StepProgress]
  with altitude.core.dao.MigrationStepDao:
  private val C = FieldConst.MigrationStep

  override val tableName = "migration_step"

  // The table has no repository_id
  final override protected val repositoryScoped = false

  final override type Row[T[_]] = MigrationStepRow[T]
  final override protected def table: Table[Row] = MigrationStepRow

  override protected def toModel(row: MigrationStepRow[Sc]): StepProgress =
    StepProgress(
      version = row.version,
      key = row.key,
      position = row.position,
      done = row.done,
      total = row.total,
      startedAt = toLocalDateTime(row.startedAt),
      endedAt = row.endedAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): StepProgress =
    StepProgress(
      version = getIntField(rec(C.VERSION)),
      key = rec(C.KEY).toString,
      position = Option(rec(C.POSITION)).map(_.toString),
      done = getIntField(rec(C.DONE)),
      total = Option(rec(C.TOTAL)).map(getIntField),
      startedAt = getDateTimeField(rec.get(C.STARTED_AT)).get,
      endedAt = getDateTimeField(rec.get(C.ENDED_AT))
    )

  override def getAll: List[StepProgress] =
    val columns = List(C.VERSION, C.KEY, C.POSITION, C.DONE, C.TOTAL, C.STARTED_AT, C.ENDED_AT)
    manyBySqlQuery(s"SELECT ${columns.mkString(", ")} FROM $tableName").map(makeModel)

  override def deleteUpTo(version: Int): Unit =
    updateByBySql(s"DELETE FROM $tableName WHERE ${C.VERSION} <= ?", List(version)): Unit

  override def begin(version: Int, key: String, total: Option[Int]): StepProgress =
    val startedAt = Util.utcNow
    val sql = s"""
      INSERT INTO $tableName (${C.VERSION}, ${C.KEY}, ${C.TOTAL}, ${C.STARTED_AT})
           VALUES (?, ?, ?, ?)
    """
    addRecord(sql, List(version, key, total.orNull, nativeUtcTimestamp(startedAt)))
    StepProgress(version, key, position = None, done = 0, total, toLocalDateTime(startedAt), endedAt = None)

  override def saveBatch(step: StepProgress, position: String, done: Int): Boolean =
    val sql = s"""
      UPDATE $tableName
         SET ${C.POSITION} = ?, ${C.DONE} = ?
       WHERE ${C.VERSION} = ? AND ${C.KEY} = ? AND ${C.POSITION} IS NOT DISTINCT FROM ?
    """
    updateByBySql(sql, List(position, done, step.version, step.key, step.position.orNull)) == 1

  override def end(version: Int, key: String): Boolean =
    val sql = s"""
      UPDATE $tableName
         SET ${C.ENDED_AT} = ?
       WHERE ${C.VERSION} = ? AND ${C.KEY} = ? AND ${C.ENDED_AT} IS NULL
    """
    updateByBySql(sql, List(nativeUtcTimestamp(Util.utcNow), version, key)) == 1
