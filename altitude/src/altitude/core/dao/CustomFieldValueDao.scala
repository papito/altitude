package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldValue

/**
 * The values that assets have in the Custom fields. A value that is a Preset is passed with the Preset's ID, and its row then
 * names the Preset alone. The caller of a write has locked the assets, and the field with `CustomFieldDao.shareLock`. Each write
 * returns the assets that it changed.
 */
trait CustomFieldValueDao extends BaseDao[CustomFieldValue]:
  /**
   * The values of the assets, those that are Presets in the order set for the field and the others in no order. An asset marked
   * for purging, a Recoverable asset among them, is left out.
   */
  def getOf(assetIds: Set[String]): List[CustomFieldValue]

  /** Gives the value to those of the assets that do not have it */
  def add(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def remove(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  /** Takes every value but this one from the assets */
  def removeOthers(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def clear(assetIds: Set[String], fieldId: String): Set[String]
