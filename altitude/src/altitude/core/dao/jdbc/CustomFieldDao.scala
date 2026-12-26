package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.CustomFieldRow
import altitude.core.models.CustomField
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldColor
import altitude.core.models.FieldValue
import altitude.core.models.Preset
import altitude.core.util.SortKey

abstract class CustomFieldDao(override val config: Config)
  extends BaseDao[CustomField]
  with FieldValueColumns
  with altitude.core.dao.CustomFieldDao:
  final override val tableName = "custom_field"

  final override type Row[T[_]] = CustomFieldRow[T]
  final override protected def table: Table[Row] = CustomFieldRow

  private val F = FieldConst.CustomField

  private val PRESETS = "custom_field_preset"
  private val P = FieldConst.CustomFieldPreset

  /**
   * With 66,000 values, a switch to 100 Presets loses 0.3 s without fresh statistics, one to 1,000 loses 2 s, and one to 66,000
   * takes minutes. Up to this many Presets, fresh statistics are not worth a wait for the table's lock.
   */
  private val MAX_PRESETS_WITHOUT_STATISTICS = 100

  private def repositoryId: String = RequestContext.getRepository.persistedId

  override protected val sortKeyColumns: Map[String, String] = Map(F.NAME -> F.NAME_SORT)

  override protected def toModel(row: CustomFieldRow[Sc]): CustomField =
    CustomField(
      id = Option(row.id),
      name = row.name,
      fieldType = CustomFieldType.ofStored(row.fieldType),
      color = row.color.map(colorOf),
      isMultiple = row.isMultiple,
      hasPresets = row.hasPresets,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): CustomField =
    CustomField(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(F.NAME).asInstanceOf[String],
      fieldType = CustomFieldType.ofStored(rec(F.FIELD_TYPE).asInstanceOf[String]),
      color = Option(rec(F.COLOR)).map(color => colorOf(color.asInstanceOf[String])),
      isMultiple = getBooleanField(rec(F.IS_MULTIPLE)),
      hasPresets = getBooleanField(rec(F.HAS_PRESETS)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  private def colorOf(dbValue: String): FieldColor =
    FieldColor.fromDbValue(dbValue).getOrElse(throw IllegalStateException(s"Unknown Custom field color stored: $dbValue"))

  override def add(field: CustomField): CustomField =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${F.NAME}, ${F.NAME_KEY}, ${F.NAME_SORT},
                                ${F.FIELD_TYPE}, ${F.COLOR}, ${F.IS_MULTIPLE}, ${F.HAS_PRESETS})
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
    """

    val id = BaseDao.genId
    addRecord(
      sql,
      List(
        id,
        repositoryId,
        field.name,
        field.nameKey,
        SortKey.of(field.name).bytes,
        field.fieldType.dbValue,
        field.color.map(_.dbValue).orNull,
        nativeBool(field.isMultiple),
        nativeBool(field.hasPresets)
      )
    )
    field.copy(id = Some(id))

  override def getAll: List[CustomField] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? ORDER BY ${F.NAME_SORT}, ${FieldConst.ID}"
    manyBySqlQuery(sql, List(repositoryId)).map(makeModel)

  override def lockById(id: String): Option[CustomField] = locked(id, forNoKeyUpdate)

  override def lockWithKey(id: String): Option[CustomField] = locked(id, forUpdate)

  override def shareLock(id: String): Option[CustomField] = locked(id, forKeyShare)

  private def presetOf(field: CustomField)(rec: Map[String, AnyRef]): Preset =
    Preset(
      id = Some(rec(FieldConst.ID).toString),
      fieldId = field.persistedId,
      position = getIntField(rec(P.POSITION)),
      value = valueOf(field.fieldType, rec),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def getPresets(field: CustomField): List[Preset] =
    val sql = s"SELECT * FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ? ORDER BY ${P.POSITION}"
    manyBySqlQuery(sql, List(repositoryId, field.persistedId)).map(presetOf(field))

  override def getPresetsOf(fields: List[CustomField]): Map[String, List[Preset]] =
    if fields.isEmpty then return Map.empty

    val sql = s"SELECT * FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} $inIdSet ORDER BY ${P.POSITION}"
    val ofField = manyBySqlQuery(sql, List(repositoryId, idSet(fields.map(_.persistedId).toSet))).groupBy(_(P.FIELD_ID).toString)
    fields.map(field => field.persistedId -> ofField.getOrElse(field.persistedId, Nil).map(presetOf(field))).toMap

  override def addPreset(field: CustomField, value: FieldValue): Preset =
    val (columns, values) = columnsOf(value).unzip
    val nextPosition =
      s"SELECT COALESCE(MAX(${P.POSITION}) + 1, 0) FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ?"
    val sql = s"""
      INSERT INTO $PRESETS (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${P.FIELD_ID}, ${columns.mkString(", ")}, ${P.POSITION})
           VALUES (?, ?, ?, ${columns.map(_ => "?").mkString(", ")}, ($nextPosition))
        RETURNING *
    """
    val scope = List(repositoryId, field.persistedId)
    presetOf(field)(executeAndGetOne(sql, BaseDao.genId :: scope ::: values ::: scope))

  override def addPresets(fieldId: String, values: Seq[FieldValue]): Unit =
    if values.isEmpty then return

    // The values of a field are all of its type, and so in the same columns
    val columns = columnsOf(values.head).map(_._1)
    val sql = s"""
      INSERT INTO $PRESETS (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${P.FIELD_ID}, ${P.POSITION}, ${columns.mkString(", ")})
      SELECT ${jsonRowColumn("listed", FieldConst.ID)}, ?, ?, CAST(${jsonRowColumn("listed", P.POSITION)} AS INTEGER),
             ${columns.map(jsonRowValue("listed", _)).mkString(", ")}
        FROM ${jsonRows("listed", FieldConst.ID :: P.POSITION :: columns, json = Set.empty)}
    """
    val rows = values.zipWithIndex.map {
      (value, index) =>
        val row = ujson.Obj(FieldConst.ID -> BaseDao.genId, P.POSITION -> index)
        columnsOf(value).foreach((column, bound) => row(column) = bound.toString)
        row
    }
    updateByBySql(sql, List(repositoryId, fieldId, jsonRowsBind(rows))): Unit
    // With old statistics, PostgreSQL's foreign key check of each value that names a Preset can read all of the field's Presets
    if values.size > MAX_PRESETS_WITHOUT_STATISTICS then gatherStatistics(PRESETS)

  override def freePresetKeys(fieldId: String, presetIds: Set[String]): Unit =
    val sql = s"""
      UPDATE $PRESETS
         SET ${FieldConst.CustomFieldValue.VALUE_KEY} = ${FieldConst.ID}
       WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    if presetIds.nonEmpty then updateByBySql(sql, List(repositoryId, fieldId, idSet(presetIds))): Unit

  override def setPresetValue(field: CustomField, presetId: String, value: FieldValue): Option[Preset] =
    val (columns, values) = columnsOf(value).unzip
    val sql = s"""
      UPDATE $PRESETS
         SET ${columns.map(column => s"$column = ?").mkString(", ")}
       WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ? AND ${FieldConst.ID} = ?
      RETURNING *
    """
    manyBySqlQuery(sql, values ::: List(repositoryId, field.persistedId, presetId)).headOption.map(presetOf(field))

  override def deletePreset(fieldId: String, presetId: String): Unit =
    val sql = s"DELETE FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ? AND ${FieldConst.ID} = ?"
    updateByBySql(sql, List(repositoryId, fieldId, presetId)): Unit

  override def deletePresets(fieldId: String): Unit =
    val sql = s"DELETE FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ?"
    updateByBySql(sql, List(repositoryId, fieldId)): Unit

  override def setPresetOrder(fieldId: String, presetIds: Seq[String]): Unit =
    val position = s"CAST(${jsonRowColumn("ordered", P.POSITION)} AS INTEGER)"
    val sql = s"""
      UPDATE $PRESETS
         SET ${P.POSITION} = $position
        FROM ${jsonRows("ordered", List(FieldConst.ID, P.POSITION), json = Set.empty)}
       WHERE $PRESETS.${FieldConst.ID} = ${jsonRowColumn("ordered", FieldConst.ID)}
         AND $PRESETS.${FieldConst.REPO_ID} = ?
         AND $PRESETS.${P.FIELD_ID} = ?
         AND $PRESETS.${P.POSITION} <> $position
    """
    val rows = presetIds.zipWithIndex.map((id, index) => ujson.Obj(FieldConst.ID -> id, P.POSITION -> index))
    updateByBySql(sql, List(jsonRowsBind(rows), repositoryId, fieldId)): Unit
