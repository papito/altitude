package altitude.core.service

/**
 * What an add of a folder, a Location or a Category by name answers: the row, and whether it was adopted. An add in Browse under
 * a name that a Triaged folder, or a Triaged Location of the same kind, holds adds nothing: it takes that row into Browse and
 * answers it as it is stored, under its own name, a Location with its own pin and Category. An add of a deleted folder's name
 * adds nothing either, but brings that folder back: `inTrash` is its row as it was there. `intoBrowse` has the IDs of the Triaged
 * folders that the add of a folder took into Browse: the folder itself, those above it, or both.
 */
case class Added[Row](row: Row, adopted: Boolean = false, inTrash: Option[Row] = None, intoBrowse: Set[String] = Set.empty)
