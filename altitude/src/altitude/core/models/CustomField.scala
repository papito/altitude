package altitude.core.models

import java.time.LocalDateTime

import altitude.core.ValidationException
import altitude.core.util.NameKey

case class CustomField(
    id: Option[String] = None,
    name: String,
    fieldType: CustomFieldType,
    color: Option[FieldColor] = None,
    isMultiple: Boolean,
    hasPresets: Boolean = false,
    createdAt: Option[LocalDateTime] = None)
  extends BaseModel:

  if name.isEmpty then throw ValidationException("Custom field name cannot be empty")

  if color.isDefined && !fieldType.canHaveColor then throw ValidationException("A field of this type cannot have a color")
  if hasPresets && !fieldType.canHavePresets then throw ValidationException("A field of this type cannot have Presets")
  if isMultiple && !fieldType.canBeMultiple then throw ValidationException("A field of this type cannot have several values")

  val nameKey: String = NameKey.of(name)

  def takesAnyValue: Boolean = !hasPresets && fieldType != CustomFieldType.Boolean

  def isInSearchDocuments: Boolean = fieldType.isSearched && !hasPresets
