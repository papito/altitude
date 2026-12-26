package altitude.core.dao.sql

import scalasql.Column
import scalasql.Table
import scalasql.core.Expr
import scalasql.dialects.Dialect

object DynamicAssignments:

  def one(table: Table.Base, columns: Map[String, Expr[?]], name: String, value: Any, dialect: Dialect): Column.Assignment[?] =
    val column = Columns.required(columns, table, name)

    Column.Assignment(
      column.asInstanceOf[Column[Any]],
      Expr[Any](_ => Columns.literal(value, dialect))
    )
