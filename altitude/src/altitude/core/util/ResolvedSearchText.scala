package altitude.core.util

import altitude.core.models.Feature

enum SearchSource(val relevance: Int, val feature: Option[Feature] = None):
  case Person extends SearchSource(5, Some(Feature.People))
  case Location extends SearchSource(4, Some(Feature.Locations))
  case Category extends SearchSource(3, Some(Feature.Locations))
  case Folder extends SearchSource(2, Some(Feature.Folders))
  case Album extends SearchSource(2, Some(Feature.Albums))
  case Preset extends SearchSource(2)

  case Document extends SearchSource(1)

object SearchSource:

  val names: Set[SearchSource] = values.toSet - Document

case class SearchName(
    id: String,
    name: String,
    parentId: Option[String] = None,
    isTriaged: Boolean = false,
    isExternal: Boolean = false)

case class ResolvedSearchTerm(term: SearchTerm, ids: Map[SearchSource, Set[String]])

case class ResolvedSearchGroup(alternatives: Seq[ResolvedSearchTerm], isComplete: Boolean = false):

  def isPositive: Boolean = alternatives.forall(!_.term.isExcluded)

case class ResolvedSearchText(groups: Seq[ResolvedSearchGroup], candidates: Option[Set[String]] = None)
