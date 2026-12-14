package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileState

/** The External folders' memory of the files of their directories, in the context repository */
trait ExternalFileDao extends BaseDao[ExternalFile] with ScannedFileDao[ExternalFile]:
  /** The file that is the asset's original, if any is */
  def ofAsset(assetId: String): Option[ExternalFile]

  /** Whether any file of the External folder is an asset's original */
  def hasOriginals(externalFolderId: String): Boolean

  /**
   * Makes the file the original of the asset, whose content its `checksum` then is. Only while it is remembered with that size
   * and modified time and is no asset's original: one a scan found changed since it was read, or forgot, stays as it is. How many
   * rows changed.
   */
  def setIndexed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int

  /**
   * Records what a file that was read and became no asset's original came to, with its checksum when the read got that far, and
   * no attempt counted. Only while it is remembered with that size and modified time, as [[setIndexed]]. How many rows changed.
   */
  def setState(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      state: ExternalFileState,
      checksum: Option[String]): Int

  /** Makes each duplicate one to read again whose content no asset out of the Trash has any more; how many rows changed */
  def rereadFreed(externalFolderId: String): Int

  /** The paths of the whole memory of the External folder */
  def pathsOf(externalFolderId: String): Set[String]

  /** Forgets the files at the paths but for those that are an asset's original, in one statement; how many rows it deleted */
  def forget(externalFolderId: String, relPaths: Seq[String]): Int
