package altitude.core.dao.sql.tables

import scalasql.Table

case class SearchDocumentRow[T[_]](repositoryId: T[String], assetId: T[String], body: T[String])

object SearchDocumentRow extends Table[SearchDocumentRow]:
  override def tableName: String = "search_document"
