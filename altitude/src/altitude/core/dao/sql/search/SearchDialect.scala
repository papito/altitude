package altitude.core.dao.sql.search

import java.time.LocalDate
import scalasql.Sc
import scalasql.core.Expr
import scalasql.core.SqlStr
import scalasql.core.SqlStr.SqlStringSyntax
import scalasql.core.TypeMapper
import scalasql.dialects.Dialect
import scalasql.query.Select

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.dao.sql.Columns
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.SearchDocumentRow
import altitude.core.util.DescribeRanking
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SearchTerm
import altitude.core.util.SortDirection
import altitude.core.util.SortValue

case class RankedRows(rows: SqlStr, sources: Seq[SqlStr] = Nil)

trait SearchDialect:

  val dialect: Dialect

  val dayWrapper: (String, String)

  def day(asset: AssetRow[Expr], field: String): Expr[Option[LocalDate]] =
    val column = Columns.required(AssetRow, asset, field, dialect)
    Expr[Option[LocalDate]](implicit ctx => sql"${SqlStr.raw(dayWrapper._1)}$column${SqlStr.raw(dayWrapper._2)}")

  def dayOf(column: String): String = s"${dayWrapper._1}$column${dayWrapper._2}"

  def textMatch(document: SearchDocumentRow[Expr], term: SearchTerm): Expr[Boolean]

  def secondarySort(column: Expr[?], sort: SearchSort, grouping: SearchGrouping): Expr[?]

  def excludes(assetId: Expr[String], relation: String): Expr[Boolean]

  def standsForItself(primaryId: Expr[Option[String]], isFound: Expr[Boolean]): Expr[Boolean]

  def readsMatchesOnce(query: SearchQuery): Boolean

  def ranked(matching: Select[AssetRow[Expr], AssetRow[Sc]], ranking: DescribeRanking): RankedRows

  def isNullableTimestamp(field: String): Boolean = field == FieldConst.Asset.ORIGINAL_CREATED_AT

  def nullsFirst(direction: SortDirection): Boolean

  def sortValueMapper: TypeMapper[SortValue]

  def readsAs(field: String, value: SortValue): Boolean =
    val ofKind: SortValue => Boolean = field match
      case FieldConst.CREATED_AT | FieldConst.UPDATED_AT | FieldConst.Asset.ORIGINAL_CREATED_AT => readsTimestampAs(field, _)
      case FieldConst.Asset.FILENAME => _.isInstanceOf[SortValue.Text]
      case FieldConst.Asset.SIZE_BYTES | FieldConst.Asset.AREA_SIZE | Const.Search.SORT_RELEVANCE =>
        _.isInstanceOf[SortValue.Num]
      case Const.Search.SORT_SIMILARITY => _.isInstanceOf[SortValue.Real]
      case other => throw IllegalArgumentException(s"No search sorts by [$other]")
    value == SortValue.Null || ofKind(value)

  def pathKey(categorySort: Expr[?], locationSort: Expr[?]): Expr[String]

  protected def readsTimestampAs(field: String, value: SortValue): Boolean
