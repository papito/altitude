package altitude.core.dao

import scala.collection.mutable

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.AssetWork
import altitude.core.models.CaptureDateSource
import altitude.core.models.CurrentImages
import altitude.core.models.DatesToShift
import altitude.core.models.Histogram
import altitude.core.models.QueuedSequence
import altitude.core.models.SequenceMembers
import altitude.core.util.Query
import altitude.core.util.QueryResult

object AssetDao:
  /** One live copy of a content per repository */
  val LIVE_CHECKSUM_INDEX: BaseDao.UniqueIndex = BaseDao.UniqueIndex("asset_01", "asset.repository_id, asset.checksum")

  /** A live asset as the one that holds a content, with nothing else of it: whoever asks may ask of a whole Library's contents */
  case class ContentHolder(assetId: String, checksum: String, isExternal: Boolean, isPipelineProcessed: Boolean)

  /** An original as it was imported. The hash is in bytes, as those of a whole Library are held in memory. */
  case class Original(sizeBytes: Long, sha256: Array[Byte])

  /** What an Export reads of an asset, and nothing else of it, as it may take a whole Library */
  case class Exportable(
      assetId: String,
      fileName: String,
      folderId: Option[String],
      externalFolderId: Option[String],
      assetType: AssetType,
      sizeBytes: Long,
      isEdited: Boolean)

  /** Where an asset stands now, as the External folder history reads what became of the file of one ([[AssetDao.standingOf]]) */
  enum Standing:
    /** Neither a Recoverable asset nor marked for purging: an asset in the Trash too, unlike the glossary's Live asset */
    case Live

    /** A Recoverable asset, removed at `removedAt`, from which its Recovery window is counted */
    case Recoverable(removedAt: java.time.LocalDateTime)

    /** Marked for purging, for the purge queue, which deletes its row */
    case Purging

/**
 * A read of an asset by its ID ([[getById]]) does not find one marked for purging, a Recoverable asset among them, which is
 * answered as an ID of no asset: whatever a request reads by ID is then refused as if it were gone. The reads of lists and counts
 * leave it out too. A read by several IDs ([[getByIds]]) leaves out a Recoverable asset alone, so that a restore of picked assets
 * passes over one that is being purged rather than fails. Only the work that goes on with a Recoverable asset while it is hidden
 * reads it, by [[getIncludingRecoverable]], [[queryAll]] or a statement of its own.
 *
 * Nor does a write take one, but for that work. The rows a library operation locks are those not marked for purging, and a write
 * that names an asset reads it by ID first. Its return, as its file comes back (`ExternalReturns`), locks it while it is one
 * ([[lockRecoverable]]), and `LiveAssets.rejoin` takes it out of that state ([[setReturned]], [[returnMemberships]]). A Restore
 * of its deleted External folder does the same with all that the deletion took (`ExternalAssetService.restoreExternalAssets`:
 * [[lockRecoverableAmong]], [[setRestored]], [[returnMemberships]]). So do the end of its Recovery window and an Admin's Purge
 * now (`ExternalPurges`, through `PurgeService.purgeRecoverable`), for the purge queue ([[lockRecoverableAmong]],
 * [[endRecovery]]). Beside that work, the statements on an account's assets write every asset of the account, a Recoverable one
 * too ([[reassignOwner]], [[rewriteImporterRecords]]).
 */
