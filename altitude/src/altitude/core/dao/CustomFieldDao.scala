package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.FieldValue
import altitude.core.models.Preset

object CustomFieldDao:
  /** The keys that keep one field per name in a Library, and one Preset per value in a field */
  val NAME_KEY_INDEX: BaseDao.UniqueIndex =
    BaseDao.UniqueIndex("custom_field_01", "custom_field.repository_id, custom_field.name_key")
  val PRESET_KEY_INDEX: BaseDao.UniqueIndex =
    BaseDao.UniqueIndex("custom_field_preset_01", "custom_field_preset.field_id, custom_field_preset.value_key")

/**
 * Custom fields, and the Presets of each. Only this DAO writes `custom_field_preset`, which has no DAO of its own, as the type of
 * a Preset's value is its field's.
 */
trait CustomFieldDao extends BaseDao[CustomField]:
  /** By name in natural order (`SortKey`) */
  def getAll: List[CustomField]

  /**
   * The field, locked until the transaction ends, for a change of its Presets or of anything else but its name. Assets can be
   * given values in it meanwhile.
   */
  def lockById(id: String): Option[CustomField]

  /** [[lockById]] for a change of the name too, which is in a unique key. No asset can be given a value in it meanwhile. */
  def lockWithKey(id: String): Option[CustomField]

  /** The field, locked against [[lockWithKey]] until the transaction ends, for a write of values in it */
  def shareLock(id: String): Option[CustomField]

  /** In the order set for the field */
  def getPresets(field: CustomField): List[Preset]

  /** Adds the value after the field's other Presets. The caller has locked the field, or two adds could take the same position. */
  def addPreset(field: CustomField, value: FieldValue): Preset

  /** Returns the changed Preset, or none if the field has no such Preset */
  def setPresetValue(field: CustomField, presetId: String, value: FieldValue): Option[Preset]

  /** Puts the field's Presets in the order of the IDs, writing only those that move */
  def setPresetOrder(fieldId: String, presetIds: Seq[String]): Unit
