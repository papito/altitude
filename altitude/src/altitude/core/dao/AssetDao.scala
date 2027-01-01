package altitude.core.dao

import scala.collection.mutable

import altitude.core.FieldConst
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.AssetWork
import altitude.core.models.CaptureDateSource
import altitude.core.models.DatesToShift
import altitude.core.models.Histogram
import altitude.core.models.LibraryChange.DateTaken
import altitude.core.models.QueuedSequence
import altitude.core.models.SequenceMembers
import altitude.core.util.Query
import altitude.core.util.QueryResult

object AssetDao:
  val LIVE_CHECKSUM_INDEX: BaseDao.UniqueIndex = BaseDao.UniqueIndex("asset_01", "asset.repository_id, asset.checksum")

  val HAS_KNOWN_TIME: String =
    val withoutTime = CaptureDateSource.values.filterNot(_.hasTime).map(source => s"'${source.dbValue}'").mkString(", ")
    s"COALESCE(${FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE}, '') NOT IN ($withoutTime)"

  case class ContentHolder(assetId: String, checksum: String, isExternal: Boolean, isPipelineProcessed: Boolean)

  case class Original(fileKey: String, assetType: AssetType, sizeBytes: Long, sha256: Array[Byte])

  case class Exportable(
      assetId: String,
      fileName: String,
      folderId: Option[String],
      externalFolderId: Option[String],
      sizeBytes: Long)

  enum Standing:
    case Live

    case Recoverable(removedAt: java.time.LocalDateTime)

    case Purging

