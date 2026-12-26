package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldTally
import altitude.core.models.FieldValue

/**
 * The values that assets have in the Custom fields. A value that is a Preset is passed with the Preset's ID, and its row then
 * names the Preset alone. The caller of a write has locked the assets, and the field with `CustomFieldDao.shareLock`, or with
 * `lockWithKey` for a write of all the values in it. A write to given assets returns those that it changed.
 */
trait CustomFieldValueDao extends BaseDao[CustomFieldValue]:
  /**
   * The values of the assets, those that are Presets in the order set for the field and the others in no order. An asset marked
   * for purging, a Recoverable asset among them, is left out. With `fieldIds`, only the values in those fields.
   */
  def getOf(assetIds: Set[String], fieldIds: Option[Set[String]] = None): List[CustomFieldValue]

  /** How many characters the assets' own values in the fields have, without those that are Presets */
  def countCharacters(assetIds: Set[String], fieldIds: Set[String]): Long

  /**
   * What the assets have in each field, by its ID, with its `limit` commonest values. A field in which none has a value is left
   * out. With `fieldIds`, only those fields.
   */
  def tally(assetIds: Set[String], fieldIds: Option[Set[String]], limit: Int): Map[String, FieldTally]

  /**
   * How many assets a search would show for each Preset, by its ID, and for each Yes or No, by its text, of every field, by the
   * field's ID. An asset that a Stack hides is left out where its primary has the value too. Triaged assets are counted only with
   * `countTriaged`.
   */
  def countShown(countTriaged: Boolean): Map[(String, String), Int]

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

  /** Gives each asset the value that is listed for it, which it does not have. All are in one field. */
  def addEach(values: Seq[CustomFieldValue]): Unit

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
