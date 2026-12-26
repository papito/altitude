package altitude.core.models

import altitude.core.util.DateRange
import altitude.core.util.PeopleMatch

case class NamedPath(id: String, path: List[String], externalFolderId: Option[String] = None):

  def ancestors: List[String] = path.init

  def name: String = path.last

  def label: String = path.mkString(NamedPath.SEPARATOR)

object NamedPath:
  val SEPARATOR = " › "

case class SearchFilterNames(folder: Option[NamedPath], people: List[Person], locations: List[NamedPath])

case class SearchFilters(
    description: Option[String],
    text: Option[String],
    names: SearchFilterNames,
    peopleMatch: PeopleMatch,
    takenRange: Option[DateRange],
    importedRange: Option[DateRange]):

  def narrowsDescription: Boolean =
    text.isDefined || names.folder.isDefined || names.people.nonEmpty || names.locations.nonEmpty || takenRange.isDefined ||
      importedRange.isDefined
