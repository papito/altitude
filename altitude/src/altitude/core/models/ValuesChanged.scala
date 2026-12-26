package altitude.core.models

case class ValuesChanged(changed: Int, replaced: Int, undoable: Option[LibraryChange.EditFields])
