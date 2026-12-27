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
  def search(query: SearchQuery): SearchPage

  def searchGrouped(query: SearchQuery): GroupedSearchPage

  def describe(query: SearchQuery, ranking: DescribeRanking): SearchPage

  def rankingFor(query: SearchQuery, ranking: DescribeRanking): DescribeRanking

  def count(query: SearchQuery): Int

  def countExternal(query: SearchQuery): Int

  def countHidden(query: SearchQuery, among: Option[SearchQuery] = None, externalOnly: Boolean = false): Int

  def cappedCount(query: SearchQuery): Int

  def triageSummary(query: SearchQuery): TriageSummary

  def triageTodos(query: SearchQuery, assetIds: Set[String]): Map[String, List[TriageSubset]]

  def matchingIds(query: SearchQuery): Set[String]

  def foreachInMask(query: SearchQuery)(f: (String, Option[String]) => Unit): Unit

  def countByFolder(counted: CountedAssets): Map[String, Int]

  def foldersHolding(folders: Seq[(String, Set[String])], counted: CountedAssets): Set[String]

  def locationsHolding(locationIds: Seq[String], counted: CountedAssets): Set[String]

  def mapCells(query: SearchQuery, bbox: BoundingBox, cellDegrees: Double): List[MapCell]

  def mapLocations(query: SearchQuery, bbox: BoundingBox): List[MapLocation]

  def mapBounds(query: SearchQuery): Option[MapBounds]

  def searchNames(sources: Set[SearchSource]): Map[SearchSource, Seq[SearchName]]

  def probeText(text: ResolvedSearchText, limit: Int): Map[Int, Seq[String]]

  def indexAssets(assetIds: Set[String]): Unit
