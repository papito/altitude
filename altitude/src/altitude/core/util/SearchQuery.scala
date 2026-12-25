package altitude.core.util

import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.CountedAssets
import altitude.core.models.SceneEmbedding

case class SearchSort(field: String, direction: SortDirection):

  /** Computed from the Search text; no asset column */
  def isRelevance: Boolean = field == Const.Search.SORT_RELEVANCE

  /** How much a still image looks like a Describe search's description; no asset column either */
  def isSimilarity: Boolean = field == Const.Search.SORT_SIMILARITY

  /** By a value a statement computes for each match rather than a column */
  def isScored: Boolean = isRelevance || isSimilarity

  def toJson: ujson.Obj = ujson.Obj(
    Api.Field.SearchSort.DIRECTION -> direction.toString,
    Api.Field.SearchSort.FIELD -> field
  )

  override def toString: String = s"SearchSort(field=$field, direction=${direction.id})"

object SearchSort:
  val Relevance: SearchSort = SearchSort(Const.Search.SORT_RELEVANCE, SortDirection.DESC)

  val Similarity: SearchSort = SearchSort(Const.Search.SORT_SIMILARITY, SortDirection.DESC)

/**
 * `minCosine` is the Describe match threshold, a cosine to an asset's SigLIP 2 Scene embedding; `weakerRatio` the fraction of the
 * nearest ranked asset's cosine under which a ranked asset is a weaker match ([[WeakerMatches]]). `throughIndex` reads the
 * ranking through a vector index rather than one asset at a time, as the DAO decides (`SearchDao.rankingFor`); an engine without
 * one reads every ranking exactly.
 */
case class DescribeRanking(
    embedding: SceneEmbedding,
    minCosine: Double,
    limit: Int,
    weakerRatio: Double,
    throughIndex: Boolean = false):

  /** The cutoff as a statement compares it, as a cosine distance */
  def maxDistance: Double = 1 - minCosine

/** The two parts of a Describe search's ranked matches: those above the line of its weaker matches, and the weaker ones */
enum DescribedPart:
  case Nearer, Weaker

/**
 * A description as one filter of a sorted or grouped Describe search: the search is among one part of the ranked matches of its
 * other filters, and orders them as any search does.
 */
case class Described(ranking: DescribeRanking, part: DescribedPart)

