package altitude.core.models

/** A Library's own value of a Library-scoped Setting, as text; the registry in [[Settings]] types it */
case class SettingOverride(name: String, value: String) extends BaseModel with NoId with NoDates
