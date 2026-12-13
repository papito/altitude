package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.WatchFolder

/** Scoped to the context repository, except what `ScannedDirectoryDao` says is not */
trait WatchFolderDao extends BaseDao[WatchFolder] with ScannedDirectoryDao[WatchFolder]:
  /**
   * Makes the transactions that add a Watch folder or an External folder, or change the path of one, take turns, so no two
   * overlapping paths pass the check at once (`BaseDao.advisoryLock`)
   */
  def lockPaths(): Unit

  /** By name, in the natural order the Libraries are listed in (`SortKey`), then by ID */
  def all(): List[WatchFolder]

  /** Those whose destination is one of the folders, in the order of [[all]] */
  def targeting(folderIds: Set[String]): List[WatchFolder]

  /**
   * Writes what an Admin edits and its owner, and clears its status reason, for the next scan to find again; whether it is paused
   * stays as the row has it. How many rows changed.
   */
  def update(watchFolder: WatchFolder): Int
