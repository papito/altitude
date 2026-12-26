package altitude.core.util

import altitude.core.FieldConst

object Query:
  case class IN(values: Set[Any]):
    require(values.nonEmpty)

  def withIds(ids: Set[String]): Query = new Query().add(FieldConst.ID -> IN(ids.toSet[Any]))

enum SortDirection(val id: Int):
  case ASC extends SortDirection(0)
  case DESC extends SortDirection(1)

object SortDirection:
  def apply(id: Int): SortDirection = SortDirection.values
    .find(_.id == id)
    .getOrElse(
      throw IllegalArgumentException(s"Invalid SortDirection id: $id")
    )

class Query(val params: Map[String, Any] = Map()):
  def add(_params: (String, Any)*): Query = Query(params = params ++ _params)
