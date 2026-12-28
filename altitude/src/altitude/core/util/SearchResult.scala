package altitude.core.util

import java.time.LocalDate

import altitude.core.models.Asset

case class SearchRow(asset: Asset, day: Option[LocalDate], sortValue: SortValue, secondSortValue: SortValue)

case class WeakerMatches(index: Int, count: Int)

case class SearchPage(
    rows: List[SearchRow],
    total: Option[Int],
    hasMore: Boolean,
    weaker: Option[WeakerMatches] = None,
    weakerTotal: Option[Int] = None)

case class SearchResult(
    records: List[Asset],
    total: Option[Int],
    nextCursor: Option[SearchCursor],
    rpp: Int,
    sort: List[SearchSort],
    weaker: Option[WeakerMatches] = None,
    weakerTotal: Option[Int] = None):
  val nonEmpty: Boolean = records.nonEmpty
  val isEmpty: Boolean = records.isEmpty
