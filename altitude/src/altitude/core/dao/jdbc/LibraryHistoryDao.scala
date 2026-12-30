package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.jdbc.HistoryRows.Clause
import altitude.core.dao.sql.tables.LibraryHistoryRow
import altitude.core.models.AccountSnapshot
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryAuthor
import altitude.core.models.HistoryDetail
import altitude.core.models.HistoryPosition
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.LibraryHistoryFilter
import altitude.core.util.JsonCodec
import altitude.core.util.NameKey
import altitude.core.util.Util

abstract class LibraryHistoryDao(override val config: Config)
  extends HistoryRows[LibraryHistoryEntry]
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
        repositoryId,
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

  // SQLite without statistics answers an `IN` or `OR` here by reading the whole history, newest first, until a page is full.
  private def armsOf(filter: LibraryHistoryFilter): List[List[Clause]] =
    val actions = Option.when(filter.actions != HistoryAction.EVERY)(filter.actions)
    def ofAction(action: HistoryAction): Clause = (s"${H.ACTION} = ?", List(action.dbValue))

    val arms: List[List[Clause]] =
      if filter.authors.isEmpty then actions.fold(List(Nil))(_.toList.map(action => List(ofAction(action))))
      else if filter.actions.isEmpty then Nil
      else
        filter.authors.toList.flatMap {
          case HistoryAuthor.Account(id) =>
            val among = actions.map(kept => s"${H.ACTION} $inIdSet" -> List(idSet(kept.map(_.dbValue))))
            List((s"${H.ACTOR_ID} = ?", List(id)) :: among.toList)
          case HistoryAuthor.Scan =>
            (filter.actions & HistoryAction.OF_SCANS).toList.map(
              action => List(ofAction(action), (s"${H.ACTOR_ID} IS NULL", Nil)))
          case HistoryAuthor.DailyJob => Nil
        }
    val scope = (s"${FieldConst.REPO_ID} = ?", List(repositoryId))
    val name = filter.name.map(text => containsText(H.NAMES) -> List(NameKey.of(text)))
    arms.map(arm => scope :: arm ++ name)

  override def page(filter: LibraryHistoryFilter, before: Option[HistoryPosition], limit: Int): List[LibraryHistoryEntry] =
    newestFirst(armsOf(filter), filter.span, before = before, limit = Some(limit))

  override def through(filter: LibraryHistoryFilter, to: HistoryPosition): List[LibraryHistoryEntry] =
    newestFirst(armsOf(filter), filter.span, through = Some(to))

  // SQLite without statistics answers `undoes_id IN` by reading the whole history.
  override def undosOf(ids: Set[String]): List[LibraryHistoryEntry] =
    val sql = s"""
      SELECT undo.*
        FROM $tableName entry
        JOIN $tableName undo
          ON undo.${H.UNDOES_ID} = entry.${FieldConst.ID}
       WHERE entry.${FieldConst.REPO_ID} = ?
         AND entry.${FieldConst.ID} $inIdSet
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(ids))).map(makeModel)

  // Neither engine skips through an index for a GROUP BY: it would read every entry.
  override def actors: List[(AccountSnapshot, LocalDateTime)] =
    val sql = s"""
      WITH RECURSIVE account_of (id) AS (
        SELECT MIN(${H.ACTOR_ID})
          FROM $tableName
         WHERE ${FieldConst.REPO_ID} = ?
         UNION ALL
        SELECT (SELECT MIN(h.${H.ACTOR_ID})
                  FROM $tableName h
                 WHERE h.${FieldConst.REPO_ID} = ?
                   AND h.${H.ACTOR_ID} > account_of.id)
          FROM account_of
         WHERE account_of.id IS NOT NULL
      )
      SELECT last.*
        FROM account_of
        JOIN $tableName last
          ON last.${FieldConst.ID} = (SELECT h.${FieldConst.ID}
                                        FROM $tableName h
                                       WHERE h.${FieldConst.REPO_ID} = ?
                                         AND h.${H.ACTOR_ID} = account_of.id
                                       ORDER BY h.${FieldConst.CREATED_AT} DESC, h.${FieldConst.ID} DESC
                                       LIMIT 1)
    """
    manyBySqlQuery(sql, List.fill(3)(repositoryId)).map(makeModel).map(entry => (entry.actor.get, entry.createdAt.get))

  override def prune(before: OffsetDateTime): Int =
    updateByBySql(
      s"DELETE FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.CREATED_AT} < ?",
      List(repositoryId, nativeUtcTimestamp(before))
    )