case class SearchQuery(
    text: Option[String] = None,
    override val params: Map[String, Any] = Map(),
    metadataFilters: Map[String, SearchQuery.MetadataValue] = Map(),
    folderIds: Set[String] = Set(),
    personIds: Set[String] = Set(),
    // Whether the assets hold every one of `personIds` or any of them; it tells nothing apart with fewer than two people
    peopleMatch: PeopleMatch = PeopleMatch.All,
    albumIds: Set[String] = Set(),
    locationIds: Set[String] = Set(),
    // The capture days and the import days the assets fall in; an asset with no capture time is in no Date Taken range
    takenRange: Option[DateRange] = None,
    importedRange: Option[DateRange] = None,
    bbox: Option[BoundingBox] = None,
    // The assets one of the Triage summary's counts shows
    subset: Option[TriageSubset] = None,
    // The assets left out of what the other filters match: the Exclusions of an operation on a whole search
    // (`LibrarySearchService.onMatching`), and of the count its confirmation states
    exceptIds: Set[String] = Set(),
    // Whether it finds the assets that a Stack hides too, for a count of what the assets hold, such as a Person's Faces
    showsHidden: Boolean = false,
    rpp: Int = 0,
    searchSort: List[SearchSort] = List(),
    grouping: Option[SearchGrouping] = None,
    cursor: Option[SearchCursor] = None,
    resolvedText: Option[ResolvedSearchText] = None,
    // How far a first page's total counts: one past it means more. Like the two limits below, tuning carried here so a test can
    // reach it.
    totalCap: Int = Const.Search.TOTAL_CAP,
    // Off for a caller that needs no count (the empty Triage results' look into Browse)
    countsTotal: Boolean = true,
    // How many hits a group of the Search text may have and still be answered from them (SearchService.resolveText)
    textProbeLimit: Int = Const.Search.TEXT_PROBE_LIMIT,
    // How many matching assets a Describe search ranks one by one on PostgreSQL; past it, it ranks through the vector index
    describeExactLimit: Int = Const.Search.DESCRIBE_EXACT_LIMIT,
    // Whether an asset with no position of its own is on the map at the pins of its Locations, as while the Library has Locations
    // turned on (`SearchService.withResolvedScope`)
    plotsLocations: Boolean = true,
    // Set by `SearchService` for a sorted or grouped Describe search
    described: Option[Described] = None)
  extends Query(params):

  if rpp < 0 then throw IllegalArgumentException(s"Invalid results per page value: $rpp")

  if searchSort.size > 1 then throw IllegalArgumentException("Only one sort currently supported")

  // A grouped page is a bounded, fully ordered slice: its group, then the sort, then the ID
  if grouping.isDefined && searchSort.isEmpty then throw IllegalArgumentException("A grouped search requires a sort")
  if grouping.isDefined && rpp < 1 then throw IllegalArgumentException("A grouped search requires a page size")

  val hasMetadataFilters: Boolean = metadataFilters.nonEmpty

  /** None without a usable term. Lazy, so a query that is only copied (a folder scope, an added filter) is not parsed. */
  lazy val textExpression: Option[SearchExpression] = text.flatMap(SearchText.parse)
  def isText: Boolean = textExpression.isDefined

  // Relevance is computed from the text's terms: without one there is nothing to rank by
  if searchSort.exists(_.isRelevance) && !isText then throw IllegalArgumentException("The Relevance sort requires Search text")

  /**
   * A query with text is resolved (`SearchService.resolveText`) before it reaches the DAO, as its folder scope is; an unresolved
   * one is an error, not a search that silently ignores the names. `text` stays as typed, for the cursor's fingerprint.
   */
  def requireResolvedText: ResolvedSearchText =
    resolvedText.getOrElse(throw IllegalStateException("The Search text was not resolved against the repository's names"))

  /** A first page does, unless the search was asked for without one (`withoutTotal`) */
  def isTotalCounted: Boolean = cursor.isEmpty && countsTotal

  /** Whether the search is of the Triage view: it carries the view's flags, whatever else narrows it */
  def isTriageView: Boolean = SearchQuery.TRIAGE_VIEW.forall((flag, value) => params.get(flag).contains(value))

  /**
   * Whether the search leaves out the assets that a Stack hides where it finds their primary: any search of live assets. The
   * Trash shows each asset by itself, so that a purge never takes one that nobody saw.
   */
  def foldsStacks: Boolean = !showsHidden && isRecycled.contains(false)

  /**
   * Whether the search can find an asset that a Stack hides and not its primary, or the other way round. A view and a folder
   * cannot, as a Stack is in one of each (`StackRule`). Any other filter is taken for one that can, a new one too, so that none
   * loses a hidden asset for not being named here.
   */
  def canSplitStacks: Boolean =
    !params.keySet.subsetOf(SearchQuery.VIEW_FLAGS) ||
      productElementNames.zip(productIterator).zip(SearchQuery.UNFILTERED.productIterator).exists {
        case ((name, value), none) => !SearchQuery.ALIKE_FOR_A_STACK(name) && value != none
      }

  /**
   * The search by which a primary is looked for before one of its Stack is left out. Without the Exclusions, or an excluded
   * primary would leave the assets it hides to the operation. Without the map area and the Triage subset, so that a pin's count
   * and a to-do's, taken over the whole search, are those of the results they open. Without the description, as a ranking is of
   * matches that are folded already.
   */
  def ofPrimaries: SearchQuery =
    copy(exceptIds = Set.empty, bbox = None, subset = None, described = None)

  /** Whether the search is of assets in the Trash or of assets out of it, as its flag says; none when it has no such flag */
  def isRecycled: Option[Boolean] = params.get(FieldConst.Asset.IS_RECYCLED).collect { case flag: Boolean => flag }

  val isGrouped: Boolean = grouping.isDefined
  val isSorted: Boolean = searchSort.nonEmpty

  /** What the search asks: every field but those [[SearchQuery.BESIDE]] names, each under its own name */
  def asked: Seq[(String, Any)] =
    productElementNames.zip(productIterator).filterNot((name, _) => SearchQuery.BESIDE(name)).toSeq

  // Hand-written: a derived text would log a new field by default, and a description must never be logged
  override def toString: String =
    s"SearchQuery(text=$text, params: $params, searchSort=${searchSort.headOption}, grouping=$grouping, cursor=${cursor.isDefined}, metadataFilters=$metadataFilters, folderIds=$folderIds, personIds=$personIds, peopleMatch=$peopleMatch, albumIds=$albumIds, locationIds=$locationIds, takenRange=$takenRange, importedRange=$importedRange, subset=$subset, exceptIds=${exceptIds.size}, showsHidden=$showsHidden, bbox=$bbox, rpp=$rpp)"

  def withFolderIds(ids: Set[String]): SearchQuery =
    copy(folderIds = ids)

  def withExceptIds(ids: Set[String]): SearchQuery =
    copy(exceptIds = ids)

  def withResolvedText(resolved: ResolvedSearchText): SearchQuery =
    copy(resolvedText = Some(resolved))

  def withTextProbeLimit(limit: Int): SearchQuery =
    copy(textProbeLimit = limit)

  def withoutTotal: SearchQuery =
    copy(countsTotal = false)

  def describedBy(described: Described): SearchQuery =
    copy(described = Some(described))

  /** The search of the filters alone, whose matches a description ranks */
  def undescribed: SearchQuery =
    copy(described = None)

  def paged(rpp: Int, cursor: Option[SearchCursor]): SearchQuery =
    copy(rpp = rpp, cursor = cursor)

  override def add(_params: (String, Any)*): SearchQuery =
    copy(params = params ++ _params)

