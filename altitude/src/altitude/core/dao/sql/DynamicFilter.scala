package altitude.core.dao.sql

import scalasql.Table
import scalasql.core.Expr
import scalasql.dialects.Dialect

import altitude.core.util.Query

object DynamicFilter:

  def apply(table: Table.Base, columns: Map[String, Expr[?]], query: Query, dialect: Dialect): Expr[Boolean] =
    import dialect.*

    val predicates = query.params.toList.map((name, value) => predicate(table, columns, name, value, dialect))

    if predicates.isEmpty then dialect.from(true) else predicates.reduce(_ && _)

  private def predicate(
      table: Table.Base,
      columns: Map[String, Expr[?]],
      name: String,
      value: Any,
      dialect: Dialect): Expr[Boolean] =
    val column = Columns.required(columns, table, name)

    value match
      case Query.IN(values) if values.size == 1 => Columns.equalTo(column, values.head, dialect)
      case Query.IN(values) if values.forall(_.isInstanceOf[String]) =>
        Columns.isInSet(column, values.map(_.asInstanceOf[String]), dialect)
      case Query.IN(values) => Columns.isIn(column, values, dialect)
      case other => Columns.equalTo(column, other, dialect)
