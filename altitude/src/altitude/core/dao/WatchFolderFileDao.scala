package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolderFile

trait WatchFolderFileDao extends BaseDao[WatchFolderFile] with ScannedFileDao[WatchFolderFile]:
  def seenAgain(watchFolderId: String, relPaths: Seq[String], seenAt: OffsetDateTime): Int

  def setState(watchFolderId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, state: WatchFileState): Int

  def reread(watchFolderId: String, states: Set[WatchFileState]): Int

  def forgetAll(watchFolderId: String): Int

  def forgetLastSeenBefore(watchFolderId: String, before: OffsetDateTime): Int
