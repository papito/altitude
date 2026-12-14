package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.WatchFileState
import altitude.core.models.WatchFolderFile

/** The Watch folders' memory of the files of their directories, in the context repository */
trait WatchFolderFileDao extends BaseDao[WatchFolderFile] with ScannedFileDao[WatchFolderFile]:
  /** Stamps the files a scan found unchanged as seen at `seenAt`, in one statement however many; how many rows changed */
  def seenAgain(watchFolderId: String, relPaths: Seq[String], seenAt: OffsetDateTime): Int

  /** Only while the file is remembered with that size and modified time: one changed since keeps its state. How many rows changed. */
  def setState(watchFolderId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, state: WatchFileState): Int

  /** Makes every file in one of the states one to read again, never tried; how many rows changed */
  def reread(watchFolderId: String, states: Set[WatchFileState]): Int

  /** Returns how many rows it deleted */
  def forgetAll(watchFolderId: String): Int

  /** Returns how many rows it deleted */
  def forgetLastSeenBefore(watchFolderId: String, before: OffsetDateTime): Int
