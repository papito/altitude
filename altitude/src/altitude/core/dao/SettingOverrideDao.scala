package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SettingOverride

/** The context Library's overrides, each keyed by its Setting's name */
trait SettingOverrideDao extends BaseDao[SettingOverride]:
  def getAll: Map[String, String]

  /** Adds each override, or replaces the value of one the Library has */
  def setValues(values: Map[String, String]): Unit

  /** A name the Library does not override is passed over */
  def deleteByNames(names: Set[String]): Unit
