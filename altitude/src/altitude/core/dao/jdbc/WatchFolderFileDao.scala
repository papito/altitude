package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.OffsetDateTime
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.dao.sql.tables.WatchFolderFileRow
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolderFile

abstract class WatchFolderFileDao(override val config: Config)
  extends BaseDao[WatchFolderFile]
  with ScannedFileDao[WatchFolderFile]
  with altitude.core.dao.WatchFolderFileDao:

  final override val tableName = "watch_folder_file"

  final override type Row[T[_]] = WatchFolderFileRow[T]
  final override protected def table: Table[Row] = WatchFolderFileRow

  private val F = FieldConst.WatchFolderFile
  private val SEEN = WatchFileState.Seen.dbValue

  override protected def directoryColumn: String = F.WATCH_FOLDER_ID
  override protected def seenColumn: String = F.LAST_SEEN_AT
  // A changed file is a new one
  override protected def changedFile: String = s"${F.STATE} = '$SEEN'"
  override protected def retryState: String = WatchFileState.Retry.dbValue
  override protected def parkedState: String = WatchFileState.Parked.dbValue

  override protected def toModel(row: WatchFolderFileRow[Sc]): WatchFolderFile =
    WatchFolderFile(
      id = Option(row.id),
      watchFolderId = row.watchFolderId,
      relPath = row.relPath,
      sizeBytes = row.sizeBytes,
      modifiedAt = row.modifiedAt,
      state = WatchFileState.fromDbValue(row.state),
      attempts = row.attempts,
      lastSeenAt = Some(toLocalDateTime(row.lastSeenAt)),
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): WatchFolderFile =
    WatchFolderFile(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      watchFolderId = rec(F.WATCH_FOLDER_ID).asInstanceOf[String],
      relPath = rec(F.REL_PATH).asInstanceOf[String],
      sizeBytes = getLongField(rec(F.SIZE_BYTES)).get,
      modifiedAt = getLongField(rec(F.MODIFIED_AT)).get,
      state = WatchFileState.fromDbValue(rec(F.STATE).asInstanceOf[String]),
      attempts = getIntField(rec(F.ATTEMPTS)),
      lastSeenAt = getDateTimeField(rec.get(F.LAST_SEEN_AT)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  // The paths bound as one set parameter, as a set of IDs is (`inIdSet`), however many a scan finds unchanged
  override def seenAgain(watchFolderId: String, relPaths: Seq[String], seenAt: OffsetDateTime): Int =
    if relPaths.isEmpty then return 0

    val sql = s"""
      UPDATE $tableName
         SET ${F.LAST_SEEN_AT} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.WATCH_FOLDER_ID} = ?
         AND ${F.REL_PATH} $inIdSet
    """

    updateByBySql(sql, List(nativeUtcTimestamp(seenAt), repositoryId, watchFolderId, idSet(relPaths.toSet)))

  override def setState(watchFolderId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, state: WatchFileState): Int =
    val sql = s"UPDATE $tableName SET ${F.STATE} = ? $asIs"
    updateByBySql(sql, state.dbValue :: valuesOfAsIs(watchFolderId, relPath, sizeBytes, modifiedAt))

  override def reread(watchFolderId: String, states: Set[WatchFileState]): Int =
    if states.isEmpty then return 0

    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.WATCH_FOLDER_ID} = ?
         AND ${F.STATE} IN (${states.toList.map(_ => "?").mkString(", ")})
    """

    updateByBySql(sql, List(SEEN, repositoryId, watchFolderId) ++ states.toList.map(_.dbValue))

  override def forgetAll(watchFolderId: String): Int =
    val sql = s"DELETE FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${F.WATCH_FOLDER_ID} = ?"
    updateByBySql(sql, List(repositoryId, watchFolderId))

  override def forgetLastSeenBefore(watchFolderId: String, before: OffsetDateTime): Int =
    val sql = s"""
      DELETE FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.WATCH_FOLDER_ID} = ?
         AND ${F.LAST_SEEN_AT} < ?
    """

    updateByBySql(sql, List(repositoryId, watchFolderId, nativeUtcTimestamp(before)))
