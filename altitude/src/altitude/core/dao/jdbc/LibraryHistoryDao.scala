package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.LibraryHistoryRow
import altitude.core.models.AccountSnapshot
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryDetail
import altitude.core.models.LibraryHistoryEntry
import altitude.core.util.JsonCodec
import altitude.core.util.Util

abstract class LibraryHistoryDao(override val config: Config)
  extends BaseDao[LibraryHistoryEntry]
  with altitude.core.dao.LibraryHistoryDao:

  final override val tableName = "library_history"

  final override type Row[T[_]] = LibraryHistoryRow[T]
  final override protected def table: Table[Row] = LibraryHistoryRow

  private val H = FieldConst.LibraryHistory

  override protected def toModel(row: LibraryHistoryRow[Sc]): LibraryHistoryEntry =
    LibraryHistoryEntry(
      id = Option(row.id),
      action = HistoryAction.fromDbValue(row.action),
      actor = row.actor.map(JsonCodec.read[AccountSnapshot](_)),
      assets = row.assets,
      detail = JsonCodec.read[HistoryDetail](row.detail),
      undoesId = row.undoesId,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): LibraryHistoryEntry =
    def text(field: String): Option[String] = Option(rec(field)).map(_.toString)

    LibraryHistoryEntry(
      id = text(FieldConst.ID),
      action = HistoryAction.fromDbValue(text(H.ACTION).get),
      actor = text(H.ACTOR).map(JsonCodec.read[AccountSnapshot](_)),
      assets = Option(rec(H.ASSETS)).map(getIntField),
      detail = JsonCodec.read[HistoryDetail](text(H.DETAIL).get),
      undoesId = text(H.UNDOES_ID),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def add(entry: LibraryHistoryEntry): LibraryHistoryEntry =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${H.ACTION}, ${H.ACTOR_ID}, ${H.ACTOR}, ${H.ASSETS},
                                ${H.NAMES}, ${H.DETAIL}, ${H.UNDOES_ID}, ${FieldConst.CREATED_AT})
             VALUES (?, ?, ?, ?, $jsonFunc, ?, ?, $jsonFunc, ?, ?)
    """

    val id = entry.id.getOrElse(BaseDao.genId)
    val createdAt = entry.createdAt.fold(Util.utcNow)(_.atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS))

    addRecord(
      sql,
      List(
        id,
        RequestContext.getRepository.persistedId,
        entry.action.dbValue,
        entry.actor.map(_.id).orNull,
        entry.actor.map(_.toJson.toString).orNull,
        entry.assets.map(Int.box).orNull,
        entry.detail.searchedNames,
        JsonCodec.write(entry.detail),
        entry.undoesId.orNull,
        nativeUtcTimestamp(createdAt)
      )
    )
    entry.copy(id = Some(id), createdAt = Some(toLocalDateTime(createdAt)))

  override def prune(before: OffsetDateTime): Int =
    updateByBySql(
      s"DELETE FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.CREATED_AT} < ?",
      List(RequestContext.getRepository.persistedId, nativeUtcTimestamp(before))
    )
