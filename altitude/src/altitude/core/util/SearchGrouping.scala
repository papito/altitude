package altitude.core.util

import altitude.core.FieldConst

enum GroupBy(val apiValue: String, val dateField: Option[String]):
  case DateTaken extends GroupBy("dateTaken", Some(FieldConst.Asset.ORIGINAL_CREATED_AT))
  case Location extends GroupBy("location", None)
  case Sequence extends GroupBy("sequence", None)

object GroupBy:
  def fromApiValue(value: String): Option[GroupBy] = GroupBy.values.find(_.apiValue == value)

case class SearchGrouping(by: GroupBy, direction: SortDirection = SortDirection.DESC)
