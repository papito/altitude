package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Folder

trait FolderDao extends BaseDao[Folder]:
  def getAncestors(folderId: String): List[Folder]
  def getPath(folderId: String): List[Folder]

  /** Each folder's [[getPath]] by its ID, in one statement; no entry for an ID that names no folder of the repository */
  def getPaths(folderIds: Set[String]): Map[String, List[Folder]]
  def getChildrenRecursive(parentId: String): List[Folder]

  /** The folder under `parentId` whose name has the key, live or recycled; never the root, which is its own parent */
  def getChild(parentId: String, nameKey: String): Option[Folder]

  /**
   * Makes the transactions that put a folder of the name key under `parentId` take turns, so the second finds the folder the
   * first put there instead of failing on `folder_02` (`BaseDao.advisoryLock`)
   */
  def lockName(parentId: String, nameKey: String): Unit

  /**
   * Makes an import sorting a file into the folder tree, a folder delete and a sweep of spent folders take turns, among the
   * others `FolderService.lockTree` names (`BaseDao.advisoryLock`). Row locks do not: a delete only marks its folders, which
   * nothing waits for, and could read the tree before the import commits to it.
   */
  def lockTree(): Unit

  /**
   * Clears the triaged flag of the folders and of every folder above them, writing only those that still carry it, and returns
   * the IDs of those
   */
  def clearTriaged(folderIds: Set[String]): Set[String]

  /**
   * Sets the triaged flag of those of the folders that may carry it again, and returns their IDs. A folder may not if it holds a
   * sorted asset, if a Watch folder or an Import in progress sorts into it, or if a folder below it stays without the flag. What
   * is in the Trash counts, but for the assets marked for purging.
   */
  def setTriaged(folderIds: Set[String]): Set[String]

  /** Clears the triaged flag of every folder that carries it, those in the Trash too; how many it wrote */
  def clearAllTriaged(): Int

  /**
   * Puts the live folders of an External folder in the Trash that have no live asset, in them or below them, but for its top
   * folder; how many it wrote
   */
  def recycleEmptied(externalFolderId: String): Int

  /**
   * Brings the folders of an External folder out of the Trash that hold a live asset of it, with every folder above each, but for
   * its top folder: [[recycleEmptied]] the other way round, as the External folder is restored with its assets. How many it wrote
   */
  def restoreExternal(externalFolderId: String): Int

  /**
   * Whether the folder is there and nothing uses it: no live asset and no live folder is in it, and no Watch folder and no Import
   * in progress sorts into it
   */
  def isUnused(folderId: String): Boolean

  /**
   * The IDs of the context repository's spent folders: the recycled ones that no asset (one marked for purging included), Watch
   * folder, Import in progress or External folder (of which it is the top folder) refers to, and no folder below them that is not
   * spent itself; never the root. So they can be deleted at once, a tree whole. Each foreign key to a folder is asked here, so
   * that deleting one fails on none (`FolderServiceTests` reads them from the database's catalog). The closed Imports into a
   * spent folder let go of it first (`ImportDao.releaseDestinations`).
   */
  def getSpent(): Set[String]
