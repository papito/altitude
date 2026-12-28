package altitude.core.util

import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.CountedAssets
import altitude.core.models.SceneEmbedding

case class SearchSort(field: String, direction: SortDirection):

  def isRelevance: Boolean = field == Const.Search.SORT_RELEVANCE

  def isSimilarity: Boolean = field == Const.Search.SORT_SIMILARITY

  def isScored: Boolean = isRelevance || isSimilarity

  def toJson: ujson.Obj = ujson.Obj(
    Api.Field.SearchSort.DIRECTION -> direction.toString,
    Api.Field.SearchSort.FIELD -> field
  )

  override def toString: String = s"SearchSort(field=$field, direction=${direction.id})"

object SearchSort:
  val Relevance: SearchSort = SearchSort(Const.Search.SORT_RELEVANCE, SortDirection.DESC)

  val Similarity: SearchSort = SearchSort(Const.Search.SORT_SIMILARITY, SortDirection.DESC)

case class DescribeRanking(
    embedding: SceneEmbedding,
    minCosine: Double,
    limit: Int,
    weakerRatio: Double,
    throughIndex: Boolean = false):

  def maxDistance: Double = 1 - minCosine

enum DescribedPart:
  case Nearer, Weaker

case class Described(ranking: DescribeRanking, part: DescribedPart)

case class SearchQuery(
    text: Option[String] = None,
    override val params: Map[String, Any] = Map(),
    folderIds: Set[String] = Set(),
    personIds: Set[String] = Set(),
    peopleMatch: PeopleMatch = PeopleMatch.All,
    albumIds: Set[String] = Set(),
    locationIds: Set[String] = Set(),
    fieldValues: Map[String, Set[String]] = Map(),
    takenRange: Option[DateRange] = None,
    importedRange: Option[DateRange] = None,
    bbox: Option[BoundingBox] = None,
    subset: Option[TriageSubset] = None,
    exceptIds: Set[String] = Set(),
    showsHidden: Boolean = false,
    rpp: Int = 0,
    searchSort: List[SearchSort] = List(),
    grouping: Option[SearchGrouping] = None,
    cursor: Option[SearchCursor] = None,
    resolvedText: Option[ResolvedSearchText] = None,
    totalCap: Int = Const.Search.TOTAL_CAP,
    countsTotal: Boolean = true,
    textProbeLimit: Int = Const.Search.TEXT_PROBE_LIMIT,
    describeExactLimit: Int = Const.Search.DESCRIBE_EXACT_LIMIT,
    plotsLocations: Boolean = true,
    described: Option[Described] = None)
  extends Query(params):

  if rpp < 0 then throw IllegalArgumentException(s"Invalid results per page value: $rpp")

  if searchSort.size > 1 then throw IllegalArgumentException("Only one sort currently supported")

  if grouping.isDefined && searchSort.isEmpty then throw IllegalArgumentException("A grouped search requires a sort")
  if grouping.isDefined && rpp < 1 then throw IllegalArgumentException("A grouped search requires a page size")

  lazy val textExpression: Option[SearchExpression] = text.flatMap(SearchText.parse)
  def isText: Boolean = textExpression.isDefined

  if searchSort.exists(_.isRelevance) && !isText then throw IllegalArgumentException("The Relevance sort requires Search text")

  def requireResolvedText: ResolvedSearchText =
    resolvedText.getOrElse(throw IllegalStateException("The Search text was not resolved against the repository's names"))

  def isTotalCounted: Boolean = cursor.isEmpty && countsTotal

  def isTriageView: Boolean = SearchQuery.TRIAGE_VIEW.forall((flag, value) => params.get(flag).contains(value))

  def foldsStacks: Boolean = !showsHidden && isRecycled.contains(false)

  def canSplitStacks: Boolean =
    !params.keySet.subsetOf(SearchQuery.VIEW_FLAGS) ||
      productElementNames.zip(productIterator).zip(SearchQuery.UNFILTERED.productIterator).exists {
        case ((name, value), none) => !SearchQuery.ALIKE_FOR_A_STACK(name) && value != none
      }

  def ofPrimaries: SearchQuery =
    copy(exceptIds = Set.empty, bbox = None, subset = None, described = None)

  def primariesAreMatches: Boolean = ofPrimaries == this

  def isRecycled: Option[Boolean] = params.get(FieldConst.Asset.IS_RECYCLED).collect { case flag: Boolean => flag }

  val isGrouped: Boolean = grouping.isDefined
  val isSorted: Boolean = searchSort.nonEmpty

  def asked: Seq[(String, Any)] =
    productElementNames.zip(productIterator).filterNot((name, _) => SearchQuery.BESIDE(name)).toSeq

  override def toString: String =
    s"SearchQuery(text=$text, params: $params, searchSort=${searchSort.headOption}, grouping=$grouping, cursor=${cursor.isDefined}, folderIds=$folderIds, personIds=$personIds, peopleMatch=$peopleMatch, albumIds=$albumIds, locationIds=$locationIds, fieldValues=$fieldValues, takenRange=$takenRange, importedRange=$importedRange, subset=$subset, exceptIds=${exceptIds.size}, showsHidden=$showsHidden, bbox=$bbox, rpp=$rpp)"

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
    copy(described = Some(described), totalCap = described.ranking.limit)

  def undescribed: SearchQuery =
    copy(described = None)

  def paged(rpp: Int, cursor: Option[SearchCursor]): SearchQuery =
    copy(rpp = rpp, cursor = cursor)

  override def add(_params: (String, Any)*): SearchQuery =
    copy(params = params ++ _params)

object SearchQuery:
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

  private val VIEW_FLAGS: Set[String] = Set(FieldConst.Asset.IS_TRIAGED, FieldConst.Asset.IS_RECYCLED)

  private val ALIKE_FOR_A_STACK: Set[String] =
    BESIDE ++ Set("params", "folderIds", "bbox", "subset", "showsHidden", "searchSort", "grouping")

  private lazy val UNFILTERED: SearchQuery = new SearchQuery()

  val TRIAGE_VIEW: Map[String, Any] = Map(FieldConst.Asset.IS_TRIAGED -> true, FieldConst.Asset.IS_RECYCLED -> false)

  val TRASH_VIEW: Map[String, Any] = Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> false)

  def repositoryView(withTriaged: Boolean): Map[String, Any] =
    Map(FieldConst.Asset.IS_RECYCLED -> false) ++ Option.unless(withTriaged)(FieldConst.Asset.IS_TRIAGED -> false)

  def viewOf(counted: CountedAssets): Map[String, Any] = counted match
    case CountedAssets.Sorted => repositoryView(withTriaged = false)
    case CountedAssets.Triaged => TRIAGE_VIEW
    case CountedAssets.All => repositoryView(withTriaged = true)
