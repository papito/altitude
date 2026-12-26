package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.CustomFieldValueRow
import altitude.core.models.CustomFieldType
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldValue

abstract class CustomFieldValueDao(override val config: Config)
  extends BaseDao[CustomFieldValue]
  with FieldValueColumns
  with altitude.core.dao.CustomFieldValueDao:
  final override val tableName = "custom_field_value"

  final override type Row[T[_]] = CustomFieldValueRow[T]
  final override protected def table: Table[Row] = CustomFieldValueRow

  private val V = FieldConst.CustomFieldValue

  private def repositoryId: String = RequestContext.getRepository.persistedId

  override protected def toModel(row: CustomFieldValueRow[Sc]): CustomFieldValue =
    throw NotImplementedError("A row does not tell its value without its field and its Preset: read it by getOf")

  /** Of a row that also has the type of its field, and the value of its Preset in place of one of its own */
  override protected def makeModel(rec: Map[String, AnyRef]): CustomFieldValue =
    CustomFieldValue(
      assetId = rec(V.ASSET_ID).toString,
      fieldId = rec(V.FIELD_ID).toString,
      value = valueOf(CustomFieldType.ofStored(rec(FieldConst.CustomField.FIELD_TYPE).toString), rec),
      presetId = Option(rec(V.PRESET_ID)).map(_.toString)
    )

  override def getOf(assetIds: Set[String]): List[CustomFieldValue] =
    if assetIds.isEmpty then return Nil

    val ofPresetOrOwn = List(V.VALUE_TEXT, V.VALUE_NUMBER, V.VALUE_DATE)
      .map(column => s"COALESCE(preset.$column, given.$column) AS $column")
      .mkString(", ")
    val sql = s"""
      SELECT given.${V.ASSET_ID}, given.${V.FIELD_ID}, given.${V.PRESET_ID}, field.${FieldConst.CustomField.FIELD_TYPE},
             $ofPresetOrOwn, given.${V.VALUE_BOOLEAN}
        FROM $tableName given
             JOIN asset ON asset.${FieldConst.ID} = given.${V.ASSET_ID}
             JOIN custom_field field ON field.${FieldConst.ID} = given.${V.FIELD_ID}
             LEFT JOIN custom_field_preset preset ON preset.${FieldConst.ID} = given.${V.PRESET_ID}
       WHERE given.${FieldConst.REPO_ID} = ?
         AND given.${V.ASSET_ID} $inIdSet
         AND asset.${FieldConst.Asset.IS_PURGED} = FALSE
    ORDER BY preset.${FieldConst.CustomFieldPreset.POSITION}
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds))).map(makeModel)

  override def add(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String] =
    val (columns, values) = presetId.fold(columnsOf(value))(id => List(V.PRESET_ID -> id)).unzip
    // A value that the asset has is skipped by the unique indexes. The `WHERE` has to stay: without one,
    // SQLite reads the `ON` of `ON CONFLICT` after a `SELECT` as a join's.
    val sql = s"""
      INSERT INTO $tableName (${FieldConst.REPO_ID}, ${V.ASSET_ID}, ${V.FIELD_ID}, ${columns.mkString(", ")})
      SELECT asset.${FieldConst.REPO_ID}, asset.${FieldConst.ID}, ?, ${columns.map(_ => "?").mkString(", ")}
        FROM asset
       WHERE asset.${FieldConst.REPO_ID} = ? AND asset.${FieldConst.ID} $inIdSet
          ON CONFLICT DO NOTHING
      RETURNING ${V.ASSET_ID} AS ${FieldConst.ID}
    """
    idsOf(sql, (fieldId :: values) ::: List(repositoryId, idSet(assetIds)))

  override def remove(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String] =
    val (column, bound) = identityOf(value, presetId)
    delete(assetIds, fieldId, s"AND $column = ?", List(bound))

  override def removeOthers(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String] =
    val (column, bound) = identityOf(value, presetId)
    delete(assetIds, fieldId, s"AND $column IS DISTINCT FROM ?", List(bound))

  override def clear(assetIds: Set[String], fieldId: String): Set[String] = delete(assetIds, fieldId, "", Nil)

  /** The column that tells the value from the others of its field, with what it has there */
  private def identityOf(value: FieldValue, presetId: Option[String]): (String, String) =
    presetId.map(V.PRESET_ID -> _).orElse(value.key.map(V.VALUE_KEY -> _)).getOrElse(V.VALUE_TEXT -> value.plain)

  private def delete(assetIds: Set[String], fieldId: String, which: String, values: List[Any]): Set[String] =
    val sql = s"""
      DELETE FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ? AND ${V.ASSET_ID} $inIdSet $which
      RETURNING ${V.ASSET_ID} AS ${FieldConst.ID}
    """
    idsOf(sql, List(repositoryId, fieldId, idSet(assetIds)) ::: values)
