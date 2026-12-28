package altitude.core.models

import altitude.core.util.DateRange
import altitude.core.util.PeopleMatch
import altitude.core.util.TriageSubset

case class NamedPath(id: String, path: List[String], externalFolderId: Option[String] = None):

  def ancestors: List[String] = path.init

  def name: String = path.last

  def label: String = path.mkString(NamedPath.SEPARATOR)

object NamedPath:
  val SEPARATOR = " › "

case class PickedValue(field: CustomField, valueId: String, value: FieldValue):

  def id: String = s"${field.persistedId}:$valueId"

  def label: String = s"${field.name}: ${value.shown}"

case class SearchFilterNames(
    folder: Option[NamedPath],
    people: List[Person],
    locations: List[NamedPath],
    fieldValues: List[PickedValue] = Nil,
    album: Option[Album] = None)

case class SearchFilters(
    description: Option[String],
    text: Option[String],
    names: SearchFilterNames,
    subset: Option[TriageSubset],
    peopleMatch: PeopleMatch,
    takenRange: Option[DateRange],
    importedRange: Option[DateRange]):

  def narrowsDescription: Boolean =
    text.isDefined || names.folder.isDefined || names.people.nonEmpty || names.locations.nonEmpty || names.fieldValues.nonEmpty ||
      takenRange.isDefined || importedRange.isDefined