trait AssetDao extends BaseDao[Asset]:
  def queryNotRecycled(q: Query): QueryResult[Asset]

  def queryRecycled(q: Query): QueryResult[Asset]

  /** Every asset the query matches, a Recoverable asset too */
  def queryAll(q: Query): QueryResult[Asset]

  /** [[getById]], finding an asset that is marked for purging too, a Recoverable one or not */
  def getIncludingRecoverable(assetId: String): Asset

  /**
   * Whether the ID is of an asset marked for purging, a Recoverable asset among them, read by the key alone: for a read of what
   * is stored of an asset that reads no asset, as the content route's of a Preview
   */
  def isMarkedForPurging(id: String): Boolean

  /** Which versions of the asset's images are current, a Recoverable asset's too, and nothing else of it; None for no asset */
  def getCurrentImages(assetId: String): Option[CurrentImages]

  override def query(q: Query): QueryResult[Asset] =
    throw NotImplementedError("Can only directly query recycled and not recycled data sets")

  /*
   * The rows a library operation may change, read and locked in one select: completed assets not marked for purging. An
   * operation counts its stat changes from these rows and updates exactly them. A move and a recycle change no External asset,
   * whose file says where it is and whether it is there. The others need not ask: the schema has no External asset that is
   * triaged, or in the trash and not marked for purging.
   *
   * An operation on live assets takes every live asset that a Stack hides with the primary that hides it, so the first four read
   * and lock these too, in the same pass. The Trash folds no Stack, so a restore and a purge take the assets named alone. But a
   * restore and a move out of the Trash also lock the primaries that their assets name, which they do not answer: whether an
   * asset may come back to its Stack is read once no recycle can take the primary away any more.
   */

  /** The live assets among the IDs with those they hide, but the External ones ([[getExternalIds]]) */
  def getAssetsToRecycle(assetIds: Set[String]): List[Asset]

  /**
   * The live assets among the IDs with those they hide, and the recycled ones among the IDs, or only those `isRecycled` says, but
   * the External ones ([[getExternalIds]])
   */
  def getAssetsToMove(assetIds: Set[String], isRecycled: Option[Boolean]): List[Asset]

  /** The live assets among the IDs with those they hide, External ones too, for what follows the files of External folders */
  def lockLiveStacks(assetIds: Set[String]): List[Asset]

  /** The IDs of what [[lockLiveStacks]] would lock now, for a dialog that counts them */
  def getLiveIdsWithStacks(assetIds: Set[String]): Set[String]

  /**
   * The live assets that name one of these, whose rows the caller has locked, as their primary, and are not among these: they
   * came to be so while the caller waited for the locks, and a lock cannot find a row that was no match as its statement began.
   * None on SQLite, which has one writer at a time.
   */
  def getHiddenMeanwhile(locked: Set[String]): Set[String]

  /** The assets among the IDs with the live ones they hide, by ID alone and not locked */
  def getIdsWithStacks(assetIds: Set[String]): Set[String]

  /**
   * The live External assets among the IDs with those they hide: what [[getAssetsToMove]] and [[getAssetsToRecycle]] leave. Not
   * locked, as an asset that is External stays so for as long as it is live
   */
  def getExternalIds(assetIds: Set[String]): Set[String]

  /** The live triaged assets among the IDs with those they hide */
  def getAssetsToSort(assetIds: Set[String]): List[Asset]

  /** Every triaged asset, live or in the Trash */
  def getTriaged(): List[Asset]

  /** The live assets among the IDs with those they hide that have a capture date */
  def getAssetsToShift(assetIds: Set[String]): List[Asset]

  /** The recycled assets among the IDs */
  def getAssetsToRestore(assetIds: Set[String]): List[Asset]

  /**
   * The recycled assets among the IDs, or the whole recycle bin; with `recycledUpTo`, without those a recycle later than that
   * stamp put there. An asset with no stamp was there before any
   */
  def getAssetsToPurge(assetIds: Option[Set[String]], recycledUpTo: Option[java.time.LocalDateTime] = None): List[Asset]

  /**
   * The IDs of the assets [[getAssetsToPurge]] and [[getAssetsToRestore]] would read among these now, by the same tests, with no
   * row locked
   */
  def getIdsInTrash(assetIds: Set[String]): Set[String]

  /**
   * How many live assets among the IDs with those they hide have a capture date and how many have none, and the earliest date;
   * locks no row
   */
  def countDates(assetIds: Set[String]): DatesToShift

  /** The IDs of the assets in any of the folders, recycled or not, not locked */
  def getIdsInFolders(folderIds: Set[String]): Set[String]

  /** The IDs of the External folder's assets, recycled or not, or with `liveOnly` those out of the Trash alone; not locked */
  def getIdsOfExternalFolder(externalFolderId: String, liveOnly: Boolean = false): Set[String]

  /** How many of the External folder's assets are Recoverable assets, and how many are not, those marked for purging among them */
  def countOfExternalFolder(externalFolderId: String): (Int, Int)

  /**
   * What people have made of the assets in the Library. A Recoverable asset counts in the albums and the Locations that its
   * removal kept aside (`recoverable_membership`), as it is in none of them while it is hidden.
   */
  def getWork(assetIds: Set[String]): AssetWork

  /**
   * Keeps the album and Location memberships of the assets aside (`recoverable_membership`), as they are about to leave them for
   * the Trash or as Recoverable assets; how many it kept. The memberships themselves stay for the caller to delete.
   */
  def keepMemberships(assetIds: Set[String]): Int

  /**
   * Puts assets whose rows the caller has written out of the Trash ([[setRecycled]], [[moveTo]]), or Recoverable assets that have
   * come back ([[setReturned]], [[setRestored]]), into the albums and Locations kept aside as they left them
   * ([[keepMemberships]]), and forgets what was kept; how many memberships it put back. One deleted meanwhile took what was kept
   * of it along. The albums and then the Locations that are left are share-locked first, each in ID order, so that a delete of
   * one either has committed by then or waits for the caller. One statement for each table however many the assets are.
   */
  def returnMemberships(assetIds: Set[String]): Int

  /** The size in bytes of each of the assets' contents, and nothing else of them, as they may be all that a Library has */
  def getSizes(assetIds: Set[String]): Map[String, Long]

  /**
   * The live assets among the IDs with those they hide, the triaged ones only `withTriaged`, by file name in the natural order
   * and then by ID
   */
  def getExportable(assetIds: Set[String], withTriaged: Boolean): List[AssetDao.Exportable]

  /** The live assets that hold these contents, one each, those still being imported included */
  def getContentHolders(checksums: Set[String]): List[AssetDao.ContentHolder]

  /**
   * The assets marked for purging, but Recoverable assets, which are marked so to be out of every read and are not purged while
   * they are recoverable. Not locked and without the bulky metadata: the purge queue reads an asset's ID alone, and a Trash
   * emptied of thousands of assets would otherwise be read whole. With `among`, only those of these IDs.
   */
  def getPurgePending(among: Option[Set[String]] = None): List[Asset]

  /**
   * The originals that the file store must have, by the asset's ID: those of the completed assets, in the Trash or not, but the
   * External assets and those marked for purging. A map of the caller's own to change, streamed into, as it may be of a whole
   * Library.
   */
  def getOriginals: mutable.Map[String, AssetDao.Original]

  /**
   * Locks the asset's row unless it is marked for purging; whether it is there and unmarked. `FOR NO KEY UPDATE` on PostgreSQL: a
   * purge mark or a delete waits for it, but a referencing row (its Edit's) is written without waiting. An Edit write takes it
   * before the Edit's row, the order a delete of the asset takes them in.
   */
  def lockUnpurged(assetId: String): Boolean

  /**
   * Share-locks the assets among the IDs that are out of the trash, in ID order (`FOR KEY SHARE` on PostgreSQL), as an add to an
   * album or a Location and a removal from one do before they write. A library operation's `FOR UPDATE` of one then waits for the
   * add, which it then sees; or the add waits for the operation, and once that commits a recycled asset is no longer among the
   * rows. A removal and a recycle, which delete the same memberships, so meet here and not at those rows, each of which they may
   * reach in another order.
   */
  def shareLockLive(assetIds: Set[String]): Unit

  /**
   * As [[shareLockLive]], but also those in the Trash and Recoverable assets, so that none is restored, returned or purged before
   * the transaction ends. Leaves out only assets waiting to be purged.
   */
  def shareLockRemaining(assetIds: Set[String]): Unit

  /**
   * Locks the assets among the IDs whatever their state, those waiting to be purged too, in ID order (`FOR NO KEY UPDATE` on
   * PostgreSQL), for a write of rows that belong to them in any state. An add to an album or a Location goes on meanwhile.
   */
  def lockInAnyState(assetIds: Set[String]): Unit

  /**
   * Whether any of the assets is sorted, in the Trash or not, read with no lock: an add to a Location reads it once it holds the
   * assets' rows ([[shareLockLive]]), so a sort of one of them has committed by then or waits for the add
   */
  def anySorted(assetIds: Set[String]): Boolean

  /**
   * Locks the asset's row while it is marked for purging and is no Recoverable asset (`FOR UPDATE` on PostgreSQL); whether it is
   * there so. The purge's delete takes it before the people of its Faces, as a library operation locks its assets before their
   * people: an account write may hold the row, rewriting the importer records or the owner of the account's assets, marked ones
   * included. The assets that still name it as their Stack's primary, in the Trash or Recoverable, are locked in the same pass,
   * for [[leaveStackOf]] to write before the delete.
   */
  def lockPurged(assetId: String): Boolean

  /** Takes the assets that name this one as their Stack's primary out of the Stack; how many rows changed */
  def leaveStackOf(primaryId: String): Int

  /**
   * Locks the asset's row while its import is unfinished and not discarded (`FOR UPDATE` on PostgreSQL); whether it is there so.
   * A discard takes it before the people of its Faces, as a purge's delete takes its marked row: an account write may hold the
   * row, rewriting the importer records or the owner of the account's assets, unfinished ones included.
   */
  def lockUnfinished(assetId: String): Boolean

  /**
   * Locks the asset's row while it is a Recoverable asset (`FOR UPDATE` on PostgreSQL); whether it is there so. Its return takes
   * it under the tree's turn, as a library operation takes its assets. Whatever else takes the flag off has done so by then, and
   * the asset is none to return, or waits until the return has committed and then finds it none any more.
   */
  def lockRecoverable(assetId: String): Boolean

  /**
   * Locks the rows of the assets among the IDs that are Recoverable assets, in ID order in one statement (`FOR UPDATE` on
   * PostgreSQL), and answers them without the bulky metadata, as the end of their windows and Purge now take them. Whatever took
   * the flag off one meanwhile, as its return, has done so by then, and it is not among them; or waits until the caller has
   * committed.
   */
  def lockRecoverableAmong(assetIds: Set[String]): List[Asset]

  /**
   * Has the assets, whose rows the caller has locked as Recoverable assets ([[lockRecoverableAmong]]), be none any more, as their
   * windows have ended or an Admin purges them now: they stay in the trash and marked for purging, for the purge queue to take.
   * One statement for all of them, which writes each row once. How many rows changed.
   */
  def endRecovery(assetIds: Set[String]): Int

  /**
   * Puts the assets in the trash, stamped with when the recycle ran (`recycled_at`), or with none takes them out and clears the
   * stamp; how many rows changed. Both columns in one statement, so the rows are written once. The stamp is not in
   * [[altitude.core.dao.sql.tables.AssetRow]], whose comment says which statements name it.
   *
   * In the same write, here and in the other ways back, those `leavingStack` name no Stack's primary any more (`StackRule`).
   */
  def setRecycled(assetIds: Set[String], recycledAt: Option[java.time.OffsetDateTime], leavingStack: Set[String] = Set.empty): Int

  /**
   * Moves each asset's capture date by `minutes`, gives it the `source` and stamps the Date Updated. All of the assets have a
   * date. How many rows changed.
   */
  def shiftDates(assetIds: Set[String], minutes: Long, source: Option[CaptureDateSource]): Int

  /** Stamps the Date Updated of assets, whose rows the caller has locked, for a change that is in another table */
  def stampUpdated(assetIds: Set[String]): Unit

  /**
   * Puts the assets in the trash stamped with when they were removed, marks them for purging, and marks them as Recoverable
   * assets, all in one statement, so that each row, which is in many indexes, is written once: for those that nobody is to find
   * there. How many rows changed.
   */
  def setRemoved(assetIds: Set[String], at: java.time.OffsetDateTime): Int

  /**
   * Takes a Recoverable asset, whose row the caller has locked ([[lockRecoverable]]), out of that state as its file has come
   * back: out of the trash without its stamp, no longer marked for purging, and in the folder under the name that its file has,
   * all in one statement, as the row is written once (**Lock order**). How many rows changed. On PostgreSQL it waits for an
   * import of the asset's content whose insert has not committed, and fails on `asset_01` once that has.
   */
  def setReturned(assetId: String, folderId: String, fileName: String, leavingStack: Set[String] = Set.empty): Int

  /**
   * Takes Recoverable assets, whose rows the caller has locked ([[lockRecoverableAmong]]), out of that state as the External
   * folder that their deletion took them with is restored: out of the trash without their stamps and no longer marked for
   * purging, in the folders and under the names they had, all in one statement, which writes each row once. How many rows
   * changed. On PostgreSQL it waits for an import of the content of one whose insert has not committed, and fails on `asset_01`
   * once that has.
   */
  def setRestored(assetIds: Set[String], leavingStack: Set[String] = Set.empty): Int

  /**
   * Moves the assets into the folder and out of the trash, clearing the recycle stamp, in one statement: each row is written
   * once, as a second write of it in the transaction would share-lock its owner, whom an account write holds (**Lock order**).
   * How many rows changed.
   */
  def moveTo(assetIds: Set[String], folderId: String, leavingStack: Set[String] = Set.empty): Int

  /**
   * Puts each asset back where its model has it, for an Undo: in its folder or in none, in triage and its Sequence or out of
   * either, under its Stack's primary or none, and out of the trash or in it, with its stamp in `recycledAt` if any. The caller
   * has locked the rows and writes them nowhere else. Answers how many rows changed.
   */
  def putBack(assets: List[Asset], recycledAt: Map[String, java.time.LocalDateTime] = Map.empty): Int

  /** The owner the asset's row holds now, which an account's delete may have changed since the asset was read; None for none */
  def getOwner(assetId: String): Option[String]

  /** The IDs of the assets whose Previews are still to be made after a Server restore (`PreviewService`) */
  def getNeedingPreview: List[String]

  /** Takes the asset off [[getNeedingPreview]], unless it is marked for purging; how many rows changed */
  def clearNeedsPreview(assetId: String): Int

  /** The recycle stamp of each of the assets that has one, as its UTC wall clock */
  def getRecycledAt(assetIds: Set[String]): Map[String, java.time.LocalDateTime]

  /**
   * Where each of the assets whose rows are there stands now, a Recoverable asset too, by its key and with the flags and the
   * stamp of its row alone: what the External folder history tells of an asset whose file it lists
   */
  def standingOf(assetIds: Set[String]): Map[String, AssetDao.Standing]

  /** The latest recycle stamp in the repository's Trash, as its UTC wall clock; None where no asset there has one */
  def getLatestRecycle: Option[java.time.LocalDateTime]

  /**
   * Sets the completion flag and, in the same update, the measurements and Scene embeddings the model carries, each absent one as
   * NULL; how many rows changed. An embedding of the wrong dimensions is refused, as PostgreSQL's column would, so SQLite's BLOB
   * never holds one.
   */
  def markAsCompleted(asset: Asset): Int

  /**
   * The live assets in which nobody has looked for faces since their files are as they are now, in Date Imported order, so that
   * the first photos of a person come first, as in an import
   */
  def getNotFaceScanned: List[String]

  /**
   * Records that faces were looked for in the asset's file, with the Image quality that the asset is given, which depends on
   * them, unless that is recorded already; how many rows changed
   */
  def setFaceScanned(asset: Asset): Int

  /**
   * Writes everything of the asset that an import reads off its file: the checksum, size and type, the dimensions and duration,
   * the extracted metadata with the capture time and the coordinates resolved from it, and the measurements and embeddings, as
   * [[markAsCompleted]] does. Nothing that a user has set is among them, except a shifted capture date, which the caller passes
   * in as stored. How many rows changed.
   */
  def setOfFile(asset: Asset): Int

  /** Asset ID to Histogram, for those that have one: the one read that selects the column */
  def getHistograms(assetIds: Set[String]): Map[String, Histogram]

  /* Sequences: the `sequence_id` the still images of one burst share while in triage (`SequenceRule` pairs them) */

  /**
   * Completed, triaged still images other than the asset, in the trash or not but not purge-pending, with a hash, at the asset's
   * size, on its camera (naming the same model, or both none) and with a capture time by the camera's clock within `gapMs` of the
   * asset's; nothing for an asset without a capture time. Streamed through `keep`, so only the matches' embeddings are held;
   * returns the kept ones and how many rows were read. No row locks: the matches are locked through [[lockSequenceFrames]] before
   * they are stamped.
   */
  def getSequenceCandidates(asset: Asset, gapMs: Int)(keep: Asset => Boolean): BaseDao.Collected[Asset]

  /**
   * As [[getSequenceCandidates]] but with no capture time and whatever camera either names: the newest `limit` imports at the
   * asset's size, streamed through `keep`. Returns the kept ones and how many rows were read, so a caller can tell when the limit
   * was reached. No row locks: the matches are locked through [[lockSequenceFrames]] before they are stamped.
   */
  def getUndatedSequenceMatches(asset: Asset, limit: Int)(keep: Asset => Boolean): BaseDao.Collected[Asset]

  /**
   * The completed, triaged, not purge-pending assets among the IDs or in the Sequences, in the trash or not, with their current
   * Sequence, locked in one pass in ID order, as a library operation locks the assets it changes. Re-reads a Sequence
   * assignment's unlocked matches, with the members a merge of their Sequences repoints, before they are stamped, so one a sort
   * took out of triage meanwhile is left out.
   */
  def lockSequenceFrames(assetIds: Set[String], sequenceIds: Set[String]): List[Asset]

  /** The completed, not purge-pending assets among the IDs, in the trash or not, locked in ID order */
  def lockCompleted(assetIds: Set[String]): List[Asset]

  /**
   * [[lockCompleted]] of these assets and of the primaries that they name, in one pass: what a restore locks, and with it a
   * Curation reopen the Picks it stamps, as a move locks them
   */
  def lockWithPrimaries(assetIds: Set[String]): List[Asset]

  /** Each Sequence's member count and first capture time, for those with members */
  def countSequenceMembers(sequenceIds: Set[String]): List[SequenceMembers]

  /**
   * The Curation queue: Sequences with at least `Const.Curation.MIN_FRAMES` completed frames out of the trash, oldest first
   * capture first, undated ones last on both engines, then by ID, each with its first frame as cover. With an `owner`, only that
   * account's frames count and cover, for an account that curates its own assets alone.
   */
  def getSequencesToCurate(owner: Option[String] = None): List[QueuedSequence]

  def countSequencesToCurate(owner: Option[String] = None): Int

  /**
   * A Sequence's completed frames out of the trash, in capture order as `CurationRule` orders them (undated last, then by import
   * time and ID); with an `owner`, that account's alone
   */
  def getSequenceFrames(sequenceId: String, limit: Int, owner: Option[String] = None): List[Asset]

  /** A Sequence's completed frames out of the trash; with an `owner`, that account's alone */
  def countSequenceFrames(sequenceId: String, owner: Option[String] = None): Int

  /** [[countSequenceFrames]] of several Sequences in one statement, by Sequence ID; a Sequence with none is absent */
  def countOwnedSequenceFrames(sequenceIds: Set[String], owner: String): Map[String, Int]

  /**
   * Makes the repository's Sequence writers take turns. Row locks cannot: a resolve's locking read misses a frame completing
   * until it commits, and each writer picks the rows it locks by a read made before its locks (an assignment's matches, a
   * resolve's Picks), which another writer's changes would make stale. So it orders the Sequence writers among themselves alone.
   * A library operation does not take it, but for the Undo of a sort: each writer locks the rows it writes in one pass in ID
   * order, as those operations do, so neither waits on the other in a cycle.
   */
  def lockSequences(): Unit

  /**
   * The completed frames out of the trash of the Sequences and among `assetIds`, locked in one pass in ID order: a resolve's set,
   * its Picks and the frames it recycles, with the members of its Picks' Sequences and the assets that a frame of the set hides,
   * which its recycle locks too
   */
  def lockLiveFrames(sequenceIds: Set[String], assetIds: Set[String] = Set.empty): List[Asset]

  def clearSequence(assetIds: Set[String]): Int

  /** Only assets still in triage; how many rows changed */
  def setSequence(assetIds: Set[String], sequenceId: String): Int

  /** Moves every member of the Sequences, but one marked for purging, to the one; how many rows changed */
  def repointSequences(fromIds: Set[String], toId: String): Int

  /**
   * Locks the assets among the IDs with every asset that names one of them as its Stack's primary, in one pass in ID order, for a
   * write of their Stacks: in the Trash or not and the Recoverable assets too, as a restore or a return reads what they name.
   * Which assets those are changes under the tree's turn alone, which the caller holds.
   */
  def lockStacks(assetIds: Set[String]): List[Asset]

  /**
   * Has each asset name the primary given, or none, and those among `sequenceOf`, which are some of these, be in the Sequence
   * given, or in none; how many rows changed. One statement however many they are, on rows that the caller has locked and writes
   * nowhere else.
   */
  def setStackPrimaries(primaryOf: Map[String, Option[String]], sequenceOf: Map[String, Option[String]] = Map.empty): Int

  /** The live assets of the primary's Stack in the order of `StackRule.order`, the primary first: itself alone with no Stack */
  def getStack(primaryId: String): List[String]

  /** How many live assets each of the primaries hides; no entry for one that hides none */
  def countHiddenBy(primaryIds: Set[String]): Map[String, Int]

  /*
   * An account's assets in every Library: the only statements on `asset` with no `repository_id`, each in the
   * transaction of the account write it serves. Nothing else may reach `asset` without its Library. The two writes lock their
   * rows in ID order before writing them, as a library operation does. They take every asset of the account, one still
   * importing, marked for purging or recoverable too: a Recoverable asset left out would come back owned by an account that is
   * gone.
   */

  /** Recycled ones included: what a delete of the account moves */
  def countOwnedBy(accountId: String): Int

  def reassignOwner(fromAccountId: String, toAccountId: String): Int

  /** Rewrites `original_owner` wherever it names the account, whoever owns the asset now; how many rows changed */
  def rewriteImporterRecords(snapshot: AccountSnapshot): Int
