package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import scala.collection.mutable

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.CustomFieldValueRow
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldValue
import altitude.core.models.FieldTally
import altitude.core.models.FieldValue

abstract class CustomFieldValueDao(override val config: Config)
  extends BaseDao[CustomFieldValue]
  with FieldValueColumns
  with altitude.core.dao.CustomFieldValueDao:
  final override val tableName = "custom_field_value"

  final override type Row[T[_]] = CustomFieldValueRow[T]
  final override protected def table: Table[Row] = CustomFieldValueRow

  private val V = FieldConst.CustomFieldValue

  /** The columns that hold the value of a Preset, whatever its type */
  private val OF_PRESET = List(V.VALUE_TEXT, V.VALUE_NUMBER, V.VALUE_DATE)

  private def repositoryId: String = RequestContext.getRepository.persistedId

  override protected def toModel(row: CustomFieldValueRow[Sc]): CustomFieldValue =
    throw NotImplementedError("A row does not tell its value without its field and its Preset: read it by getOf")

  /** Of a row that also has the type of its field, and the value of its Preset in place of one of its own */
  override protected def makeModel(rec: Map[String, AnyRef]): CustomFieldValue =
    CustomFieldValue(
      assetId = rec(V.ASSET_ID).toString,
      fieldId = rec(V.FIELD_ID).toString,
      value = valueOf(rec),
      presetId = Option(rec(V.PRESET_ID)).map(_.toString)
    )

  private def ofPresetOr(own: String): String =
    OF_PRESET.map(column => s"COALESCE(preset.$column, $own.$column) AS $column").mkString(", ")

  override def getOf(assetIds: Set[String], fieldIds: Option[Set[String]]): List[CustomFieldValue] =
    if assetIds.isEmpty then return Nil

    val inFields = if fieldIds.isDefined then s"AND given.${V.FIELD_ID} $inIdSet" else ""
    val sql = s"""
      SELECT given.${V.ASSET_ID}, given.${V.FIELD_ID}, given.${V.PRESET_ID}, field.${FieldConst.CustomField.FIELD_TYPE},
             ${ofPresetOr("given")}, given.${V.VALUE_BOOLEAN}
        FROM $tableName given
             JOIN asset ON asset.${FieldConst.ID} = given.${V.ASSET_ID}
             JOIN custom_field field ON field.${FieldConst.ID} = given.${V.FIELD_ID}
             LEFT JOIN custom_field_preset preset ON preset.${FieldConst.ID} = given.${V.PRESET_ID}
       WHERE given.${FieldConst.REPO_ID} = ?
         AND given.${V.ASSET_ID} $inIdSet $inFields
         AND asset.${FieldConst.Asset.IS_PURGED} = FALSE
    ORDER BY preset.${FieldConst.CustomFieldPreset.POSITION}
    """
    // Many assets can have the same long text, which is then kept once
    val kept = mutable.Map.empty[FieldValue, FieldValue]
    collectBySqlQuery(sql, List(repositoryId, idSet(assetIds)) ++ fieldIds.map(idSet)) {
      rec =>
        val read = makeModel(rec)
        Some(read.copy(value = kept.getOrElseUpdate(read.value, read.value)))
    }.kept

  override def countCharacters(assetIds: Set[String], fieldIds: Set[String]): Long =
    val sql = s"""
      SELECT COALESCE(SUM(LENGTH(${V.VALUE_TEXT})), 0) AS characters
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.ASSET_ID} $inIdSet AND ${V.FIELD_ID} $inIdSet
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds), idSet(fieldIds))).head("characters").toString.toLong

  override def tally(assetIds: Set[String], fieldIds: Option[Set[String]], limit: Int): Map[String, FieldTally] =
    val inFields = if fieldIds.isDefined then s"AND ${V.FIELD_ID} $inIdSet" else ""
    val ofAssets = s"$tableName WHERE ${FieldConst.REPO_ID} = ? AND ${V.ASSET_ID} $inIdSet $inFields"
    val identity = s"COALESCE(${V.PRESET_ID}, ${V.VALUE_KEY})"
    val ofFields = s"""
      SELECT ${V.FIELD_ID}, COUNT(DISTINCT ${V.ASSET_ID}) AS assets, COUNT(DISTINCT $identity) AS different
        FROM $ofAssets
    GROUP BY ${V.FIELD_ID}
    """
    val ofValues = s"""
      SELECT ranked.${V.FIELD_ID}, field.${FieldConst.CustomField.FIELD_TYPE}, ranked.assets, ranked.${V.VALUE_BOOLEAN},
             ${ofPresetOr("ranked")}
        FROM (SELECT ${V.FIELD_ID}, ${V.PRESET_ID}, ${V.VALUE_BOOLEAN}, COUNT(*) AS assets,
                     ${OF_PRESET.map(column => s"MIN($column) AS $column").mkString(", ")},
                     ROW_NUMBER() OVER (PARTITION BY ${V.FIELD_ID} ORDER BY COUNT(*) DESC, $identity) AS place
                FROM $ofAssets AND $identity IS NOT NULL
            GROUP BY ${V.FIELD_ID}, ${V.PRESET_ID}, ${V.VALUE_KEY}, ${V.VALUE_BOOLEAN}) ranked
             JOIN custom_field field ON field.${FieldConst.ID} = ranked.${V.FIELD_ID}
             LEFT JOIN custom_field_preset preset ON preset.${FieldConst.ID} = ranked.${V.PRESET_ID}
       WHERE ranked.place <= ?
    """
    val values = List(repositoryId, idSet(assetIds)) ++ fieldIds.map(idSet)
    val commonest = manyBySqlQuery(ofValues, values :+ limit)
      .groupMap(_(V.FIELD_ID).toString)(rec => valueOf(rec) -> getIntField(rec("assets")))
    manyBySqlQuery(ofFields, values).map {
      rec =>
        val fieldId = rec(V.FIELD_ID).toString
        val ofField = commonest.getOrElse(fieldId, Nil).sortBy((value, assets) => (-assets, value))
        fieldId -> FieldTally(getIntField(rec("assets")), getIntField(rec("different")), ofField)
    }.toMap

  override def countShown(countTriaged: Boolean): Map[(String, String), Int] =
    val A = FieldConst.Asset
    // Neither column is shared by two values of a field: a Yes or a No has no Preset
    def isSame(column: String) = s"beside.$column IS NOT DISTINCT FROM given.$column"
    val sql = s"""
      SELECT given.${V.FIELD_ID}, given.${V.PRESET_ID}, given.${V.VALUE_BOOLEAN}, COUNT(*) AS assets
        FROM $tableName given
             JOIN asset ON asset.${FieldConst.ID} = given.${V.ASSET_ID}
             LEFT JOIN $tableName beside ON beside.${V.ASSET_ID} = asset.${A.STACK_PRIMARY_ID}
                   AND beside.${V.FIELD_ID} = given.${V.FIELD_ID} AND ${isSame(V.PRESET_ID)} AND ${isSame(V.VALUE_BOOLEAN)}
       WHERE given.${FieldConst.REPO_ID} = ? AND (given.${V.PRESET_ID} IS NOT NULL OR given.${V.VALUE_BOOLEAN} IS NOT NULL)
         AND asset.${A.IS_RECYCLED} = FALSE AND asset.${A.IS_PURGED} = FALSE
         ${if countTriaged then "" else s"AND asset.${A.IS_TRIAGED} = FALSE"}
         AND beside.${V.ASSET_ID} IS NULL
    GROUP BY given.${V.FIELD_ID}, given.${V.PRESET_ID}, given.${V.VALUE_BOOLEAN}
    """
    manyBySqlQuery(sql, List(repositoryId)).map {
      rec =>
        val value = Option(rec(V.PRESET_ID)).map(_.toString).getOrElse(getBooleanField(rec(V.VALUE_BOOLEAN)).toString)
        (rec(V.FIELD_ID).toString, value) -> getIntField(rec("assets"))
    }.toMap

  override def getAssetIds(fieldId: String, presetIds: Option[Set[String]]): Set[String] =
    if presetIds.exists(_.isEmpty) then return Set.empty

    val ofPresets = if presetIds.isDefined then s"AND ${V.PRESET_ID} $inIdSet" else ""
    val sql = s"""
      SELECT DISTINCT ${V.ASSET_ID} AS ${FieldConst.ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ? $ofPresets
    """
    idsOf(sql, List(repositoryId, fieldId) ++ presetIds.map(idSet))

  override def countAssetsByField: Map[String, Int] = countAssetsBy(V.FIELD_ID, "", Nil)

  override def countAssetsByPreset(fieldId: String): Map[String, Int] =
    countAssetsBy(V.PRESET_ID, s"AND given.${V.FIELD_ID} = ? AND given.${V.PRESET_ID} IS NOT NULL", List(fieldId))

  private def countAssetsBy(column: String, which: String, values: List[Any]): Map[String, Int] =
    val A = FieldConst.Asset
    val sql = s"""
      SELECT given.$column, COUNT(DISTINCT given.${V.ASSET_ID}) AS assets
        FROM $tableName given
             JOIN asset ON asset.${FieldConst.ID} = given.${V.ASSET_ID}
       WHERE given.${FieldConst.REPO_ID} = ? AND (asset.${A.IS_PURGED} = FALSE OR asset.${A.IS_RECOVERABLE} = TRUE) $which
    GROUP BY given.$column
    """
    manyBySqlQuery(sql, repositoryId :: values).map(rec => rec(column).toString -> getIntField(rec("assets"))).toMap

  override def getAssetIdsWithSeveral(fieldId: String): Set[String] =
    val sql = s"""
      SELECT ${V.ASSET_ID} AS ${FieldConst.ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ?
    GROUP BY ${V.ASSET_ID}
      HAVING COUNT(*) > 1
    """
    idsOf(sql, List(repositoryId, fieldId))

  override def getPresetIds(assetIds: Set[String], fieldId: String): Set[String] =
    val sql = s"""
      SELECT DISTINCT ${V.PRESET_ID} AS ${FieldConst.ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ? AND ${V.ASSET_ID} $inIdSet AND ${V.PRESET_ID} IS NOT NULL
    """
    idsOf(sql, List(repositoryId, fieldId, idSet(assetIds)))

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

  override def addEach(values: Seq[CustomFieldValue]): Unit =
    if values.isEmpty then return

    val columns = V.PRESET_ID :: V.VALUE_BOOLEAN :: V.VALUE_KEY :: OF_PRESET
    val listed = List(V.ASSET_ID, V.FIELD_ID) ::: columns
    val sql = s"""
      INSERT INTO $tableName (${FieldConst.REPO_ID}, ${listed.mkString(", ")})
      SELECT ?, ${listed.map(jsonRowValue("listed", _)).mkString(", ")}
        FROM ${jsonRows("listed", listed, json = Set.empty)}
    """
    val rows = values.map {
      held =>
        val row = ujson.Obj(V.ASSET_ID -> held.assetId, V.FIELD_ID -> held.fieldId)
        held.presetId
          .fold(columnsOf(held.value))(id => List(V.PRESET_ID -> id))
          .foreach((column, bound) => if bound != null then row(column) = bound.toString)
        row
    }
    updateByBySql(sql, List(repositoryId, jsonRowsBind(rows))): Unit

  override def remove(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String] =
    val (column, bound) = identityOf(value, presetId)
    delete(assetIds, fieldId, s"AND $column = ?", List(bound))

  override def removeOthers(assetIds: Set[String], fieldId: String, value: FieldValue, presetId: Option[String]): Set[String] =
    val (column, bound) = identityOf(value, presetId)
    delete(assetIds, fieldId, s"AND $column IS DISTINCT FROM ?", List(bound))

  override def clear(assetIds: Set[String], fieldId: String): Set[String] = delete(assetIds, fieldId, "", Nil)

  override def getSpellings(field: CustomField, withPurged: Boolean): List[(FieldValue, Int)] =
    val columns = OF_PRESET.mkString(", ")
    val ofUnpurged =
      if withPurged then ""
      else
        s"""AND EXISTS (SELECT 1
                         FROM asset
                        WHERE asset.${FieldConst.ID} = $tableName.${V.ASSET_ID} AND asset.${FieldConst.Asset.IS_PURGED} = FALSE)"""
    val sql = s"""
      SELECT $columns, COUNT(*) AS assets
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ? AND ${V.PRESET_ID} IS NULL $ofUnpurged
    GROUP BY $columns
    """
    manyBySqlQuery(sql, List(repositoryId, field.persistedId))
      .map(rec => valueOf(field.fieldType, rec) -> getIntField(rec("assets")))

  // Here and in the next statement each value looks up its Preset by a key. A join could compare every value with every Preset.

  override def linkToPresets(fieldId: String): Unit =
    val P = FieldConst.CustomFieldPreset
    val sql = s"""
      UPDATE $tableName
         SET ${V.PRESET_ID} = (SELECT preset.${FieldConst.ID}
                                 FROM custom_field_preset preset
                                WHERE preset.${FieldConst.REPO_ID} = $tableName.${FieldConst.REPO_ID}
                                  AND preset.${P.FIELD_ID} = $tableName.${V.FIELD_ID}
                                  AND preset.${V.VALUE_KEY} = $tableName.${V.VALUE_KEY}),
             ${(OF_PRESET :+ V.VALUE_KEY).map(column => s"$column = NULL").mkString(", ")}
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ?
    """
    updateByBySql(sql, List(repositoryId, fieldId)): Unit

  override def unlinkFromPresets(fieldId: String): Unit =
    val columns = OF_PRESET :+ V.VALUE_KEY
    val sql = s"""
      UPDATE $tableName
         SET (${columns.mkString(", ")}) = (SELECT ${columns.map(column => s"preset.$column").mkString(", ")}
                                              FROM custom_field_preset preset
                                             WHERE preset.${FieldConst.REPO_ID} = $tableName.${FieldConst.REPO_ID}
                                               AND preset.${FieldConst.ID} = $tableName.${V.PRESET_ID}),
             ${V.PRESET_ID} = NULL
       WHERE ${FieldConst.REPO_ID} = ? AND ${V.FIELD_ID} = ?
    """
    updateByBySql(sql, List(repositoryId, fieldId)): Unit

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
