package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDate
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

abstract class CustomFieldDao(override val config: Config) extends BaseDao[CustomField] with altitude.core.dao.CustomFieldDao:
  final override val tableName = "custom_field"

  final override type Row[T[_]] = CustomFieldRow[T]
  final override protected def table: Table[Row] = CustomFieldRow

  private val F = FieldConst.CustomField

  private val PRESETS = "custom_field_preset"
  private val P = FieldConst.CustomFieldPreset

  private def repositoryId: String = RequestContext.getRepository.persistedId

  override protected val sortKeyColumns: Map[String, String] = Map(F.NAME -> F.NAME_SORT)

  override protected def toModel(row: CustomFieldRow[Sc]): CustomField =
    CustomField(
      id = Option(row.id),
      name = row.name,
      fieldType = typeOf(row.fieldType),
      color = row.color.map(colorOf),
      isMultiple = row.isMultiple,
      hasPresets = row.hasPresets,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): CustomField =
    CustomField(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(F.NAME).asInstanceOf[String],
      fieldType = typeOf(rec(F.FIELD_TYPE).asInstanceOf[String]),
      color = Option(rec(F.COLOR)).map(color => colorOf(color.asInstanceOf[String])),
      isMultiple = getBooleanField(rec(F.IS_MULTIPLE)),
      hasPresets = getBooleanField(rec(F.HAS_PRESETS)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  private def typeOf(dbValue: String): CustomFieldType =
    CustomFieldType.fromDbValue(dbValue).getOrElse(throw IllegalStateException(s"Unknown Custom field type stored: $dbValue"))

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

  private def presetOf(field: CustomField)(rec: Map[String, AnyRef]): Preset =
    def stored(column: String): String = rec(column).toString

    Preset(
      id = Some(stored(FieldConst.ID)),
      fieldId = field.persistedId,
      position = getIntField(rec(P.POSITION)),
      value = field.fieldType match
        case CustomFieldType.Keyword => FieldValue.Keyword(stored(P.VALUE_TEXT))
        case CustomFieldType.Url => FieldValue.Url(stored(P.VALUE_TEXT))
        case CustomFieldType.Date => FieldValue.Date(LocalDate.parse(stored(P.VALUE_DATE)))
        case CustomFieldType.Number => FieldValue.Number(BigDecimal(stored(P.VALUE_NUMBER)))
        case other => throw IllegalStateException(s"A Preset is stored for a field of type ${other.dbValue}")
      ,
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  /** The columns that hold a Preset's value, each with what to bind */
  private def valueColumns(value: FieldValue): List[(String, Any)] =
    val inItsColumn = value match
      case FieldValue.Keyword(text) => P.VALUE_TEXT -> text
      case FieldValue.Url(address) => P.VALUE_TEXT -> address
      case FieldValue.Date(day) => P.VALUE_DATE -> nativeLocalDate(day)
      case FieldValue.Number(number) => P.VALUE_NUMBER -> number.bigDecimal
      case FieldValue.Text(_) | FieldValue.Boolean(_) => throw IllegalArgumentException("A value of this type cannot be a Preset")
    List(inItsColumn, P.VALUE_KEY -> value.key.orNull)

  override def getPresets(field: CustomField): List[Preset] =
    val sql = s"SELECT * FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ? ORDER BY ${P.POSITION}"
    manyBySqlQuery(sql, List(repositoryId, field.persistedId)).map(presetOf(field))

  override def addPreset(field: CustomField, value: FieldValue): Preset =
    val (columns, values) = valueColumns(value).unzip
    val nextPosition =
      s"SELECT COALESCE(MAX(${P.POSITION}) + 1, 0) FROM $PRESETS WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ?"
    val sql = s"""
      INSERT INTO $PRESETS (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${P.FIELD_ID}, ${columns.mkString(", ")}, ${P.POSITION})
           VALUES (?, ?, ?, ${columns.map(_ => "?").mkString(", ")}, ($nextPosition))
        RETURNING *
    """
    val scope = List(repositoryId, field.persistedId)
    presetOf(field)(executeAndGetOne(sql, BaseDao.genId :: scope ::: values ::: scope))

  override def setPresetValue(field: CustomField, presetId: String, value: FieldValue): Option[Preset] =
    val (columns, values) = valueColumns(value).unzip
    val sql = s"""
      UPDATE $PRESETS
         SET ${columns.map(column => s"$column = ?").mkString(", ")}
       WHERE ${FieldConst.REPO_ID} = ? AND ${P.FIELD_ID} = ? AND ${FieldConst.ID} = ?
      RETURNING *
    """
    manyBySqlQuery(sql, values ::: List(repositoryId, field.persistedId, presetId)).headOption.map(presetOf(field))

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
