package altitude.core.dao.jdbc

import java.time.OffsetDateTime

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.ScannedDirectoryDao.Placed
import altitude.core.models.BaseModel

/** The statements every kind of scanned directory shares, written once over the table of each */
trait ScannedDirectoryDao[Model <: BaseModel] extends BaseDao[Model] with altitude.core.dao.ScannedDirectoryDao[Model]:
  private val C = FieldConst.ScannedDirectory
  private val NAME = "name"
  private val REPOSITORY_NAME = "repository_name"
  private val REMOVED_AT = "removed_at"
  private val IS_PURGED = "is_purged"

  /** The name of a directory of the table as SQL, `d` naming its row */
  protected def nameSql: String

  /**
   * When a directory of the table was removed, where it is one whose row is still there, and whether it was purged now since, as
   * SQL; its row is `d`. Only an External folder is either.
   */
  protected def removedAtSql: String = "NULL"
  protected def isPurgedSql: String = "FALSE"

  protected def repositoryId: String = RequestContext.getRepository.persistedId

  override def lock(id: String, toDelete: Boolean): Option[Model] =
    val lock = if toDelete then forUpdate else forNoKeyUpdate
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.ID} = ? AND ${FieldConst.REPO_ID} = ? $lock"
    manyBySqlQuery(sql, List(id, repositoryId)).headOption.map(makeModel)

  // Across Libraries: a directory may overlap none of certain others, in any Library
  override def everywhere(): List[Placed] =
    val sql = s"""
      SELECT d.${FieldConst.ID}, d.${C.PATH}, $nameSql AS $NAME, d.${FieldConst.REPO_ID}, r.name AS $REPOSITORY_NAME,
             $removedAtSql AS $REMOVED_AT, $isPurgedSql AS $IS_PURGED
        FROM $tableName d
        JOIN repository r ON r.${FieldConst.ID} = d.${FieldConst.REPO_ID}
       ORDER BY d.${C.PATH}, d.${FieldConst.ID}
    """

    manyBySqlQuery(sql).map {
      rec =>
        def text(field: String): String = rec(field).toString
        Placed(
          text(FieldConst.ID),
          text(C.PATH),
          text(NAME),
          text(FieldConst.REPO_ID),
          text(REPOSITORY_NAME),
          removedAt = getDateTimeField(rec.get(REMOVED_AT)),
          isPurged = getBooleanField(rec(IS_PURGED))
        )
    }

  override def setPaused(id: String, isPaused: Boolean, reason: Option[String]): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.IS_PAUSED} = ?, ${C.STATUS_REASON} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    updateByBySql(sql, List(nativeBool(isPaused), reason.orNull, id, repositoryId))

  override def pauseForOwner(id: String, accountId: String, reason: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.IS_PAUSED} = ?, ${C.STATUS_REASON} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${C.ACCOUNT_ID} = ?
         AND ${C.IS_PAUSED} = ?
    """

    updateByBySql(sql, List(nativeBool(true), reason, id, repositoryId, accountId, nativeBool(false)))

  override def setOwner(id: String, accountId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.ACCOUNT_ID} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    updateByBySql(sql, List(accountId, id, repositoryId))

  // The row decides, not the scan's earlier read of it, so a pause committed since keeps its reason, and a directory that an
  // edit moved to has none from the one before it
  override def setStatusReason(id: String, path: String, reason: Option[String]): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.STATUS_REASON} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${C.PATH} = ?
         AND ${C.IS_PAUSED} = ?
         AND ${C.STATUS_REASON} IS DISTINCT FROM ?
    """

    updateByBySql(sql, List(reason.orNull, id, repositoryId, path, nativeBool(false), reason.orNull))

  override def scanned(id: String, at: OffsetDateTime, statusReason: Option[String]): Int = scannedWith(id, at, statusReason)

  /** [[scanned]], with the other columns of the table that the scan writes, each with its value */
  protected def scannedWith(id: String, at: OffsetDateTime, statusReason: Option[String], own: (String, Any)*): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${(C.LAST_SCAN_AT :: C.STATUS_REASON :: own.map(_._1).toList).map(column => s"$column = ?").mkString(", ")}
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    updateByBySql(sql, List(nativeUtcTimestamp(at), statusReason.orNull) ::: own.map(_._2).toList ::: List(id, repositoryId))

  // Across Libraries, by the account, when it is deactivated or demoted. The rows are written in no order, as in `reassignOwner`:
  // only an account write takes more than one, and account writes take turns at the active Admins (**Lock order**). One that an
  // Admin paused has no reason, and keeps that: a reason would make the pause its owner's, which ends with the owner
  override def pauseOwnedBy(accountId: String, reason: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${C.IS_PAUSED} = ?, ${C.STATUS_REASON} = ?
       WHERE ${C.ACCOUNT_ID} = ?
         AND (${C.IS_PAUSED} = ? OR ${C.STATUS_REASON} IS NOT NULL)
    """

    updateByBySql(sql, List(nativeBool(true), reason, accountId, nativeBool(false)))

  // Across Libraries, by the account, when it is deleted
  override def reassignOwner(fromAccountId: String, toAccountId: String): Int =
    val sql = s"UPDATE $tableName SET ${C.ACCOUNT_ID} = ? WHERE ${C.ACCOUNT_ID} = ?"
    updateByBySql(sql, List(toAccountId, fromAccountId))
