package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Folder

trait FolderDao extends BaseDao[Folder]:
  def getAncestors(folderId: String): List[Folder]
  def getPath(folderId: String): List[Folder]

  def getPaths(folderIds: Set[String]): Map[String, List[Folder]]
  def getChildrenRecursive(parentId: String): List[Folder]

  def getChild(parentId: String, nameKey: String): Option[Folder]

  def lockName(parentId: String, nameKey: String): Unit

  def lockTree(): Unit

  def clearTriaged(folderIds: Set[String]): Set[String]

  def setTriaged(folderIds: Set[String]): Set[String]

  def clearAllTriaged(): Int

  def recycleEmptied(externalFolderId: String): Int

  def restoreExternal(externalFolderId: String): Int

  def isUnused(folderId: String): Boolean

  def getSpent(): Set[String]