object SearchQuery:
  /** What a metadata filter compares a field with: its type picks the column */
  type MetadataValue = String | Boolean | Int | Long | Double

  /**
   * The fields that are no part of what a search asks, so two queries that differ in them alone are one search to a cursor
   * (`SearchCursor.scopeFingerprint`). A field not named here is in the fingerprint.
   *
   *   - `rpp` and `cursor`: a continuation may change its page size, and the cursor is the position itself.
   *   - `exceptIds`: no paged search carries Exclusions, as an excluded asset stays in the results' grid.
   *   - `resolvedText`: what `text` resolved to, while the fingerprint takes the text as typed.
   *   - `plotsLocations`: the Library's, not asked for.
   *   - `described`: `SearchCursor.describeFingerprint` takes the description and the part instead.
   *   - `totalCap`, `countsTotal`, `textProbeLimit` and `describeExactLimit`: none changes the matches or their order.
   */
  val BESIDE: Set[String] = Set(
    "rpp",
    "cursor",
    "exceptIds",
    "resolvedText",
    "plotsLocations",
    "described",
    "totalCap",
    "countsTotal",
    "textProbeLimit",
    "describeExactLimit")

  /** The flags that tell the views apart */
  private val VIEW_FLAGS: Set[String] = Set(FieldConst.Asset.IS_TRIAGED, FieldConst.Asset.IS_RECYCLED)

  /**
   * The fields that match a Stack's assets alike, or filter nothing, or that a primary is looked for without
   * ([[SearchQuery.ofPrimaries]])
   */
  private val ALIKE_FOR_A_STACK: Set[String] =
    BESIDE ++ Set("params", "folderIds", "bbox", "subset", "showsHidden", "searchSort", "grouping")

  private lazy val UNFILTERED: SearchQuery = new SearchQuery()

  /** The Triage view's flags: the triaged assets outside the trash, since an asset recycled from triage keeps its triage flag */
  val TRIAGE_VIEW: Map[String, Any] = Map(FieldConst.Asset.IS_TRIAGED -> true, FieldConst.Asset.IS_RECYCLED -> false)

  /**
   * The repository view's flags, Browse's: the assets outside the trash, the triaged ones among them only `withTriaged`, as a
   * request's `triaged=true` asks
   */
  def repositoryView(withTriaged: Boolean): Map[String, Any] =
    Map(FieldConst.Asset.IS_RECYCLED -> false) ++ Option.unless(withTriaged)(FieldConst.Asset.IS_TRIAGED -> false)

  /** The flags of the view that shows the `counted` assets and no other */
  def viewOf(counted: CountedAssets): Map[String, Any] = counted match
    case CountedAssets.Sorted => repositoryView(withTriaged = false)
    case CountedAssets.Triaged => TRIAGE_VIEW
    case CountedAssets.All => repositoryView(withTriaged = true)
