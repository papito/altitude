package altitude.core.util

import altitude.core.FieldConst

object Query:
  /** A parameter that matches any of the values, where a plain value matches only itself */
  case class IN(values: Set[Any]):
    require(values.nonEmpty)

  /** Matches the rows of these IDs, at least one of which must be given */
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

/**
 * The parameters of a generic read or write: what the rows match, never their order or a page of them (a search's order and pages
 * are `SearchQuery`'s)
 *
 * Never a `None`: it renders `= NULL`, which matches no row, so a read finds nothing and an update or a delete changes nothing,
 * with no error. In the data of an update the same `None` is right, and writes NULL.
 */
class Query(val params: Map[String, Any] = Map()):
  def add(_params: (String, Any)*): Query = Query(params = params ++ _params)
