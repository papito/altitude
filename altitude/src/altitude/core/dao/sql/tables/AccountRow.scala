package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

case class AccountRow[T[_]](
    id: T[String],
    email: T[String],
    emailKey: T[String],
    username: T[String],
    usernameKey: T[String],
    name: T[String],
    accountType: T[String],
    passwordHash: T[String],
    isActive: T[Boolean],
    canCreateLibraries: T[Boolean],
    grantsNewLibraries: T[Boolean],
    newLibraryPermissions: T[Int],
    createdByAccountId: T[Option[String]],
    lastLoginAt: T[Option[OffsetDateTime]],
    lastActiveRepoId: T[Option[String]],
    shortcuts: T[String],
    createdAt: T[Option[OffsetDateTime]],
    updatedAt: T[Option[OffsetDateTime]])

object AccountRow extends Table[AccountRow]:
  override def tableName: String = "account"
