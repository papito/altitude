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

  /** [[lockById]] for a delete or a change of the name too, which is in a unique key. No value in it can be written meanwhile. */
  def lockWithKey(id: String): Option[CustomField]

  /** The field, locked against [[lockWithKey]] until the transaction ends, for a write of values in it */
  def shareLock(id: String): Option[CustomField]

  /** In the order set for the field */
  def getPresets(field: CustomField): List[Preset]

  /** [[getPresets]] of each of the fields, by the field's ID; an empty list for a field with none */
  def getPresetsOf(fields: List[CustomField]): Map[String, List[Preset]]

  /** Adds the value after the field's other Presets. The caller has locked the field, or two adds could take the same position. */
  def addPreset(field: CustomField, value: FieldValue): Preset

  /**
   * Adds the values as the field's Presets, in the order given, ready for `CustomFieldValueDao.linkToPresets`. The field has none
   * yet, and the caller has locked it.
   */
  def addPresets(fieldId: String, values: Seq[FieldValue]): Unit

  /**
   * Frees the values that these Presets hold, so that others of the field can take them. The caller then gives each a new value
   * by [[setPresetValue]], in the same transaction.
   */
  def freePresetKeys(fieldId: String, presetIds: Set[String]): Unit

  /** Returns the changed Preset, or none if the field has no such Preset */
  def setPresetValue(field: CustomField, presetId: String, value: FieldValue): Option[Preset]

  /** Deletes the Preset with the values that name it */
  def deletePreset(fieldId: String, presetId: String): Unit

  /** Deletes the field's Presets with the values that name them, and returns how many Presets it deleted */
  def deletePresets(fieldId: String): Int

  /** Puts the field's Presets in the order of the IDs, writing only those that move */
  def setPresetOrder(fieldId: String, presetIds: Seq[String]): Unit
