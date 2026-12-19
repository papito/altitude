package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.NotFoundException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFolder
import altitude.core.models.Removals

/** Scoped to the context repository, except what `ScannedDirectoryDao` says is not */
trait ExternalFolderDao extends BaseDao[ExternalFolder] with ScannedDirectoryDao[ExternalFolder]:
  /** The External folder, or none where there is none or it was removed, which nobody is to name any more */
  def find(id: String): Option[ExternalFolder]

  /** [[find]], or a `NotFoundException` */
  override def getById(id: String): ExternalFolder

  /** What tells that there is no such External folder */
  def notFound(id: String): NotFoundException

  /** None for one that was removed, but to delete it */
  override def lock(id: String, toDelete: Boolean = false): Option[ExternalFolder]

  /**
   * Locks one that was removed and whose row is still there as [[lock]] locks one that was not, `FOR NO KEY UPDATE` on
   * PostgreSQL, and answers it; none for any other. What a Restore writes, so whoever is to see it done or not begun waits here
   */
  def lockRemoved(id: String): Option[ExternalFolder]

  /** By path, which is unique in a Library; without those that were removed */
  def all(): List[ExternalFolder]

  /** Those that were removed and whose rows are still there, by path */
  def removed(): List[ExternalFolder]

  /**
   * The External folder that was removed and whose row is still there, none for any other: for Purge now and a Restore, the
   * writes that name one
   */
  def findRemoved(id: String): Option[ExternalFolder]

  /**
   * The IDs of those that were removed and whose rows are to go: their Recovery windows have ended, as they were removed by
   * `latestEnded` ([[altitude.core.models.RecoveryWindow.latestEnded]]), or an Admin purged them now, and they have no asset
   * left, one marked for purging included, and no Import in progress
   */
  def cleared(latestEnded: LocalDateTime): List[String]

  /**
   * Whether the one that was removed is still among those [[cleared]] names, for the delete of what is left of it to ask once it
   * holds the row: a Restore may have brought it back since it was listed
   */
  def isCleared(id: String, latestEnded: LocalDateTime): Boolean

  /** Marks one that is not removed as removed at `at`, from which its Recovery window is counted. How many rows changed */
  def setRemoved(id: String, at: OffsetDateTime): Int

  /** Marks one that was removed as purged now (`ExternalFolder.isPurged`), for good. How many rows changed */
  def setPurged(id: String): Int

  /**
   * Has one that was removed, and not purged now, be in the Library again, in one write of the row: its time of removal goes, and
   * it is owned by `accountId`, and paused or not, with the status reason, as the Restore decided. All else stays as it was. How
   * many rows changed.
   */
  def setRestored(id: String, accountId: String, isPaused: Boolean, statusReason: Option[String]): Int

  /**
   * Writes the path and the owner an Admin's edit gives it, and clears its status reason and the note of its last scan, for the
   * next one to find again; whether it is paused stays as the row has it. Another path than it had is not proven to be the right
   * one (`ExternalFolder.isPathUnproven`), and the same one is as it was. How many rows changed.
   */
  def update(externalFolder: ExternalFolder): Int

  /** The path is the right one, only while it is still this one; how many rows changed */
  def setPathProven(id: String, path: String): Int

  /**
   * [[scanned]], with what the scan, which walked the directory, went past in it (`scanNote`): none for nothing. How many rows
   * changed.
   */
  def scanned(id: String, at: OffsetDateTime, statusReason: Option[String], scanNote: Option[String]): Int

  /** Puts it on a Removal hold of what was gone by `upTo`, or with none takes it off; written only where it differs */
  def setHeld(id: String, upTo: Option[OffsetDateTime]): Int

  /**
   * Takes it off its Removal hold and has the path proven where it is still `path` ([[setPathProven]]), in one write of the row:
   * nothing is left to decide on. How many rows changed.
   */
  def settled(id: String, path: String): Int

  /** The directories below its own that its last scan could not look into whole */
  def closedDirectories(id: String): List[ClosedDirectory]

  /** Remembers those that a scan could not look into, in the place of the ones it had */
  def setClosedDirectories(id: String, directories: List[ClosedDirectory]): Unit

  /** What its scans removed unasked since then, all of it together */
  def removalsSince(id: String, since: OffsetDateTime): Removals

  /** Records what a scan has removed unasked at `at`, and forgets what was removed by `forgottenBy` */
  def addRemoval(id: String, removal: Removals, at: OffsetDateTime, forgottenBy: OffsetDateTime): Unit
