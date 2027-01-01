package altitude.core.dao.jdbc

import java.time.ZoneOffset

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.models.BaseModel

abstract class MembershipDao[Model <: BaseModel] extends BaseDao[Model] with altitude.core.dao.MembershipDao[Model]:
  protected val membershipTable: String

  protected val groupColumn: String

  private val assetColumn = FieldConst.RecoverableMembership.ASSET_ID

  final protected val keptTable = "recoverable_membership"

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

  private def addTo(table: String, groupId: String, assetIds: Set[String], test: String): Set[String] =
    // Without the `ORDER BY`, two adds of the same assets could wait for each other's rows and deadlock on PostgreSQL.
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

  override def shareLockAll(ids: Set[String]): List[Model] =
    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
    ORDER BY ${FieldConst.ID}
         $forKeyShare
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(ids))).map(makeModel)

  override def lockById(id: String): Option[Model] = locked(id, forUpdate)

  override def isEmpty(id: String): Boolean =
    def membersIn(table: String) = s"SELECT 1 AS found FROM $table WHERE ${FieldConst.REPO_ID} = ? AND $groupColumn = ?"
    val sql = s"${membersIn(membershipTable)} UNION ALL ${membersIn(keptTable)} LIMIT 1"
    val values = List(RequestContext.getRepository.persistedId, id)
    manyBySqlQuery(sql, values ::: values).isEmpty

  private def assetsWritten(sql: String, values: List[Any]): Set[String] =
    collectBySqlQuery(sql, values)(rec => Some(rec(assetColumn).toString)).kept.toSet
