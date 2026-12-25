package altitude.core.dao.jdbc

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.BaseModel

/** The statements that albums and Locations share, each over its own membership table */
abstract class MembershipDao[Model <: BaseModel] extends BaseDao[Model] with altitude.core.dao.MembershipDao[Model]:
  protected val membershipTable: String

  /** The column of a membership that names the album or the Location */
  protected val groupColumn: String

  // Of every membership table
  private val assetColumn = FieldConst.RecoverableMembership.ASSET_ID

  override def addAssets(groupId: String, assetIds: Set[String]): Set[String] =
    // Selected from `asset` to drop unknown, foreign and recycled IDs. A member is skipped by the unique index rather than by a
    // test of the table, which cannot see a concurrent add's uncommitted row: that add's row is waited for, then skipped. The
    // rows are written in ID order, so two adds of the same assets wait on each other's rows in one order whatever each reads
    // them by. The rows returned are those that were new. The `WHERE` stays ahead of the `ORDER BY`: SQLite reads an upsert after
    // a `SELECT` with none as a join's `ON`.
    val sql = s"""
      INSERT INTO $membershipTable (${FieldConst.REPO_ID}, $groupColumn, $assetColumn)
      SELECT asset.${FieldConst.REPO_ID}, ?, asset.${FieldConst.ID}
        FROM asset
       WHERE asset.${FieldConst.REPO_ID} = ?
         AND asset.${FieldConst.ID} $inIdSet
         AND asset.${FieldConst.Asset.IS_RECYCLED} = ?
       ORDER BY asset.${FieldConst.ID}
          ON CONFLICT DO NOTHING
      RETURNING $assetColumn
    """

    assetsWritten(sql, List(groupId, RequestContext.getRepository.persistedId, idSet(assetIds), nativeBool(false)))

  override def removeAssets(groupId: String, assetIds: Set[String]): Set[String] =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND $groupColumn = ?
         AND $assetColumn $inIdSet
      RETURNING $assetColumn
    """

    assetsWritten(sql, List(RequestContext.getRepository.persistedId, groupId, idSet(assetIds)))

  override def shareLock(id: String): Option[Model] = locked(id, forKeyShare)

  override def lockById(id: String): Option[Model] = locked(id, forUpdate)

  private def locked(id: String, lock: String): Option[Model] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? $lock"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, id)).headOption.map(makeModel)

  override def isEmpty(id: String): Boolean =
    def membersIn(table: String) = s"SELECT 1 AS found FROM $table WHERE ${FieldConst.REPO_ID} = ? AND $groupColumn = ?"
    val sql = s"${membersIn(membershipTable)} UNION ALL ${membersIn("recoverable_membership")} LIMIT 1"
    val values = List(RequestContext.getRepository.persistedId, id)
    manyBySqlQuery(sql, values ::: values).isEmpty

  /** Runs a write of memberships that returns the asset of each */
  private def assetsWritten(sql: String, values: List[Any]): Set[String] =
    collectBySqlQuery(sql, values)(rec => Some(rec(assetColumn).toString)).kept.toSet
