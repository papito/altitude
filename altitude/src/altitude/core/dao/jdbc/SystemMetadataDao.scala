package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.SystemRow
import altitude.core.models.SystemMetadata

abstract class SystemMetadataDao(override val config: Config)
  extends BaseDao[SystemMetadata]
  with altitude.core.dao.SystemMetadataDao:

  override val tableName = "system"

  final override protected val repositoryScoped = false

  final override type Row[T[_]] = SystemRow[T]
  final override protected def table: Table[Row] = SystemRow

  override protected def toModel(row: SystemRow[Sc]): SystemMetadata =
    SystemMetadata(version = row.version, isInitialized = row.isInitialized, upgradingTo = row.upgradingTo)

  override protected def makeModel(rec: Map[String, AnyRef]): SystemMetadata = SystemMetadata(
    version = rec(FieldConst.SystemMetadata.VERSION).asInstanceOf[Int],
    isInitialized = getBooleanField(rec(FieldConst.SystemMetadata.IS_INITIALIZED)),
    upgradingTo = Option(rec(FieldConst.SystemMetadata.UPGRADING_TO)).map(getIntField)
  )

  def updateVersion(toVersion: Int): Boolean =
    val version = FieldConst.SystemMetadata.VERSION
    val upgradingTo = FieldConst.SystemMetadata.UPGRADING_TO
    val sql = s"UPDATE system SET $version = ?, $upgradingTo = NULLIF($upgradingTo, ?) WHERE id = ? AND $version < ?"
    logger.trace(s"Setting the schema version to $toVersion")
    updateByBySql(sql, List(toVersion, toVersion, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID, toVersion)) == 1

  def setUpgradingTo(version: Int): Unit =
    val sql = s"UPDATE system SET ${FieldConst.SystemMetadata.UPGRADING_TO} = ? WHERE id = ?"
    updateByBySql(sql, List(version, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID)): Unit

  def setInitialized(): Boolean =
    val column = FieldConst.SystemMetadata.IS_INITIALIZED
    val sql = s"UPDATE system SET $column = ? WHERE id = ? AND $column = ?"
    updateByBySql(sql, List(true, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID, false)) == 1

  def setUninitialized(): Unit =
    val sql = s"UPDATE system SET ${FieldConst.SystemMetadata.IS_INITIALIZED} = ? WHERE id = ?"
    updateByBySql(sql, List(false, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID)): Unit

  def getSigningKey: Option[String] = textIn(FieldConst.SystemMetadata.SIGNING_KEY)

  def setSigningKey(key: String): Boolean = setOnce(FieldConst.SystemMetadata.SIGNING_KEY, key)

  def getServerId: Option[String] = textIn(FieldConst.SystemMetadata.SERVER_ID)

  def setServerId(id: String): Boolean = setOnce(FieldConst.SystemMetadata.SERVER_ID, id)

  private def textIn(column: String): Option[String] =
    val rec =
      executeAndGetOne(s"SELECT $column FROM system WHERE id = ?", List(altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID))
    Option(rec(column).asInstanceOf[String])

  private def setOnce(column: String, value: String): Boolean =
    val sql = s"UPDATE system SET $column = ? WHERE id = ? AND $column IS NULL"
    updateByBySql(sql, List(value, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID)) == 1

  override def getById(id: String): SystemMetadata =
    // Not `SELECT *`: once a Migration adds a column, PostgreSQL fails one that a connection has cached
    val sql: String = s"""
      SELECT ${FieldConst.SystemMetadata.VERSION}, ${FieldConst.SystemMetadata.IS_INITIALIZED},
             ${FieldConst.SystemMetadata.UPGRADING_TO}
        FROM system
       WHERE id = ?
     """
    getOneBySql(sql, List(id.toInt))
