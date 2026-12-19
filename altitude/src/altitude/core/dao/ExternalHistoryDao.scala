package altitude.core.dao

import java.time.OffsetDateTime

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalHistoryReason

/**
 * The External folder history of the context repository: its entries, and the files of each (`external_history_file`), which it
 * writes beside them and reads with them. Append-only: an entry and each file of it are written once, in the transaction of the
 * change they record, and nothing writes them again, as the schema refuses (`<table>_append_only`). They are deleted alone, with
 * their Library or by the prune ([[prune]]). Scoped to the context repository, but [[addPausedFor]], which serves an account
 * write.
 */
trait ExternalHistoryDao extends BaseDao[ExternalHistoryEntry]:
  /** Stores the entry as of its `createdAt`, the time of its change, or now where it has none; answers it as stored */
  override def add(entry: ExternalHistoryEntry): ExternalHistoryEntry

  /**
   * Stores an entry of a change of the External folder, removed or not, now, with the name of its top folder and its path as the
   * caller's transaction has them: the statement that writes the entry reads them. Answers its ID, none where the Library has no
   * such External folder.
   */
  def addOf(
      externalFolderId: String,
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot],
      reason: Option[ExternalHistoryReason],
      assets: Option[Int]): Option[String]

  /**
   * Stores an entry of a pause for each External folder of the account, in every Library, that a pause for `statusReason`
   * changes: it is not paused, or for another reason, which an Admin's pause has none of. In one statement, however many there
   * are, which is to come before the pause writes them (`AdminOwnedDao.pauseOwnedBy`). Answers how many.
   */
  def addPausedFor(accountId: String, statusReason: String, actor: Option[AccountSnapshot], reason: ExternalHistoryReason): Int

  /** Stores the files, each of its entry, stamped now, in one statement for every 50,000 of them */
  def addFiles(files: Seq[ExternalHistoryFile]): Unit

  /**
   * The first `limit` entries that the filter keeps, newest first: from the newest, or with `before` from the entry after that
   * one alone. By the order of an index, from its place, so a page costs the entries it reads to fill it, however many the
   * history and the pages before it have: those it answers, and where the filter narrows the kinds, those of the other kinds
   * among them.
   */
  def page(filter: ExternalHistoryFilter, before: Option[ExternalHistoryPage.Before], limit: Int): List[ExternalHistoryEntry]

  /**
   * Every entry that the filter keeps from the newest down to the entry of this ID, newest first: that one too where the filter
   * keeps it, and none older. By the order of an index, as [[page]] reads, down to that entry, which is read by its key. A
   * `NotFoundException` where the Library has no such entry.
   */
  def through(filter: ExternalHistoryFilter, entryId: String): List[ExternalHistoryEntry]

  /**
   * The ID of the External folder's newest entry of the kind, if any: by the order of the index of its entries, so it reads those
   * after that one alone
   */
  def lastOf(externalFolderId: String, kind: ExternalHistoryKind): Option[String]

  /** How many files each of the entries lists, by the codes of their reasons, in one read; an entry that lists none is left out */
  def countsOf(entryIds: Set[String]): Map[String, Map[Option[String], Int]]

  /**
   * The first `limit` files of the entry by their paths in byte order, and by their IDs where two have one path; with `after`,
   * those after the file of that path and ID alone, read from there by the order of an index, so a page costs its own files
   */
  def filesOf(entryId: String, after: Option[(String, String)], limit: Int): List[ExternalHistoryFile]

  /**
   * The files of the entry whose assets are Recoverable assets now, by the key of where their files were (`recoverable_asset`),
   * in no order
   */
  def recoverableFilesOf(entryId: String): List[ExternalHistoryFile]

  /**
   * Every file of the history that names one of the assets, each with its entry, by the index of the files' assets: those of
   * other entries than `besides`
   */
  def naming(assetIds: Set[String], besides: String): List[(ExternalHistoryFile, ExternalHistoryEntry)]

  /**
   * Deletes the entries stored before `before`, with their files, but each that a Recoverable asset still needs: one with a file
   * of such an asset, and a deletion while its External folder has one, as it lists no files of its own. In one statement however
   * many there are. Answers how many entries.
   */
  def prune(before: OffsetDateTime): Int
