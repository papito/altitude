package altitude.core.dao.jdbc

import java.time.LocalDate

import altitude.core.FieldConst
import altitude.core.models.CustomFieldType
import altitude.core.models.FieldValue

/** The columns that hold a value of a Custom field, which are the same for a Preset and for a value of an asset's own */
trait FieldValueColumns:
  this: BaseDao[?] =>

  private val V = FieldConst.CustomFieldValue

  /** The columns to write for the value, each with what to bind */
  protected def columnsOf(value: FieldValue): List[(String, Any)] =
    val inItsColumn = value match
      case FieldValue.Keyword(text) => V.VALUE_TEXT -> text
      case FieldValue.Text(text) => V.VALUE_TEXT -> text
      case FieldValue.Url(address) => V.VALUE_TEXT -> address
      case FieldValue.Date(day) => V.VALUE_DATE -> nativeLocalDate(day)
      case FieldValue.Number(number) => V.VALUE_NUMBER -> number.bigDecimal
      case FieldValue.Boolean(flag) => V.VALUE_BOOLEAN -> nativeBool(flag)
    List(inItsColumn, V.VALUE_KEY -> value.key.orNull)

  /** One of these columns in a row of `jsonRows`, which holds what [[columnsOf]] binds as text */
  protected def jsonRowValue(alias: String, column: String): String =
    val text = jsonRowColumn(alias, column)
    column match
      case V.VALUE_NUMBER => s"CAST($text AS DECIMAL)"
      case V.VALUE_DATE => dayOf(text)
      case V.VALUE_BOOLEAN => s"CAST($text AS BOOLEAN)"
      case _ => text

  /** The value in a row that also has the type of its field */
  protected def valueOf(rec: Map[String, AnyRef]): FieldValue =
    valueOf(CustomFieldType.ofStored(rec(FieldConst.CustomField.FIELD_TYPE).toString), rec)

  protected def valueOf(fieldType: CustomFieldType, rec: Map[String, AnyRef]): FieldValue = fieldType match
    case CustomFieldType.Keyword => FieldValue.Keyword(rec(V.VALUE_TEXT).toString)
    case CustomFieldType.Text => FieldValue.Text(rec(V.VALUE_TEXT).toString)
    case CustomFieldType.Url => FieldValue.Url(rec(V.VALUE_TEXT).toString)
    case CustomFieldType.Date => FieldValue.Date(LocalDate.parse(rec(V.VALUE_DATE).toString))
    case CustomFieldType.Number => FieldValue.Number(BigDecimal(rec(V.VALUE_NUMBER).toString))
    case CustomFieldType.Boolean => FieldValue.Boolean(getBooleanField(rec(V.VALUE_BOOLEAN)))
