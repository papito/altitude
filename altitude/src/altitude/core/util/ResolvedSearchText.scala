package altitude.core.util

import altitude.core.models.Feature

/** Where a term of the Search text can match, with the Relevance a match there is worth and the Feature it is of, if any */
enum SearchSource(val relevance: Int, val feature: Option[Feature] = None):
  case Person extends SearchSource(5, Some(Feature.People))
  case Location extends SearchSource(4, Some(Feature.Locations))
  case Category extends SearchSource(3, Some(Feature.Locations))
  case Folder extends SearchSource(2, Some(Feature.Folders))
  case Album extends SearchSource(2, Some(Feature.Albums))
  case Preset extends SearchSource(2)

  /** The asset's own Search document: the words of its file name and of its own values */
  case Document extends SearchSource(1)

object SearchSource:

  /** The repository's names, read and matched before a search runs */
  val names: Set[SearchSource] = values.toSet - Document

/**
 * A candidate of a name source: `parentId` is a folder's parent, or the Category of a Location that has one, `isTriaged` the flag
 * of a Triaged folder or a Triaged Location, a Category's included, and `isExternal` whether a folder is of an External folder. A
 * Search text resolves against every candidate; only a list of options reads the two.
 */
case class SearchName(
    id: String,
    name: String,
    parentId: Option[String] = None,
    isTriaged: Boolean = false,
    isExternal: Boolean = false)

/**
 * For each name source with a match, the IDs the search filters that source's relation by: a Category gives its Locations' IDs,
 * and a folder adds every folder below it. A source without a match has no entry, and [[SearchSource.Document]] never has one:
 * the engine matches the document itself.
 */
case class ResolvedSearchTerm(term: SearchTerm, ids: Map[SearchSource, Set[String]])

/**
 * A [[SearchGroup]] with its terms resolved. A complete group is a positive one whose every possible match the probe read, no
 * more of them than its limit: the candidates of the text are within those matches, so a search tests it no further.
 */
case class ResolvedSearchGroup(alternatives: Seq[ResolvedSearchTerm], isComplete: Boolean = false):

  /** A group none of whose alternatives is excluded: the only kind whose matches can be read as a set of assets */
  def isPositive: Boolean = alternatives.forall(!_.term.isExcluded)

/**
 * A [[SearchExpression]] resolved against the repository's names as they were when read, afresh for every search and every page.
 *
 * `candidates`, the intersection of the complete groups' matches, are the only assets the search reads (the selective path), and
 * an empty set answers it with nothing. Without them, the text is matched over the whole library (the broad path).
 */
case class ResolvedSearchText(groups: Seq[ResolvedSearchGroup], candidates: Option[Set[String]] = None)