trait AssetDao extends BaseDao[Asset]:
  def queryNotRecycled(q: Query): QueryResult[Asset]

  def queryRecycled(q: Query): QueryResult[Asset]

  def queryAll(q: Query): QueryResult[Asset]

  def getIncludingRecoverable(assetId: String): Asset

  def getFileKey(assetId: String): Option[String]

  override def query(q: Query): QueryResult[Asset] =
    throw NotImplementedError("Can only directly query recycled and not recycled data sets")

  def getAssetsToRecycle(assetIds: Set[String]): List[Asset]

  def getAssetsToMove(assetIds: Set[String], isRecycled: Option[Boolean]): List[Asset]

  def lockLiveStacks(assetIds: Set[String]): List[Asset]

  def getLiveIdsWithStacks(assetIds: Set[String]): Set[String]

  def getHiddenMeanwhile(locked: Set[String]): Set[String]

  def getIdsWithStacks(assetIds: Set[String]): Set[String]

  def getExternalIds(assetIds: Set[String]): Set[String]

  def getAssetsToSort(assetIds: Set[String]): List[Asset]

  def getTriaged(): List[Asset]

  def getAssetsToShift(assetIds: Set[String]): List[Asset]

  def getAssetsToRestore(assetIds: Set[String]): List[Asset]

  def getAssetsToPurge(assetIds: Option[Set[String]], recycledUpTo: Option[java.time.LocalDateTime] = None): List[Asset]

  def getIdsInTrash(assetIds: Set[String]): Set[String]

  def countDates(assetIds: Set[String]): DatesToShift

  def getIdsInFolders(folderIds: Set[String]): Set[String]

  def countByFolder(assetIds: Set[String]): Map[Option[String], Int]

  def getIdsOfExternalFolder(externalFolderId: String, liveOnly: Boolean = false): Set[String]

  /** The number of its Recoverable assets, then of all its others */
  def countOfExternalFolder(externalFolderId: String): (Int, Int)

  def getWork(assetIds: Set[String]): AssetWork

  def keepMemberships(assetIds: Set[String]): Int

  def returnMemberships(assetIds: Set[String]): Int

  def getSizes(assetIds: Set[String]): Map[String, Long]

  def getExportable(assetIds: Set[String], withTriaged: Boolean): List[AssetDao.Exportable]

  def getContentHolders(checksums: Set[String]): List[AssetDao.ContentHolder]

  def getPurgePending(among: Option[Set[String]] = None): List[Asset]

  /** The files of all versions, by asset ID, each once if versions share it */
  def getOriginals: mutable.Map[String, List[AssetDao.Original]]

  def lockUnpurged(assetId: String): Boolean

  def shareLockLive(assetIds: Set[String]): Unit

  def shareLockRemaining(assetIds: Set[String]): Unit

  def lockInAnyState(assetIds: Set[String]): Unit

  def anySorted(assetIds: Set[String]): Boolean

  def lockPurged(assetId: String): Boolean

  def leaveStackOf(primaryId: String): Int

  def lockUnfinished(assetId: String): Boolean

  def lockRecoverable(assetId: String): Boolean

  def lockRecoverableAmong(assetIds: Set[String]): List[Asset]

  def endRecovery(assetIds: Set[String]): Int

  def setRecycled(assetIds: Set[String], recycledAt: Option[java.time.OffsetDateTime], leavingStack: Set[String] = Set.empty): Int

  def shiftDates(assetIds: Set[String], minutes: Long, source: Option[CaptureDateSource]): Int

  def setDates(dates: Map[String, DateTaken]): Int

  def stampUpdated(assetIds: Set[String]): Unit

  def setRemoved(assetIds: Set[String], at: java.time.OffsetDateTime): Int

  def setReturned(assetId: String, folderId: String, fileName: String, leavingStack: Set[String] = Set.empty): Int

  def setRestored(assetIds: Set[String], leavingStack: Set[String] = Set.empty): Int

  def moveTo(assetIds: Set[String], folderId: String, leavingStack: Set[String] = Set.empty): Int

  def putBack(assets: List[Asset], recycledAt: Map[String, java.time.LocalDateTime] = Map.empty): Int

  /** Writes the place, Date Taken, GPS position and camera details of each asset, in one statement a row */
  def setMerged(assets: List[Asset]): Unit

  def getOwner(assetId: String): Option[String]

  def getNeedingPreview: List[String]

  def clearNeedsPreview(assetId: String): Int

  def getNeedingCleanup: List[String]

  def setNeedsCleanup(assetId: String, needsCleanup: Boolean): Int

  def getRecycledAt(assetIds: Set[String]): Map[String, java.time.LocalDateTime]

  def standingOf(assetIds: Set[String]): Map[String, AssetDao.Standing]

  def getLatestRecycle: Option[java.time.LocalDateTime]

  def markAsCompleted(asset: Asset): Int

  def getNotFaceScanned: List[String]

  def setFaceScanned(asset: Asset): Int

  def setOfFile(asset: Asset): Int

  def setLatestVersion(asset: Asset): Int

  def getHistograms(assetIds: Set[String]): Map[String, Histogram]

  def getSequenceCandidates(asset: Asset, gapMs: Int)(keep: Asset => Boolean): BaseDao.Collected[Asset]

  def getUndatedSequenceMatches(asset: Asset, limit: Int)(keep: Asset => Boolean): BaseDao.Collected[Asset]

  def lockSequenceFrames(assetIds: Set[String], sequenceIds: Set[String]): List[Asset]

  def lockCompleted(assetIds: Set[String]): List[Asset]

  def lockWithPrimaries(assetIds: Set[String]): List[Asset]

  def countSequenceMembers(sequenceIds: Set[String]): List[SequenceMembers]

  def getSequencesToCurate(owner: Option[String] = None): List[QueuedSequence]

  def countSequencesToCurate(owner: Option[String] = None): Int

  def getSequenceFrames(sequenceId: String, limit: Int, owner: Option[String] = None): List[Asset]

  def countSequenceFrames(sequenceId: String, owner: Option[String] = None): Int

  def countOwnedSequenceFrames(sequenceIds: Set[String], owner: String): Map[String, Int]

  def lockSequences(): Unit

  def lockLiveFrames(sequenceIds: Set[String], assetIds: Set[String] = Set.empty): List[Asset]

  def clearSequence(assetIds: Set[String]): Int

  def setSequence(assetIds: Set[String], sequenceId: String): Int

  def lockStacks(assetIds: Set[String]): List[Asset]

  def setStackPrimaries(primaryOf: Map[String, Option[String]], leavingSequence: Set[String] = Set.empty): Int

  def getStack(primaryId: String): List[String]

  def getStackMembers(primaryId: String): List[Asset]

  def countHiddenBy(primaryIds: Set[String]): Map[String, Int]

  def countOwnedBy(accountId: String): Int

  def deleteNext(after: String, limit: Int, hiddenInStacks: Boolean): Option[String]

  def lockOfAccount(accountId: String): Unit

  def reassignOwner(fromAccountId: String, toAccountId: String): Int

  def rewriteImporterRecords(snapshot: AccountSnapshot): Int
