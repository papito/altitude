package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.SettingOverride

trait SettingOverrideDao extends BaseDao[SettingOverride]:
  def getAll: Map[String, String]

  def setValues(values: Map[String, String]): Unit

  def deleteByNames(names: Set[String]): Unit
