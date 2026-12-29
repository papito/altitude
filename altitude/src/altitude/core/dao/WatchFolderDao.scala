package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.WatchFolder

trait WatchFolderDao extends BaseDao[WatchFolder] with ScannedDirectoryDao[WatchFolder]:
  def lockPaths(): Unit

  def freePaths(): Int

  def all(): List[WatchFolder]

  def targeting(folderIds: Set[String]): List[WatchFolder]

  def update(watchFolder: WatchFolder): Int
