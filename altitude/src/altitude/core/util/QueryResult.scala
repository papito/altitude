package altitude.core.util

import altitude.core.models.BaseModel

case class QueryResult[Model <: BaseModel](records: List[Model], total: Int):
  val nonEmpty: Boolean = records.nonEmpty
  val isEmpty: Boolean = records.isEmpty

object QueryResult:
  def apply[Model <: BaseModel](records: List[Model]): QueryResult[Model] = QueryResult(records, records.length)
