package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ExternalFolder

/** Scoped to the context repository, except what `ScannedDirectoryDao` says is not */
trait ExternalFolderDao extends BaseDao[ExternalFolder] with ScannedDirectoryDao[ExternalFolder]:
  /** By path, which is unique in a Library */
  def all(): List[ExternalFolder]

  /**
   * Writes the path and the owner an Admin's edit gives it, and clears its status reason and the note of its last scan, for the
   * next one to find again; whether it is paused stays as the row has it. How many rows changed.
   */
  def update(externalFolder: ExternalFolder): Int

  /**
   * What a scan that walked the directory went past in it, none for nothing; written only where it differs. How many rows
   * changed.
   */
  def setScanNote(id: String, note: Option[String]): Int
