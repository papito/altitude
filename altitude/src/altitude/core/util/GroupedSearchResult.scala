package altitude.core.util

import java.time.LocalDate
import java.time.LocalDateTime

import altitude.core.models.Asset

enum SearchGroupKey:
  case Day(date: Option[LocalDate])
  case Location(id: Option[String], pathKey: Option[String], name: Option[String], categoryName: Option[String])
  case Sequence(id: Option[String], firstCapturedAt: Option[LocalDateTime])

  def cursorKey: Option[String] = this match
    case Day(date) => date.map(_.toString)
    case Location(_, pathKey, _, _) => pathKey
    case Sequence(_, firstCapturedAt) => firstCapturedAt.map(_.toString)

  def cursorGroupId: Option[String] = this match
    case Day(_) => None
    case Location(id, _, _, _) => id
    case Sequence(id, _) => id

  def continues(cursor: SearchCursor): Boolean = this match
    case Sequence(id, _) => id == cursor.groupId
    case _ => cursorKey == cursor.key && cursorGroupId == cursor.groupId

case class GroupedSearchRow(
    asset: Asset,
    group: SearchGroupKey,
    sortValue: SortValue,
    secondSortValue: SortValue,
    groupTotal: Int)

case class GroupedSearchPage(rows: List[GroupedSearchRow], total: Option[Int], hasMore: Boolean)

case class AssetGroup(key: SearchGroupKey, total: Int, assets: List[Asset])

case class GroupedSearchResult(
    groups: List[AssetGroup],
    total: Option[Int],
    grouping: SearchGrouping,
    sort: SearchSort,
    nextCursor: Option[SearchCursor],
    continuesGroup: Boolean,
    weaker: Option[WeakerMatches] = None,
    weakerTotal: Option[Int] = None):
  val assets: List[Asset] = groups.flatMap(_.assets)
  val isEmpty: Boolean = groups.isEmpty

object GroupedSearchResult:

  def groupsOf(rows: List[GroupedSearchRow]): List[AssetGroup] =
    List.unfold(rows) {
      case remaining @ (first :: _) =>
        val (run, rest) = remaining.span(_.group == first.group)
        Some((AssetGroup(key = first.group, total = first.groupTotal, assets = run.map(_.asset)), rest))
      case Nil => None
    }
