package altitude.core.dao.sql

import java.sql.JDBCType
import java.sql.PreparedStatement
import java.sql.ResultSet
import scalasql.Table
import scalasql.core.Expr
import scalasql.core.SqlStr
import scalasql.core.SqlStr.SqlStringSyntax
import scalasql.core.TypeMapper
import scalasql.dialects.Dialect
import scalasql.dialects.PostgresDialect
import scalasql.dialects.SqliteDialect

object Columns:

  def byName(table: Table.Base, exprs: Seq[Expr[?]]): Map[String, Expr[?]] =
    Table.labels(table).map(Db.config.columnNameMapper).zip(exprs).toMap

  def of[V[_[_]]](table: Table[V], row: V[Expr], dialect: Dialect): Map[String, Expr[?]] =
    byName(table, table.containerQr(using dialect).walkExprs(row))

  def required(columns: Map[String, Expr[?]], table: Table.Base, name: String): Expr[?] =
    columns.getOrElse(name, throw IllegalArgumentException(s"No column [$name] on table [${Table.name(table)}]"))

  def required[V[_[_]]](table: Table[V], row: V[Expr], name: String, dialect: Dialect): Expr[?] =
    required(of(table, row, dialect), table, name)

  def literal(value: Any, dialect: Dialect): SqlStr =
    import dialect.*

    value match
      case v: String => sql"$v"
      case v: Boolean => sql"$v"
      case v: Int => sql"$v"
      case v: Long => sql"$v"
      case v: Short => sql"$v"
      case v: Byte => sql"$v"
      case v: Double => sql"$v"
      case v: Float => sql"$v"
      case Some(v) => literal(v, dialect)
      case None => sql"NULL"
      case _ => throw IllegalArgumentException(s"This type of parameter is not supported: $value")

  def equalTo(column: Expr[?], value: Any, dialect: Dialect): Expr[Boolean] =
    Expr[Boolean](implicit ctx => sql"$column = ${literal(value, dialect)}")

  def isIn(column: Expr[?], values: Iterable[Any], dialect: Dialect): Expr[Boolean] =
    val bound = SqlStr.join(values.toList.map(literal(_, dialect)), SqlStr.commaSep)
    Expr[Boolean](implicit ctx => sql"$column IN ($bound)")

  // One parameter for the whole set: with one for each value, a large selection exceeds the engines' parameter limits
  def isInSet(column: Expr[?], values: Set[String], dialect: Dialect): Expr[Boolean] =
    import dialect.*

    dialect match
      case _: PostgresDialect =>
        given TypeMapper[Set[String]] = varcharArrayMapper
        Expr[Boolean](implicit ctx => sql"$column = ANY($values)")
      case _: SqliteDialect =>
        val json = ujson.write(values)
        Expr[Boolean](implicit ctx => sql"$column IN (SELECT value FROM json_each($json))")
      case other => throw IllegalArgumentException(s"No string set binding for dialect $other")

  private val varcharArrayMapper: TypeMapper[Set[String]] = new TypeMapper[Set[String]]:
    def jdbcType: JDBCType = JDBCType.ARRAY

    def get(r: ResultSet, idx: Int): Set[String] = throw UnsupportedOperationException("A set of strings is only ever bound")

    def put(r: PreparedStatement, idx: Int, v: Set[String]): Unit =
      // With a `text[]` PostgreSQL casts the CHAR(36) column instead of the array, and cannot use the column's index
      r.setArray(idx, r.getConnection.createArrayOf("varchar", v.toArray[AnyRef]))
