package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldValue

/**
 * The values that assets have in the Custom fields. A value that is a Preset is passed with the Preset's ID, and its row then
 * names the Preset alone. The caller of a write has locked the assets, and the field with `CustomFieldDao.shareLock`, or with
 * `lockWithKey` for a write of all the values in it. A write to given assets returns those that it changed.
 */
trait CustomFieldValueDao extends BaseDao[CustomFieldValue]:
  /**
   * The values of the assets, those that are Presets in the order set for the field and the others in no order. An asset marked
   * for purging, a Recoverable asset among them, is left out.
   */
  def getOf(assetIds: Set[String]): List[CustomFieldValue]

  /** The assets that have a value in the field, or only those that have one of the Presets, whatever their state */
  def getAssetIds(fieldId: String, presetIds: Option[Set[String]]): Set[String]

  /** How many assets have a value in each field, without those waiting to be purged. A field with none is left out. */
  def countAssetsByField: Map[String, Int]

  /** How many assets have each Preset of the field, counted as [[countAssetsByField]] counts them */
  def countAssetsByPreset(fieldId: String): Map[String, Int]

  /** The assets that have two values or more in the field, whatever their state */
  def getAssetIdsWithSeveral(fieldId: String): Set[String]

  /** The field's Presets that at least one of the assets has */
  def getPresetIds(assetIds: Set[String], fieldId: String): Set[String]

  /** Gives the value to those of the assets that do not have it */
  def add(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def remove(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  /** Takes every value but this one from the assets */
  def removeOthers(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def clear(assetIds: Set[String], fieldId: String): Set[String]

  /**
   * The assets' own values in the field, each spelling of a value by itself, with the number of assets that spell it so.
   * `withPurged` counts the assets marked for purging too, a Recoverable asset among them.
   */
  def getSpellings(field: CustomField, withPurged: Boolean): List[(FieldValue, Int)]

  /** Makes each value in the field name the Preset that equals it, and hold no value of its own. Each has such a Preset. */
  def linkToPresets(fieldId: String): Unit

  /** Gives each value in the field the value of its Preset as its own. It names no Preset then. */
  def unlinkFromPresets(fieldId: String): Unit
