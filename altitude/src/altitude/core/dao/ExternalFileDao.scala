package altitude.core.dao

import java.time.LocalDateTime
import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileCounts
import altitude.core.models.ExternalFileState
import altitude.core.models.Picture
import altitude.core.models.UnreadableOriginals

object ExternalFileDao:
  case class Recoverable(checksum: String, fileName: String, picture: Picture):
    def assetId: String = picture.assetId

  case class RemovedFile(
      assetId: String,
      relPath: String,
      sizeBytes: Long,
      volume: Option[String],
      removedAt: LocalDateTime,
      checksum: String,
      contentSize: Long,
      fileName: String)

trait ExternalFileDao extends BaseDao[ExternalFile] with ScannedFileDao[ExternalFile]:
  def ofAsset(assetId: String): Option[ExternalFile]

  def asTheyWere(assetIds: Set[String]): Set[String]

  def unreadableOf(assetIds: Set[String]): UnreadableOriginals

  def hasOriginals(externalFolderId: String): Boolean

  def setIndexed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int

  def setState(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      state: ExternalFileState,
      checksum: Option[String]): Int

  def rereadFreed(externalFolderId: String): Int

  def setDuplicates(assetIds: Set[String]): Int

  def clockWasSetBack(externalFolderId: String, now: OffsetDateTime): Int

  def countsOf(externalFolderId: String): ExternalFileCounts

  def rereadFailed(externalFolderId: String): Int

  def pathsOf(externalFolderId: String): Set[String]

  def wentAway(externalFolderId: String, relPaths: Set[String], at: OffsetDateTime): Int

  def maybeSeen(externalFolderId: String, relPaths: Set[String], at: OffsetDateTime): Int

  def foundAgain(externalFolderId: String, back: Set[String], volumes: Map[String, Option[String]], at: OffsetDateTime): Int

  def lookAgain(externalFolderId: String): Int

  def setRead(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      isSamePicture: Boolean): Int

  def setRefreshed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int

  def refreshFailed(externalFolderId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, attempts: Int): Int

  def accept(ids: Set[String]): Int

  def hold(externalFolderId: String, upTo: OffsetDateTime): Int

  def relink(files: Seq[ExternalFile]): Unit

  def forget(ids: Set[String]): Int

  def keepPlaces(assetIds: Set[String]): Int

  def dropPlaces(assetIds: Set[String]): Int

  def placesOf(assetIds: Set[String]): Map[String, String]

  def setReturned(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      newChecksum: Option[String],
      assetId: String,
      at: OffsetDateTime): Int

  def hasRecoverable(externalFolderId: String): Boolean

  def recoverableRemembered(externalFolderId: String): Set[String]

  def recoverableOf(externalFolderId: String): List[ExternalFileDao.Recoverable]

  def removedBy(externalFolderId: String, at: LocalDateTime, among: Option[Set[String]]): List[ExternalFileDao.RemovedFile]

  def originalsAfter(externalFolderId: String, after: Option[String], limit: Int): List[ExternalFile]

  def removedAt(externalFolderId: String, among: Option[Set[String]]): Map[String, LocalDateTime]
