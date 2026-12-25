package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SystemMetadata

object SystemMetadataDao:
  // The system table holds one row
  val SYSTEM_RECORD_ID = 1

trait SystemMetadataDao extends BaseDao[SystemMetadata]:
  /**
   * Stamps the schema version on the system row, which ends a Migration that leads to it, unless the row has that version or a
   * later one; whether this call stamped it
   */
  def updateVersion(toVersion: Int): Boolean

  /** Records that a Migration to the schema version is under way, until [[updateVersion]] stamps that version */
  def setUpgradingTo(version: Int): Unit

  /** Marks the instance set up unless it is already; whether this call marked it */
  def setInitialized(): Boolean

  /** The Base64 key of signed content URLs */
  def getSigningKey: Option[String]

  /** Stores the key unless one is stored already; whether this call stored it */
  def setSigningKey(key: String): Boolean

  def getServerId: Option[String]

  /** Stores the server's ID unless one is stored already; whether this call stored it */
  def setServerId(id: String): Boolean
