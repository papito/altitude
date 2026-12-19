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
  /** A Recoverable asset as a file that comes back is told by: the content it was made from, its file name and its picture */
  case class Recoverable(checksum: String, fileName: String, picture: Picture):
    def assetId: String = picture.assetId

  /**
   * Where the file of a Recoverable asset was, as its removal kept it (`recoverable_asset`): its path, size and volume. With when
   * the asset was removed, which its Recovery window is counted from, and what a file that comes back is told by: the content the
   * asset was made from, `contentSize` bytes long, and its file name.
   */
  case class RemovedFile(
      assetId: String,
      relPath: String,
      sizeBytes: Long,
      volume: Option[String],
      removedAt: LocalDateTime,
      checksum: String,
      contentSize: Long,
      fileName: String)

/** The External folders' memory of the files of their directories, in the context repository */
trait ExternalFileDao extends BaseDao[ExternalFile] with ScannedFileDao[ExternalFile]:
  /** The file that is the asset's original, if any is */
  def ofAsset(assetId: String): Option[ExternalFile]

  /** Those of the assets whose originals are there as the assets were made from them, as far as the scans know */
  def asTheyWere(assetIds: Set[String]): Set[String]

  /** Which originals of those of the assets that are External ones cannot be read, as far as the scans know */
  def unreadableOf(assetIds: Set[String]): UnreadableOriginals

  /**
   * Whether any file of the External folder is an asset's original, or any asset of it is a Recoverable asset, whose file it had:
   * what tells a directory that was emptied, as the one that a volume is mounted on is while the volume is away, from an empty
   * one
   */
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

  /**
   * Has the files of the assets be no asset's originals any more, but duplicates of the contents that those were made from, as
   * the assets stay Recoverable assets while another asset has that content: each is read again once none has ([[rereadFreed]]),
   * and its asset may then come back with it. Where it was found and since when stays. One statement; how many rows changed.
   */
  def setDuplicates(assetIds: Set[String]): Int

  /**
   * Has all that the scans stamped later than `now` be of `now`, as the clock was set back since. What came in an order is then
   * of one moment, which no judgment takes for evidence that a file is gone. How many rows changed
   */
  def clockWasSetBack(externalFolderId: String, now: OffsetDateTime): Int

  /** How many files the External folder remembers in each state */
  def countsOf(externalFolderId: String): ExternalFileCounts

  /**
   * Has the files that failed read again, as never tried: those that no import takes or that could not be read, and the originals
   * that changed and could not be read since, which stay their assets'. How many rows changed.
   */
  def rereadFailed(externalFolderId: String): Int

  /** The paths of the whole memory of the External folder */
  def pathsOf(externalFolderId: String): Set[String]

  /** The files at the paths are gone, as a scan first finds at `at`; one that was gone already keeps the time it has */
  def wentAway(externalFolderId: String, relPaths: Set[String], at: OffsetDateTime): Int

  /**
   * A scan has found at `at` that each of the files at the paths, which are gone, may have been there until then: another file
   * changed or went which may have been it, a directory that may have had it was opened, or the scans had a gap before that one
   * ([[ExternalFile.missedSince]]). How many rows changed
   */
  def maybeSeen(externalFolderId: String, relPaths: Set[String], at: OffsetDateTime): Int

  /**
   * Files a scan found as they are remembered, at `at`, each written once. Those at the paths of `back` are there again, as they
   * were, and found so from `at` on: meanwhile another volume may have been at their place, so they say nothing of the files that
   * were found there then. An original that a Removal hold held is an asset's as before. Each of `volumes` is on the volume given
   * ([[ExternalFile.volume]]) now. How many rows changed.
   */
  def foundAgain(externalFolderId: String, back: Set[String], volumes: Map[String, Option[String]], at: OffsetDateTime): Int

  /** No file counts as gone any more, as they were looked for in another directory, but for those that a Removal hold holds */
  def lookAgain(externalFolderId: String): Int

  /**
   * Records the checksum of a file that has been read, only while it is remembered with that size and modified time, as
   * [[setIndexed]]. An original that changed is one that has not if it has the content its asset was made from, but where a
   * refresh of the asset was cut off as it wrote. Otherwise it keeps that checksum beside the new one, with whether the new
   * content is the same picture (`isSamePicture`, which says nothing for any other file). How many rows changed.
   */
  def setRead(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      isSamePicture: Boolean): Int

  /**
   * Marks the asset's original, which changed and has this `checksum` now, as one whose refresh begins to write at `at`, only
   * while all of that is as it is remembered. What [[setRefreshed]] clears. How many rows changed.
   */
  def refreshBegins(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String,
      at: OffsetDateTime): Int

  /**
   * Has the asset's original, which changed, be of the content it has now, whose `checksum` that is, as its asset has been made
   * from it; on the conditions of [[refreshBegins]]. How many rows changed.
   */
  def setRefreshed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int

  /**
   * Counts so many attempts more at an asset's original that changed and could not be read again, only while it is remembered
   * with that size and modified time. It stays one that changed ([[ExternalFile.isGivenUp]]). How many rows changed.
   */
  def refreshFailed(externalFolderId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, attempts: Int): Int

  /**
   * Has the originals, which changed and were read, taken as they are with what they have now ([[ExternalFile.isTold]]); how many
   * rows changed
   */
  def accept(ids: Set[String]): Int

  /** Has the originals that are gone and were by `upTo` held by a Removal hold */
  def hold(externalFolderId: String, upTo: OffsetDateTime): Int

  /** Writes what the files are the originals of: each as `files` has it, its size and modified time included, but for its path */
  def relink(files: Seq[ExternalFile]): Unit

  /** Forgets the files, each whether or not it is an asset's original, in one statement; how many rows it deleted */
  def forget(ids: Set[String]): Int

  /**
   * Keeps where the originals of the assets are, as the assets are about to be Recoverable assets and their files to be
   * forgotten: one `recoverable_asset` row for each, with its External folder, path, size and volume as remembered, in one
   * statement. How many it kept.
   */
  def keepPlaces(assetIds: Set[String]): Int

  /**
   * Forgets where the originals of the assets were, as they are no Recoverable assets any more ([[keepPlaces]]): come back, or at
   * the end of their windows. One statement; how many it forgot.
   */
  def dropPlaces(assetIds: Set[String]): Int

  /** Where the originals of those of the assets that are Recoverable assets were ([[keepPlaces]]): each path, by its asset's ID */
  def placesOf(assetIds: Set[String]): Map[String, String]

  /**
   * Makes the file the original of a Recoverable asset that has come back with it, made from the content of `checksum`: as one
   * that has that content, or, with the `newChecksum` that it has instead, as one that changed at `at` to the same picture. Only
   * while it is remembered with that size and modified time and is no asset's original, as [[setIndexed]]. How many rows changed.
   */
  def setReturned(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      newChecksum: Option[String],
      assetId: String,
      at: OffsetDateTime): Int

  /** Whether any asset of the External folder is a Recoverable asset, by its row of where its file was alone */
  def hasRecoverable(externalFolderId: String): Boolean

  /**
   * The IDs of the Recoverable assets of the External folder whose files it still remembers as their originals: those that its
   * deletion took, which forgets no file, as every other removal forgets the files of the assets it removes
   */
  def recoverableRemembered(externalFolderId: String): Set[String]

  /** The Recoverable assets of the External folder, with nothing of them but what tells a file that comes back as one's own */
  def recoverableOf(externalFolderId: String): List[ExternalFileDao.Recoverable]

  /**
   * The Recoverable assets of the External folder that were removed by `at`, all of them or those `among` the IDs, each with
   * where its file was
   */
  def removedBy(externalFolderId: String, at: LocalDateTime, among: Option[Set[String]]): List[ExternalFileDao.RemovedFile]

  /**
   * The first `limit` of the files that the External folder remembers as the originals of assets, by their paths in byte order,
   * those after `after` alone where it is given: read from there by the order of the index of the paths, so a page costs its own
   * files
   */
  def originalsAfter(externalFolderId: String, after: Option[String], limit: Int): List[ExternalFile]

  /**
   * The Recoverable assets of the External folder, all of them or those `among` the IDs, each by its ID with when it was removed,
   * from which its Recovery window is counted
   */
  def removedAt(externalFolderId: String, among: Option[Set[String]]): Map[String, LocalDateTime]
