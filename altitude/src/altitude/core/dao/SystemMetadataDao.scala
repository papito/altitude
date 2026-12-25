package altitude.core.dao

import com.typesafe.config.Config

import altitude.core.Const
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SystemMetadata

object SystemMetadataDao:
  // The system table holds one row
  val SYSTEM_RECORD_ID = 1

  /** The DAO for the config's engine. A Migration has no `Altitude` to take it from. */
  def apply(config: Config): jdbc.SystemMetadataDao = config.getString(Const.Conf.DB_ENGINE) match
    case Const.DbEngineName.POSTGRES => new jdbc.SystemMetadataDao(config) with postgres.PostgresOverrides
    case Const.DbEngineName.SQLITE => new jdbc.SystemMetadataDao(config) with sqlite.SqliteOverrides
    case other => throw IllegalArgumentException(s"Unknown datasource [$other]")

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
