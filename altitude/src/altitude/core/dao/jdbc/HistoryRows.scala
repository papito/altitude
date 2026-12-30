package altitude.core.dao.jdbc

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.BaseModel
import altitude.core.models.HistoryPosition
import altitude.core.models.HistorySpan

object HistoryRows:
  type Clause = (String, List[Any])

trait HistoryRows[Entry <: BaseModel] extends BaseDao[Entry]:
  import HistoryRows.Clause

  protected def repositoryId: String = RequestContext.getRepository.persistedId

  protected def newestFirst(
      arms: List[List[Clause]],
      span: HistorySpan,
      before: Option[HistoryPosition] = None,
      through: Option[HistoryPosition] = None,
      limit: Option[Int] = None): List[Entry] =
    if arms.isEmpty then Nil
    else
      val (sql, values) = entriesStatement(arms, span, before, through, limit)
      manyBySqlQuery(sql, values).map(makeModel)

  private def entriesStatement(
      arms: List[List[Clause]],
      span: HistorySpan,
      before: Option[HistoryPosition],
      through: Option[HistoryPosition],
      limit: Option[Int]): Clause =
    val bounds = boundsOf(span, before, through)
    val order = s"ORDER BY ${FieldConst.CREATED_AT} DESC, ${FieldConst.ID} DESC ${if limit.isDefined then "LIMIT ?" else ""}"
    val selects = arms.map {
      arm =>
        val clauses = arm ++ bounds
        val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${clauses.map(_._1).mkString("\n         AND ")}
       $order"""
        (sql, clauses.flatMap(_._2) ++ limit)
    }
    selects match
      case List(one) => one
      case several =>
        val sql = several.zipWithIndex.map { case ((select, _), n) => s"SELECT * FROM ($select) AS arm_$n" }
        (sql.mkString("", "\nUNION ALL\n", s"\n$order"), several.flatMap(_._2) ++ limit)

  private def boundsOf(span: HistorySpan, before: Option[HistoryPosition], through: Option[HistoryPosition]): List[Clause] =
    def instant(utc: LocalDateTime): OffsetDateTime = utc.atOffset(ZoneOffset.UTC)
    def ofEntry(op: String, entry: HistoryPosition): Clause =
      (
        s"(${FieldConst.CREATED_AT}, ${FieldConst.ID}) $op (?, ?)",
        List(nativeUtcTimestamp(instant(entry.createdAt)), entry.entryId))
    def ofSpan(op: String, at: OffsetDateTime): Clause = (s"${FieldConst.CREATED_AT} $op ?", List(nativeUtcTimestamp(at)))

    // SQLite seeks by one bound at each end and tests any other on every row it reads, so only the tighter one is bound.
    val lower = through.filterNot(entry => span.from.exists(instant(entry.createdAt).isBefore)) match
      case Some(entry) => Some(ofEntry(">=", entry))
      case None => span.from.map(ofSpan(">=", _))
    val upper = before.filter(entry => span.to.forall(instant(entry.createdAt).isBefore)) match
      case Some(entry) => Some(ofEntry("<", entry))
      case None => span.to.map(ofSpan("<", _))
    List(lower, upper).flatten
