package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SystemMetadata

object SystemMetadataDao:
  val SYSTEM_RECORD_ID = 1

trait SystemMetadataDao extends BaseDao[SystemMetadata]:
  def updateVersion(toVersion: Int): Boolean

  def setUpgradingTo(version: Int): Unit

  def setInitialized(): Boolean

  def getSigningKey: Option[String]

  def setSigningKey(key: String): Boolean

  def getServerId: Option[String]

  def setServerId(id: String): Boolean
