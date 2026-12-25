package altitude.core.dao.jdbc

import java.time.ZoneOffset

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.BaseModel

/** The statements that albums and Locations share, each over its own membership table */
abstract class MembershipDao[Model <: BaseModel] extends BaseDao[Model] with altitude.core.dao.MembershipDao[Model]:
  protected val membershipTable: String

  /** The column of a membership that names the album or the Location */
  protected val groupColumn: String

  // The same in every membership table
  private val assetColumn = FieldConst.RecoverableMembership.ASSET_ID

  // Has the same `groupColumn` as the membership table
  final protected val keptTable = "recoverable_membership"

  /** The creation date of a row to add, bound by [[createdAtOf]]: its own where an Undo adds it again, else the database's default */
  final protected val createdAtOrNow = "COALESCE(?, CURRENT_TIMESTAMP)"

  final protected def createdAtOf(row: Model): Any =
    row.createdAt.map(at => nativeUtcTimestamp(at.atOffset(ZoneOffset.UTC))).orNull

  override def addAssets(groupId: String, assetIds: Set[String]): Set[String] =
    addTo(membershipTable, groupId, assetIds, s"asset.${FieldConst.Asset.IS_RECYCLED} = FALSE")

  override def keepAssets(groupId: String, assetIds: Set[String]): Set[String] =
    addTo(
      keptTable,
      groupId,
      assetIds,
      s"asset.${FieldConst.Asset.IS_RECYCLED} = TRUE " +
        s"AND (asset.${FieldConst.Asset.IS_PURGED} = FALSE OR asset.${FieldConst.Asset.IS_RECOVERABLE} = TRUE)"
    )

  /** Adds the assets that pass the test and are not members in the table already, and returns them */
  private def addTo(table: String, groupId: String, assetIds: Set[String], test: String): Set[String] =
    // Selected from `asset` to drop unknown and foreign IDs too. A member is skipped by the unique index rather than by a
    // test of the table, which cannot see a concurrent add's uncommitted row: that add's row is waited for, then skipped. The
    // rows are written in ID order, so two adds of the same assets wait on each other's rows in one order whatever each reads
    // them by. The rows returned are those that were new. The `WHERE` stays ahead of the `ORDER BY`: SQLite reads an upsert after
    // a `SELECT` with none as a join's `ON`.
    val sql = s"""
      INSERT INTO $table (${FieldConst.REPO_ID}, $groupColumn, $assetColumn)
      SELECT asset.${FieldConst.REPO_ID}, ?, asset.${FieldConst.ID}
        FROM asset
       WHERE asset.${FieldConst.REPO_ID} = ?
         AND asset.${FieldConst.ID} $inIdSet
         AND $test
       ORDER BY asset.${FieldConst.ID}
          ON CONFLICT DO NOTHING
      RETURNING $assetColumn
    """

    assetsWritten(sql, List(groupId, RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def removeAssets(groupId: String, assetIds: Set[String]): Set[String] =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND $groupColumn = ?
         AND $assetColumn $inIdSet
      RETURNING $assetColumn
    """

    assetsWritten(sql, List(RequestContext.getRepository.persistedId, groupId, idSet(assetIds)))

  override def removeAllAssets(groupId: String): Set[String] =
    Set(membershipTable, keptTable).flatMap {
      table =>
        val sql = s"DELETE FROM $table WHERE ${FieldConst.REPO_ID} = ? AND $groupColumn = ? RETURNING $assetColumn"
        assetsWritten(sql, List(RequestContext.getRepository.persistedId, groupId))
    }

  override def shareLock(id: String): Option[Model] = locked(id, forKeyShare)

  override def lockById(id: String): Option[Model] = locked(id, forUpdate)

  private def locked(id: String, lock: String): Option[Model] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? $lock"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, id)).headOption.map(makeModel)

  override def isEmpty(id: String): Boolean =
    def membersIn(table: String) = s"SELECT 1 AS found FROM $table WHERE ${FieldConst.REPO_ID} = ? AND $groupColumn = ?"
    val sql = s"${membersIn(membershipTable)} UNION ALL ${membersIn(keptTable)} LIMIT 1"
    val values = List(RequestContext.getRepository.persistedId, id)
    manyBySqlQuery(sql, values ::: values).isEmpty

  private def assetsWritten(sql: String, values: List[Any]): Set[String] =
    collectBySqlQuery(sql, values)(rec => Some(rec(assetColumn).toString)).kept.toSet
