package altitude.core.dao

import altitude.core.models.CountedAssets
import altitude.core.models.MapBounds
import altitude.core.models.MapCell
import altitude.core.models.MapLocation
import altitude.core.models.TriageSummary
import altitude.core.util.BoundingBox
import altitude.core.util.DescribeRanking
import altitude.core.util.GroupedSearchPage
import altitude.core.util.ResolvedSearchText
import altitude.core.util.SearchName
import altitude.core.util.SearchPage
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSource
import altitude.core.util.TriageSubset

trait SearchDao:
  /** One ordered page of a flat search, each asset with its position in the order */
  def search(query: SearchQuery): SearchPage

  def searchGrouped(query: SearchQuery): GroupedSearchPage

  /**
   * One page of a Describe search: the matches whose SigLIP 2 embedding has a cosine of at least `minCosine` to the
   * description's, at most `limit`, nearest first, then by ID. The cursor is a row's cosine distance and ID. The page that
   * crosses the line, the first page or a later one, says where the weaker matches begin (cosine under `weakerRatio` of the
   * nearest's, `SearchPage.weaker`). Sort and grouping are ignored; an asset with no embedding is in no page. The caller's
   * transaction is set up for the vector search (`TransactionManager.withVectorSearch`).
   */
  def describe(query: SearchQuery, ranking: DescribeRanking): SearchPage

  /**
   * How this engine ranks `query`'s matches: through its vector index when it has one and the matches are many, exactly
   * otherwise. A search within a description's matches (`SearchQuery.described`) reads it here once for all its statements.
   */
  def rankingFor(query: SearchQuery, ranking: DescribeRanking): DescribeRanking

  /** Exact, without reading any asset, and without the assets that a Stack hides ([[countHidden]]) */
  def count(query: SearchQuery): Int

  /** How many of the matches [[count]] counts are External assets */
  def countExternal(query: SearchQuery): Int

  /**
   * How many live assets the matches hide in their Stacks, or how many External ones, or only how many that `among` finds: none
   * of them is a match itself
   */
  def countHidden(query: SearchQuery, among: Option[SearchQuery] = None, externalOnly: Boolean = false): Int

  /** Up to the query's cap; one past the cap means more */
  def cappedCount(query: SearchQuery): Int

  /** Exact, as `count` is: the search's count and the count of each Triage subset of it, read in one pass over its matches */
  def triageSummary(query: SearchQuery): TriageSummary

  /**
   * The Triage to-dos of each of the given assets the query matches, in the to-dos' order, read in one statement by the filters
   * `triageSummary` counts with: what the asset's Triage subsets' searches find it by. An asset the query matches with no to-do
   * has none; an ID it does not match is absent. No asset is no read.
   */
  def triageTodos(query: SearchQuery, assetIds: Set[String]): Map[String, List[TriageSubset]]

  /** The ID of every asset the query matches, however many: the assets `count` counts, with no cap, page or order */
  def matchingIds(query: SearchQuery): Set[String]

  /** Folder ID to how many of the `counted` assets it holds itself, its subfolders' left out. A folder with none is absent. */
  def countByFolder(counted: CountedAssets): Map[String, Int]

  /**
   * Of the folders, each by its ID and the IDs of the folders a search of it reaches (itself and every folder below it), those in
   * which such a search finds one of the `counted` assets. Each is asked by an EXISTS of its own, which ends at the first asset
   * it finds, so what a folder costs does not grow with what it holds; all of them in one statement.
   *
   * Over 100,000 assets the panel's folder options take 5 to 20 ms on PostgreSQL and 3 to 12 ms on SQLite with it, where counting
   * every folder's assets took 350 to 400 ms and 20 to 40 ms. Its Location options take 8 to 11 ms and 2 to 5 ms with
   * [[locationsHolding]], where the map's read took 220 to 250 ms and 150 to 180 ms.
   */
  def foldersHolding(folders: Seq[(String, Set[String])], counted: CountedAssets): Set[String]

  /** Of the Locations, those in which a search finds one of the `counted` assets, asked as [[foldersHolding]] asks */
  def locationsHolding(locationIds: Seq[String], counted: CountedAssets): Set[String]

  /** The plotted points in the box, aggregated into square cells of `cellDegrees` */
  def mapCells(query: SearchQuery, bbox: BoundingBox, cellDegrees: Double): List[MapCell]

  /** The Locations pinned in the box that hold at least one matching asset, with that count */
  def mapLocations(query: SearchQuery, bbox: BoundingBox): List[MapLocation]

  /** The box around every plotted point of the search, and their count */
  def mapBounds(query: SearchQuery): Option[MapBounds]

  /**
   * The ID and name of every candidate of each source asked for, keyed by source even when empty. People are the named, visible,
   * live ones; folders leave out the recycled ones and the root. A Triaged folder, a Triaged Location and a folder of an External
   * folder are candidates like any other, each saying that it is one. A Preset is a candidate if its field's type is searched,
   * and its name is then its `FieldValue.searched`. The Search document is no name source.
   */
  def searchNames(sources: Set[SearchSource]): Map[SearchSource, Seq[SearchName]]

  /**
   * The hits of each positive Search text group, by group index, at most one past `limit`. An asset is a hit once per source it
   * is in. Groups with no hit, and groups that are not positive, have no entry.
   */
  def probeText(text: ResolvedSearchText, limit: Int): Map[Int, Seq[String]]

  /**
   * Writes the Search documents of the assets, over those they have if any: the words of the file name, then those of the asset's
   * own values (`FieldValue.searched`) in the fields whose type is searched
   */
  def indexAssets(assetIds: Set[String]): Unit
