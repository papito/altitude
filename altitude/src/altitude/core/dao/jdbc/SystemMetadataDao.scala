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

  // The table has no repository_id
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

  def updateVersion(toVersion: Int): Unit =
    val upgradingTo = FieldConst.SystemMetadata.UPGRADING_TO
    val sql =
      s"UPDATE system SET ${FieldConst.SystemMetadata.VERSION} = ?, $upgradingTo = NULLIF($upgradingTo, ?) WHERE id = ?"
    logger.trace(s"Setting the schema version to $toVersion")
    val stamped = updateByBySql(sql, List(toVersion, toVersion, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID))
    // A schema with no row stamped would read as a fresh database at the next start, and get the schema script run over it
    if stamped != 1 then throw IllegalStateException(s"No system row was stamped with schema version $toVersion")

  def setUpgradingTo(version: Int): Unit =
    val sql = s"UPDATE system SET ${FieldConst.SystemMetadata.UPGRADING_TO} = ? WHERE id = ?"
    updateByBySql(sql, List(version, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID)): Unit

  // Only while the instance is not set up, so of two setups at once the second waits on the row (PostgreSQL) and then matches
  // nothing; SQLite runs writers one at a time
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

  // Only while the column is NULL, so of two instances starting at once the second writes nothing and adopts the first one's
  // value
  private def setOnce(column: String, value: String): Boolean =
    val sql = s"UPDATE system SET $column = ? WHERE id = ? AND $column IS NULL"
    updateByBySql(sql, List(value, altitude.core.dao.SystemMetadataDao.SYSTEM_RECORD_ID)) == 1

  // The one row's ID is an integer, bound as one. A Migration can add a column to the table, and PostgreSQL then fails a
  // `SELECT *` that a connection has cached.
  override def getById(id: String): SystemMetadata =
    val sql: String = s"""
      SELECT ${FieldConst.SystemMetadata.VERSION}, ${FieldConst.SystemMetadata.IS_INITIALIZED},
             ${FieldConst.SystemMetadata.UPGRADING_TO}
        FROM system
       WHERE id = ?
     """
    getOneBySql(sql, List(id.toInt))
