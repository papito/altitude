package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldTally
import altitude.core.models.FieldValue

trait CustomFieldValueDao extends BaseDao[CustomFieldValue]:
  def getOf(assetIds: Set[String], fieldIds: Option[Set[String]] = None): List[CustomFieldValue]

  def countCharacters(assetIds: Set[String], fieldIds: Set[String]): Long

  def tally(assetIds: Set[String], fieldIds: Option[Set[String]], limit: Int): Map[String, FieldTally]

  def foreachSearchable(fieldId: String)(f: (String, String) => Unit): Unit

  def getAssetIds(fieldId: String, presetIds: Option[Set[String]]): Set[String]

  def countAssetsByField: Map[String, Int]

  def countAssetsByPreset(fieldId: String): Map[String, Int]

  def getAssetIdsWithSeveral(fieldId: String): Set[String]

  def getPresetIds(assetIds: Set[String], fieldId: String): Set[String]

  def add(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def addEach(values: Seq[CustomFieldValue]): Unit

  def remove(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def removeOthers(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String]

  def clear(assetIds: Set[String], fieldId: String): Set[String]

  def getSpellings(field: CustomField, withPurged: Boolean): List[(FieldValue, Int)]

  def linkToPresets(fieldId: String): Unit

  def unlinkFromPresets(fieldId: String): Unit
