package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.FieldValue
import altitude.core.models.Preset

object CustomFieldDao:
  val NAME_KEY_INDEX: BaseDao.UniqueIndex =
    BaseDao.UniqueIndex("custom_field_01", "custom_field.repository_id, custom_field.name_key")
  val PRESET_KEY_INDEX: BaseDao.UniqueIndex =
    BaseDao.UniqueIndex("custom_field_preset_01", "custom_field_preset.field_id, custom_field_preset.value_key")

trait CustomFieldDao extends BaseDao[CustomField]:
  def getAll: List[CustomField]

  def lockById(id: String): Option[CustomField]

  def lockWithKey(id: String): Option[CustomField]

  def shareLock(id: String): Option[CustomField]

  def getPresets(field: CustomField): List[Preset]

  def getPresetsOf(fields: List[CustomField]): Map[String, List[Preset]]

  def addPreset(field: CustomField, value: FieldValue): Preset

  def addPresets(fieldId: String, values: Seq[FieldValue]): Unit

  def freePresetKeys(fieldId: String, presetIds: Set[String]): Unit

  def setPresetValue(field: CustomField, presetId: String, value: FieldValue): Option[Preset]

  def deletePreset(fieldId: String, presetId: String): Unit

  def deletePresets(fieldId: String): Unit

  def setPresetOrder(fieldId: String, presetIds: Seq[String]): Unit
