package altitude.core.models

/**
 * The type of a Custom field, which never changes, the options that a field of the type can have, and whether the Search text
 * finds its values. Persist `dbValue`, never the enum name.
 */
enum CustomFieldType(
    val dbValue: String,
    val canHaveColor: Boolean = true,
    val canHavePresets: Boolean = true,
    val canBeMultiple: Boolean = true,
    val isMultipleByDefault: Boolean = false,
    val isSearched: Boolean = false):
  case Keyword extends CustomFieldType("keyword", isMultipleByDefault = true, isSearched = true)
  case Text
    extends CustomFieldType("text", canHaveColor = false, canHavePresets = false, canBeMultiple = false, isSearched = true)
  case Date extends CustomFieldType("date")
  case Number extends CustomFieldType("number")
  case Boolean extends CustomFieldType("boolean", canHavePresets = false, canBeMultiple = false)
  case Url extends CustomFieldType("url", isSearched = true)

object CustomFieldType:
  /** The type of a stored field */
  def ofStored(dbValue: String): CustomFieldType =
    values.find(_.dbValue == dbValue).getOrElse(throw IllegalStateException(s"Unknown Custom field type stored: $dbValue"))
