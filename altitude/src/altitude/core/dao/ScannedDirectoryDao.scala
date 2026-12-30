package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.models.ExternalDeletion
import altitude.core.models.RecoveryWindow

object ScannedDirectoryDao:
  case class Placed(
      id: String,
      path: String,
      name: String,
      repositoryId: String,
      repositoryName: String,
      isLibraryDeleted: Boolean,
      removedAt: Option[LocalDateTime] = None,
      isPurged: Boolean = false):
    def isRemoved: Boolean = removedAt.isDefined

    def restorableUntil(window: RecoveryWindow, now: LocalDateTime): Option[LocalDateTime] =
      removedAt.map(at => ExternalDeletion(window.endOf(at), isPurged)).filter(_.isOpen(now)).map(_.until)

trait ScannedDirectoryDao[Directory] extends AdminOwnedDao:
  def lock(id: String, toDelete: Boolean = false): Option[Directory]

  def everywhere(): List[ScannedDirectoryDao.Placed]

  def setPaused(id: String, isPaused: Boolean, reason: Option[String]): Int

  def setStatusReason(id: String, path: String, reason: Option[String]): Int

  def scanned(id: String, at: OffsetDateTime, statusReason: Option[String]): Int
