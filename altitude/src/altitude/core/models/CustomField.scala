package altitude.core.models

import java.time.LocalDateTime

import altitude.core.ValidationException
import altitude.core.util.NameKey

/**
 * A property that a Library defines for its assets. `isMultiple` says whether an asset can have several values in it, and
 * `hasPresets` whether it takes only its Presets, even while it has none.
 */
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

  /** The key `custom_field_01` keeps unique per repository */
  val nameKey: String = NameKey.of(name)

  /** Whether its values are typed, as it has no fixed list to pick from */
  def takesAnyValue: Boolean = !hasPresets && fieldType != CustomFieldType.Boolean

  /** Whether the values that assets have in the field are in their Search documents. Presets are searched separately. */
  def isInSearchDocuments: Boolean = fieldType.isSearched && !hasPresets
