package altitude.core.models

/**
 * What a change of values in Custom fields did: how many assets it changed, how many of them had another value `replaced` in a
 * field of one value, and the change for its Undo, or none where the values before it are too much text to keep
 */
case class ValuesChanged(changed: Int, replaced: Int, undoable: Option[LibraryChange.EditFields])
