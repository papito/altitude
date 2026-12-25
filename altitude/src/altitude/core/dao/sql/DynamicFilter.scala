package altitude.core.dao.sql

import scalasql.Table
import scalasql.core.Expr
import scalasql.dialects.Dialect

import altitude.core.util.Query

/**
 * A `Query`'s string-keyed parameters as one typed predicate. An `IN` of strings (the IDs of every caller) binds its set as one
 * parameter (`Columns.isInSet`), so a selection of any size runs on either engine; an `IN` of other values binds each one.
 */
object DynamicFilter:

  def apply(table: Table.Base, columns: Map[String, Expr[?]], query: Query, dialect: Dialect): Expr[Boolean] =
    import dialect.*

    val predicates = query.params.toList.map((name, value) => predicate(table, columns, name, value, dialect))

    // A literal true is dropped when the query is rendered, leaving no WHERE clause at all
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
