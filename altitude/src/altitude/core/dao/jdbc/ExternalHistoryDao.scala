package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.ExternalHistoryRow
import altitude.core.models.AccountSnapshot
import altitude.core.models.ExternalHistoryEntry
import altitude.core.models.ExternalHistoryFile
import altitude.core.models.ExternalHistoryFilter
import altitude.core.models.ExternalHistoryKind
import altitude.core.models.ExternalHistoryPage
import altitude.core.models.ExternalHistoryReason
import altitude.core.util.JsonCodec
import altitude.core.util.Util

object ExternalHistoryDao:
  /**
   * How many files one statement stores. They are one JSON value to it, and PostgreSQL takes none of over 256 MB, which the files
   * of an External folder with a million assets are: the purge that lists them would fail each time. This many stay under it
   * though each has the longest path there is (`Const.ScannedDirectory.MAX_PATH_BYTES`).
   */
  private val FILES_PER_STATEMENT = 50_000

abstract class ExternalHistoryDao(override val config: Config)
  extends BaseDao[ExternalHistoryEntry]
  with altitude.core.dao.ExternalHistoryDao:

  final override val tableName = "external_history"

  final override type Row[T[_]] = ExternalHistoryRow[T]
  final override protected def table: Table[Row] = ExternalHistoryRow

  private val H = FieldConst.ExternalHistory
  private val E = FieldConst.ExternalFolder

  // The files of the entries, which are written through this DAO alone
  private val FILES = "external_history_file"
  private val F = FieldConst.ExternalHistoryFile

  private def repositoryId: String = RequestContext.getRepository.persistedId

  private def reasonOf(code: Option[String], params: Option[String]): Option[ExternalHistoryReason] =
    code.map(ExternalHistoryReason(_, getJsonFromColumn(params.orNull)))

  // NULL where there are no parameters, as most files have none: an empty object in every row would weigh on a large removal
  private def paramsOf(reason: Option[ExternalHistoryReason]): String =
    reason.map(_.params).filter(_.value.nonEmpty).map(ujson.write(_)).orNull

  override protected def toModel(row: ExternalHistoryRow[Sc]): ExternalHistoryEntry =
    ExternalHistoryEntry(
      id = Option(row.id),
      externalFolderId = row.externalFolderId,
      name = row.name,
      path = row.path,
      kind = ExternalHistoryKind.fromDbValue(row.kind),
      actor = row.actor.map(JsonCodec.read[AccountSnapshot](_)),
      reason = reasonOf(row.reason, row.params),
      assets = row.assets,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): ExternalHistoryEntry =
    def text(field: String): Option[String] = Option(rec(field)).map(_.toString)

    ExternalHistoryEntry(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      externalFolderId = rec(H.EXTERNAL_FOLDER_ID).asInstanceOf[String],
      name = rec(H.NAME).asInstanceOf[String],
      path = rec(H.PATH).asInstanceOf[String],
      kind = ExternalHistoryKind.fromDbValue(rec(H.KIND).asInstanceOf[String]),
      actor = text(H.ACTOR).map(JsonCodec.read[AccountSnapshot](_)),
      reason = reasonOf(text(H.REASON), text(H.PARAMS)),
      assets = Option(rec(H.ASSETS)).map(getIntField),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def add(entry: ExternalHistoryEntry): ExternalHistoryEntry =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${H.EXTERNAL_FOLDER_ID}, ${H.NAME}, ${H.PATH},
                                ${H.KIND}, ${H.ACTOR}, ${H.REASON}, ${H.PARAMS}, ${H.ASSETS}, ${FieldConst.CREATED_AT})
             VALUES (?, ?, ?, ?, ?, ?, $jsonFunc, ?, $jsonFunc, ?, ?)
    """

    val id = entry.id.getOrElse(BaseDao.genId)
    // Bound to the microsecond rather than left to the engine default, as the history is listed and pruned by it
    val createdAt = entry.createdAt.fold(Util.utcNow)(_.atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS))

    addRecord(
      sql,
      List(
        id,
        repositoryId,
        entry.externalFolderId,
        entry.name,
        entry.path,
        entry.kind.dbValue,
        entry.actor.map(_.toJson.toString).orNull,
        entry.reason.map(_.code).orNull,
        paramsOf(entry.reason),
        entry.assets.map(Int.box).orNull,
        nativeUtcTimestamp(createdAt)
      )
    )
    entry.copy(id = Some(id), createdAt = Some(toLocalDateTime(createdAt)))

  // The names of the External folders' top folders and their paths, as `e` and `f`
  private val ofFolders = s"""
        FROM external_folder e
        JOIN folder f ON f.${FieldConst.REPO_ID} = e.${FieldConst.REPO_ID} AND f.${FieldConst.ID} = e.${E.FOLDER_ID}
  """

  // What an entry is written with, as the columns of `INSERT … SELECT` from [[ofFolders]]: its ID and its External folder's Library,
  // ID, name and path from there, then the rest bound. The binds are cast, as PostgreSQL types a placeholder of a SELECT list by
  // itself, not by the column it goes into
  private def entrySelected(id: String): String = s"""
      INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${H.EXTERNAL_FOLDER_ID}, ${H.NAME}, ${H.PATH}, ${H.KIND},
                              ${H.ACTOR}, ${H.REASON}, ${H.PARAMS}, ${H.ASSETS}, ${FieldConst.CREATED_AT})
      SELECT $id, e.${FieldConst.REPO_ID}, e.${FieldConst.ID}, f.${FieldConst.Folder.NAME}, e.${E.PATH}, CAST(? AS TEXT),
             $jsonFunc, CAST(? AS TEXT), $jsonFunc, CAST(? AS INTEGER), ?
  """

  private def entryValues(
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot],
      reason: Option[ExternalHistoryReason],
      assets: Option[Int]): List[Any] =
    List(
      kind.dbValue,
      actor.map(_.toJson.toString).orNull,
      reason.map(_.code).orNull,
      paramsOf(reason),
      assets.map(Int.box).orNull,
      nativeUtcTimestamp(Util.utcNow)
    )

  override def addOf(
      externalFolderId: String,
      kind: ExternalHistoryKind,
      actor: Option[AccountSnapshot],
      reason: Option[ExternalHistoryReason],
      assets: Option[Int]): Option[String] =
    val sql = s"""
      ${entrySelected("CAST(? AS TEXT)")}
      $ofFolders
       WHERE e.${FieldConst.REPO_ID} = ?
         AND e.${FieldConst.ID} = ?
    """

    val id = BaseDao.genId
    Option
      .when(updateByBySql(sql, id :: entryValues(kind, actor, reason, assets) ::: List(repositoryId, externalFolderId)) > 0)(id)

  // Across Libraries, by the account, as the pause of its External folders writes them: the change of an account is no Library's.
  // It locks the rows it records as the pause's write would, and decides on each as its lock finds it, so an edit, a pause or a
  // resume of an Admin's that commits meanwhile is seen, and the entry is of what the pause then writes. In no order, as the pause
  // writes them, which is safe as account writes take turns (**Lock order**)
  override def addPausedFor(
      accountId: String,
      statusReason: String,
      actor: Option[AccountSnapshot],
      reason: ExternalHistoryReason): Int =
    val sql = s"""
      ${entrySelected(newId)}
      $ofFolders
       WHERE e.${E.ACCOUNT_ID} = ?
         AND (e.${E.IS_PAUSED} = ? OR e.${E.STATUS_REASON} <> ?)
      ${if forNoKeyUpdate.isEmpty then "" else s"$forNoKeyUpdate OF e"}
    """

    val values = entryValues(ExternalHistoryKind.Paused, actor, Some(reason), assets = None)
    updateByBySql(sql, values ::: List(accountId, nativeBool(false), statusReason))

  // As few statements as their size allows, as a removal of 100,000 assets lists 100,000 files under the tree's turn
  override def addFiles(files: Seq[ExternalHistoryFile]): Unit =
    files.grouped(ExternalHistoryDao.FILES_PER_STATEMENT).foreach(addGroup)

  private def addGroup(files: Seq[ExternalHistoryFile]): Unit =
    val columns = List(FieldConst.ID, F.ENTRY_ID, F.REL_PATH, F.ASSET_ID, F.REASON, F.PARAMS)
    val sql = s"""
      INSERT INTO $FILES (${columns.mkString(", ")}, ${FieldConst.REPO_ID}, ${FieldConst.CREATED_AT})
      SELECT ${columns.map(jsonRowColumn("f", _)).mkString(", ")}, ?, ?
        FROM ${jsonRows("f", columns, json = Set(F.PARAMS))}
    """

    val rows = files.map {
      file =>
        val row =
          ujson.Obj(FieldConst.ID -> file.id.getOrElse(BaseDao.genId), F.ENTRY_ID -> file.entryId, F.REL_PATH -> file.relPath)
        file.assetId.foreach(row(F.ASSET_ID) = _)
        file.reason.foreach {
          reason =>
            row(F.REASON) = reason.code
            if reason.params.value.nonEmpty then row(F.PARAMS) = reason.params
        }
        row
    }
    addRecord(sql, List(repositoryId, nativeUtcTimestamp(Util.utcNow), jsonRowsBind(rows)))

  // A file as a read of the files answers it, from columns named with `prefix` before each of the file's own names
  private def fileOf(rec: Map[String, AnyRef], prefix: String = ""): ExternalHistoryFile =
    def text(field: String): Option[String] = Option(rec(prefix + field)).map(_.toString)

    ExternalHistoryFile(
      id = text(FieldConst.ID),
      entryId = text(F.ENTRY_ID).get,
      relPath = text(F.REL_PATH).get,
      assetId = text(F.ASSET_ID),
      reason = reasonOf(text(F.REASON), text(F.PARAMS)),
      createdAt = getDateTimeField(rec.get(prefix + FieldConst.CREATED_AT))
    )

  /**
   * The statement of [[page]] and [[through]]: the entries that the filter keeps, of an External folder by `external_history_02`,
   * of a Library by `external_history_01`, read backwards in the order of the index from the newest or from before `before`, down
   * to `through` where one is given, that entry included, and stopping at `limit` where one is given. Each end of the read is
   * bound once, on the bare columns, by the tighter of the range's day there and the entry that ends the read there: SQLite seeks
   * by one bound at each end of a column and tests any other on every row it reads, so with both a page could be read from the
   * range's last day down, through every page before it. The kinds are tested on the rows it reads. A filter of every kind on any
   * day adds nothing to the scope.
   */
  def entriesStatement(
      filter: ExternalHistoryFilter,
      before: Option[ExternalHistoryPage.Before],
      through: Option[ExternalHistoryEntry],
      limit: Option[Int]): (String, List[Any]) =
    def instant(utc: LocalDateTime): OffsetDateTime = utc.atOffset(ZoneOffset.UTC)
    def ofEntry(op: String, at: LocalDateTime, entryId: String) =
      s"(${FieldConst.CREATED_AT}, ${FieldConst.ID}) $op (?, ?)" -> List(nativeUtcTimestamp(instant(at)), entryId)
    def ofDay(op: String, at: OffsetDateTime) = s"${FieldConst.CREATED_AT} $op ?" -> List(nativeUtcTimestamp(at))

    val (firstBegins, afterLastBegins) = filter.days.map(_.boundsIn(ZoneId.systemDefault)).getOrElse((None, None))
    // The cursor where it is before the day after the range, and the entry where it is not before the range's first day
    val upper = before.filter(last => afterLastBegins.forall(instant(last.createdAt).isBefore)) match
      case Some(last) => Some(ofEntry("<", last.createdAt, last.entryId))
      case None => afterLastBegins.map(ofDay("<", _))
    val lower = through.filterNot(entry => firstBegins.exists(instant(entry.createdAt.get).isBefore)) match
      case Some(entry) => Some(ofEntry(">=", entry.createdAt.get, entry.persistedId))
      case None => firstBegins.map(ofDay(">=", _))
    val scope = filter.externalFolderId match
      case Some(id) => (s"${H.EXTERNAL_FOLDER_ID} = ? AND ${FieldConst.REPO_ID} = ?", List(id, repositoryId))
      case None => (s"${FieldConst.REPO_ID} = ?", List(repositoryId))
    val kinds = Option.when(filter.narrowsKinds)(s"${H.KIND} $inIdSet" -> List(idSet(filter.kinds.map(_.dbValue))))

    val clauses = scope :: List(kinds, lower, upper).flatten
    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${clauses.map(_._1).mkString("\n         AND ")}
       ORDER BY ${FieldConst.CREATED_AT} DESC, ${FieldConst.ID} DESC
       ${if limit.isDefined then "LIMIT ?" else ""}
    """
    (sql, clauses.flatMap(_._2) ++ limit)

  override def page(
      filter: ExternalHistoryFilter,
      before: Option[ExternalHistoryPage.Before],
      limit: Int): List[ExternalHistoryEntry] =
    val (sql, values) = entriesStatement(filter, before, through = None, Some(limit))
    manyBySqlQuery(sql, values).map(makeModel)

  // Two statements: the entry by its key, then the read down to its time and ID, bound as values, so that the statement can keep the
  // tighter of them and the range's first day, which it could not compare with a subquery's
  override def through(filter: ExternalHistoryFilter, entryId: String): List[ExternalHistoryEntry] =
    val (sql, values) = entriesStatement(filter, before = None, Some(getById(entryId)), limit = None)
    manyBySqlQuery(sql, values).map(makeModel)

  // By `external_history_02`, read backwards from the newest, as [[page]] reads, to the first of the kind: a deleted External
  // folder, whose last deletion is asked for, has few entries after it
  override def lastOf(externalFolderId: String, kind: ExternalHistoryKind): Option[String] =
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM $tableName
       WHERE ${H.EXTERNAL_FOLDER_ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${H.KIND} = ?
       ORDER BY ${FieldConst.CREATED_AT} DESC, ${FieldConst.ID} DESC
       LIMIT 1
    """
    manyBySqlQuery(sql, List(externalFolderId, repositoryId, kind.dbValue)).headOption.map(_(FieldConst.ID).toString)

  /** The statement of [[countsOf]]: the files of the entries alone, by `external_history_file_01` */
  def countsStatement(entryIds: Set[String]): (String, List[Any]) =
    val sql = s"""
      SELECT ${F.ENTRY_ID}, ${F.REASON}, COUNT(*) AS files
        FROM $FILES
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.ENTRY_ID} $inIdSet
       GROUP BY ${F.ENTRY_ID}, ${F.REASON}
    """
    (sql, List(repositoryId, idSet(entryIds)))

  override def countsOf(entryIds: Set[String]): Map[String, Map[Option[String], Int]] =
    if entryIds.isEmpty then return Map.empty

    val (sql, values) = countsStatement(entryIds)
    manyBySqlQuery(sql, values)
      .groupMap(_(F.ENTRY_ID).toString)(rec => Option(rec(F.REASON)).map(_.toString) -> getIntField(rec("files")))
      .view
      .mapValues(_.toMap)
      .toMap

  /**
   * The statement of [[filesOf]]: by `external_history_file_01`, from the entry's first file or from the one after `after`, in
   * the order of the index, so it stops at `limit`. The paths compare in byte order, as the column's collation has them
   */
  def filesStatement(entryId: String, after: Option[(String, String)], limit: Int): (String, List[Any]) =
    val sql = s"""
      SELECT *
        FROM $FILES
       WHERE ${F.ENTRY_ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         ${if after.isDefined then s"AND (${F.REL_PATH}, ${FieldConst.ID}) > (?, ?)" else ""}
       ORDER BY ${F.REL_PATH}, ${FieldConst.ID}
       LIMIT ?
    """
    (sql, List(entryId, repositoryId) ++ after.toList.flatMap((relPath, id) => List(relPath, id)) :+ limit)

  override def filesOf(entryId: String, after: Option[(String, String)], limit: Int): List[ExternalHistoryFile] =
    val (sql, values) = filesStatement(entryId, after, limit)
    manyBySqlQuery(sql, values).map(fileOf(_))

  // By `external_history_file_01`, and each place by its key
  override def recoverableFilesOf(entryId: String): List[ExternalHistoryFile] =
    val R = FieldConst.RecoverableAsset
    val sql = s"""
      SELECT f.*
        FROM $FILES f
        JOIN recoverable_asset r
          ON r.${FieldConst.REPO_ID} = f.${FieldConst.REPO_ID}
         AND r.${R.ASSET_ID} = f.${F.ASSET_ID}
       WHERE f.${F.ENTRY_ID} = ?
         AND f.${FieldConst.REPO_ID} = ?
    """
    manyBySqlQuery(sql, List(entryId, repositoryId)).map(fileOf(_))

  // The columns of a file under names of their own, beside those of its entry
  private val NAMED = "file_"

  /** The statement of [[naming]]: the files by `external_history_file_02`, each with its entry by its key */
  def namingStatement(assetIds: Set[String], besides: String): (String, List[Any]) =
    val columns = List(FieldConst.ID, F.ENTRY_ID, F.REL_PATH, F.ASSET_ID, F.REASON, F.PARAMS, FieldConst.CREATED_AT)
    val sql = s"""
      SELECT ${columns.map(column => s"f.$column AS $NAMED$column").mkString(", ")}, e.*
        FROM $FILES f
        JOIN $tableName e
          ON e.${FieldConst.REPO_ID} = f.${FieldConst.REPO_ID}
         AND e.${FieldConst.ID} = f.${F.ENTRY_ID}
       WHERE f.${FieldConst.REPO_ID} = ?
         AND f.${F.ASSET_ID} $inIdSet
         AND f.${F.ENTRY_ID} <> ?
    """
    (sql, List(repositoryId, idSet(assetIds), besides))

  override def naming(assetIds: Set[String], besides: String): List[(ExternalHistoryFile, ExternalHistoryEntry)] =
    if assetIds.isEmpty then return Nil

    val (sql, values) = namingStatement(assetIds, besides)
    manyBySqlQuery(sql, values).map(rec => (fileOf(rec, NAMED), makeModel(rec)))

  // The entries old enough, by `external_history_01`, but each where a file of it is of a Recoverable asset (by
  // `external_history_file_01`, then the asset's row of `recoverable_asset` by its key) or, for a deletion, where its External
  // folder has one (by `recoverable_asset_01`). The files go by the cascade. It locks the entries in the order of its scan, not in
  // ID order first as a delete of several rows should (**Lock order**): nothing else locks an entry so old, as the one writer that
  // adds to an entry written before, the returns of a scan, adds to the entry that the scan opened, and two prunes never run at
  // once, the one at the start coming before the daily job's first
  override def prune(before: OffsetDateTime): Int =
    val R = FieldConst.RecoverableAsset
    val sql = s"""
      DELETE FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.CREATED_AT} < ?
         AND NOT EXISTS (SELECT 1
                           FROM $FILES f
                           JOIN recoverable_asset r
                             ON r.${FieldConst.REPO_ID} = f.${FieldConst.REPO_ID} AND r.${R.ASSET_ID} = f.${F.ASSET_ID}
                          WHERE f.${FieldConst.REPO_ID} = ?
                            AND f.${F.ENTRY_ID} = $tableName.${FieldConst.ID})
         AND NOT (${H.KIND} = ?
                  AND EXISTS (SELECT 1
                                FROM recoverable_asset r
                               WHERE r.${FieldConst.REPO_ID} = ?
                                 AND r.${R.EXTERNAL_FOLDER_ID} = $tableName.${H.EXTERNAL_FOLDER_ID}))
    """

    updateByBySql(
      sql,
      List(repositoryId, nativeUtcTimestamp(before), repositoryId, ExternalHistoryKind.Deleted.dbValue, repositoryId))
