package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.NotFoundException
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFolder
import altitude.core.models.Removals

trait ExternalFolderDao extends BaseDao[ExternalFolder] with ScannedDirectoryDao[ExternalFolder]:
  def find(id: String): Option[ExternalFolder]

  override def getById(id: String): ExternalFolder

  def notFound(id: String): NotFoundException

  override def lock(id: String, toDelete: Boolean = false): Option[ExternalFolder]

  def lockRemoved(id: String): Option[ExternalFolder]

  def all(): List[ExternalFolder]

  def removed(): List[ExternalFolder]

  def findRemoved(id: String): Option[ExternalFolder]

  def cleared(latestEnded: LocalDateTime): List[String]

  def isCleared(id: String, latestEnded: LocalDateTime): Boolean

  def setRemoved(id: String, at: OffsetDateTime): Int

  def setPurged(id: String): Int

  def setRestored(id: String, accountId: String, isPaused: Boolean, statusReason: Option[String]): Int

  def update(externalFolder: ExternalFolder): Int

  def setPathProven(id: String, path: String): Int

  def scanned(id: String, at: OffsetDateTime, statusReason: Option[String], scanNote: Option[String]): Int

  def setHeld(id: String, upTo: Option[OffsetDateTime]): Int

  def settled(id: String, path: String): Int

  def closedDirectories(id: String): List[ClosedDirectory]

  def setClosedDirectories(id: String, directories: List[ClosedDirectory]): Unit

  def removalsSince(id: String, since: OffsetDateTime): Removals

  def addRemoval(id: String, removal: Removals, at: OffsetDateTime, forgottenBy: OffsetDateTime): Unit

  def takeFromRemoval(id: String, removedAt: LocalDateTime): Int
