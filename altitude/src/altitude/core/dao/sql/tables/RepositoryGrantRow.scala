package altitude.core.dao.sql.tables

import scalasql.Table

case class RepositoryGrantRow[T[_]](accountId: T[String], repositoryId: T[String], permissions: T[Int])

object RepositoryGrantRow extends Table[RepositoryGrantRow]:
  override def tableName: String = "repository_grant"
