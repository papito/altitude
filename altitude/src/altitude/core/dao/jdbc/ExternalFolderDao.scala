package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.NotFoundException
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.tables.ExternalClosedDirectoryRow
import altitude.core.dao.sql.tables.ExternalFolderRow
import altitude.core.dao.sql.tables.ExternalRemovalRow
import altitude.core.models.ClosedDirectory
import altitude.core.models.ExternalFolder
import altitude.core.models.Removals

abstract class ExternalFolderDao(override val config: Config)
  extends BaseDao[ExternalFolder]
  with ScannedDirectoryDao[ExternalFolder]
  with altitude.core.dao.ExternalFolderDao:

  final override val tableName = "external_folder"

  final override type Row[T[_]] = ExternalFolderRow[T]
  final override protected def table: Table[Row] = ExternalFolderRow

  private val F = FieldConst.ExternalFolder

  // Two tables of what the scans keep of an External folder beside its row, which are written through it alone
  private val CLOSED = "external_closed_directory"
  private val D = FieldConst.ExternalClosedDirectory
  private val REMOVALS = "external_removal"
  private val R = FieldConst.ExternalRemoval

  // Its top folder has the name
  override protected def nameSql: String =
    s"(SELECT f.${FieldConst.Folder.NAME} FROM folder f WHERE f.${FieldConst.ID} = d.${F.FOLDER_ID})"
  // `removed_at` is set exactly while `is_removed` is, by a CHECK
  override protected def removedAtSql: String = s"d.${F.REMOVED_AT}"
  override protected def isPurgedSql: String = s"d.${F.IS_PURGED}"

  override protected def toModel(row: ExternalFolderRow[Sc]): ExternalFolder =
    ExternalFolder(
      id = Option(row.id),
      folderId = row.folderId,
      path = row.path,
      isPathUnproven = row.isPathUnproven,
      isPaused = row.isPaused,
      accountId = row.accountId,
      statusReason = row.statusReason,
      lastScanAt = row.lastScanAt.map(toLocalDateTime),
      scanNote = row.scanNote,
      heldUpTo = row.heldUpTo.map(toLocalDateTime),
      isRemoved = row.isRemoved,
      removedAt = row.removedAt.map(toLocalDateTime),
      isPurged = row.isPurged,
      createdAt = row.createdAt.map(toLocalDateTime),
      updatedAt = row.updatedAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): ExternalFolder =
    ExternalFolder(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      folderId = rec(F.FOLDER_ID).asInstanceOf[String],
      path = rec(F.PATH).asInstanceOf[String],
      isPathUnproven = getBooleanField(rec(F.IS_PATH_UNPROVEN)),
      isPaused = getBooleanField(rec(F.IS_PAUSED)),
      accountId = rec(F.ACCOUNT_ID).asInstanceOf[String],
      statusReason = Option(rec(F.STATUS_REASON)).map(_.toString),
      lastScanAt = getDateTimeField(rec.get(F.LAST_SCAN_AT)),
      scanNote = Option(rec(F.SCAN_NOTE)).map(_.toString),
      heldUpTo = getDateTimeField(rec.get(F.HELD_UP_TO)),
      isRemoved = getBooleanField(rec(F.IS_REMOVED)),
      removedAt = getDateTimeField(rec.get(F.REMOVED_AT)),
      isPurged = getBooleanField(rec(F.IS_PURGED)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT)),
      updatedAt = getDateTimeField(rec.get(FieldConst.UPDATED_AT))
    )

  override def add(model: ExternalFolder): ExternalFolder =
    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${F.FOLDER_ID}, ${F.PATH}, ${F.IS_PAUSED}, ${F.ACCOUNT_ID})
             VALUES (?, ?, ?, ?, ?, ?)
    """

    val id = model.id.getOrElse(BaseDao.genId)
    addRecord(sql, List(id, repositoryId, model.folderId, model.path, nativeBool(model.isPaused), model.accountId))
    model.copy(id = Some(id))

  override def find(id: String): Option[ExternalFolder] =
    val sql =
      s"SELECT * FROM $tableName WHERE ${FieldConst.ID} = ? AND ${FieldConst.REPO_ID} = ? AND ${F.IS_REMOVED} = FALSE"
    manyBySqlQuery(sql, List(id, repositoryId)).headOption.map(makeModel)

  override def getById(id: String): ExternalFolder = find(id).getOrElse(throw notFound(id))

  override def notFound(id: String): NotFoundException = BaseDao.notFound(tableName, id)

  override def lock(id: String, toDelete: Boolean): Option[ExternalFolder] =
    super.lock(id, toDelete).filter(toDelete || !_.isRemoved)

  override def lockRemoved(id: String): Option[ExternalFolder] = super.lock(id, toDelete = false).filter(_.isRemoved)

  override def all(): List[ExternalFolder] = byRemoved(isRemoved = false)

  override def removed(): List[ExternalFolder] = byRemoved(isRemoved = true)

  override def findRemoved(id: String): Option[ExternalFolder] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.ID} = ? AND ${FieldConst.REPO_ID} = ? AND ${F.IS_REMOVED} = TRUE"
    manyBySqlQuery(sql, List(id, repositoryId)).headOption.map(makeModel)

  private def byRemoved(isRemoved: Boolean): List[ExternalFolder] =
    val flag = if isRemoved then "TRUE" else "FALSE"
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${F.IS_REMOVED} = $flag ORDER BY ${F.PATH}"
    manyBySqlQuery(sql, List(repositoryId)).map(makeModel)

  override def cleared(latestEnded: LocalDateTime): List[String] =
    val sql = s"SELECT d.${FieldConst.ID} FROM $tableName d WHERE $isClearedSql"
    manyBySqlQuery(sql, List(repositoryId, nativeUtcTimestamp(latestEnded.atOffset(ZoneOffset.UTC))))
      .map(_(FieldConst.ID).toString)

  override def isCleared(id: String, latestEnded: LocalDateTime): Boolean =
    val sql = s"SELECT d.${FieldConst.ID} FROM $tableName d WHERE $isClearedSql AND d.${FieldConst.ID} = ?"
    manyBySqlQuery(sql, List(repositoryId, nativeUtcTimestamp(latestEnded.atOffset(ZoneOffset.UTC)), id)).nonEmpty

  // Of the row `d`, by `asset_external` and `import_06`: the context repository and the latest end are its parameters
  private def isClearedSql: String = s"""
         d.${FieldConst.REPO_ID} = ?
     AND d.${F.IS_REMOVED} = TRUE
     AND (d.${F.IS_PURGED} = TRUE OR d.${F.REMOVED_AT} <= ?)
     AND NOT EXISTS (SELECT 1 FROM asset a WHERE a.${FieldConst.Asset.EXTERNAL_FOLDER_ID} = d.${FieldConst.ID})
     AND NOT EXISTS (
           SELECT 1 FROM import i
            WHERE i.${FieldConst.Import.EXTERNAL_FOLDER_ID} = d.${FieldConst.ID}
              AND i.${FieldConst.Import.CLOSED_AT} IS NULL)
  """

  // The right-hand sides read the row as it is before this update, so the path compared is the one it had
  override def update(externalFolder: ExternalFolder): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.PATH} = ?, ${F.IS_PATH_UNPROVEN} = CASE WHEN ${F.PATH} = ? THEN ${F.IS_PATH_UNPROVEN} ELSE TRUE END,
             ${F.ACCOUNT_ID} = ?, ${F.STATUS_REASON} = NULL, ${F.SCAN_NOTE} = NULL
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    import externalFolder.path
    updateByBySql(sql, List(path, path, externalFolder.accountId, externalFolder.persistedId, repositoryId))

  override def setPathProven(id: String, path: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.IS_PATH_UNPROVEN} = FALSE
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${F.PATH} = ?
         AND ${F.IS_PATH_UNPROVEN} = TRUE
    """

    updateByBySql(sql, List(id, repositoryId, path))

  override def setRemoved(id: String, at: OffsetDateTime): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.IS_REMOVED} = TRUE, ${F.REMOVED_AT} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${F.IS_REMOVED} = FALSE
    """

    updateByBySql(sql, List(nativeUtcTimestamp(at), id, repositoryId))

  override def setPurged(id: String): Int = set(id, F.IS_PURGED, nativeBool(true))

  override def setRestored(id: String, accountId: String, isPaused: Boolean, statusReason: Option[String]): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.IS_REMOVED} = FALSE, ${F.REMOVED_AT} = NULL, ${F.ACCOUNT_ID} = ?, ${F.IS_PAUSED} = ?, ${F.STATUS_REASON} = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${F.IS_REMOVED} = TRUE
         AND ${F.IS_PURGED} = FALSE
    """

    updateByBySql(sql, List(accountId, nativeBool(isPaused), statusReason.orNull, id, repositoryId))

  override def scanned(id: String, at: OffsetDateTime, statusReason: Option[String], scanNote: Option[String]): Int =
    scannedWith(id, at, statusReason, F.SCAN_NOTE -> scanNote.orNull)

  override def setHeld(id: String, upTo: Option[OffsetDateTime]): Int =
    set(id, F.HELD_UP_TO, upTo.map(nativeUtcTimestamp).orNull)

  override def settled(id: String, path: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.HELD_UP_TO} = NULL,
             ${F.IS_PATH_UNPROVEN} = CASE WHEN ${F.PATH} = ? THEN FALSE ELSE ${F.IS_PATH_UNPROVEN} END
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
    """

    updateByBySql(sql, List(path, id, repositoryId))

  // By `external_closed_directory_01`
  override def closedDirectories(id: String): List[ClosedDirectory] =
    import dialect.*
    val rows =
      ExternalClosedDirectoryRow.select.filter(row => row.repositoryId === repositoryId && row.externalFolderId === id)
    Db.read(dialect)(_.run(rows))
      .map(row => ClosedDirectory(row.relPath, row.look, toLocalDateTime(row.foundAt)))
      .toList

  override def setClosedDirectories(id: String, directories: List[ClosedDirectory]): Unit =
    updateByBySql(s"DELETE FROM $CLOSED WHERE ${FieldConst.REPO_ID} = ? AND ${D.EXTERNAL_FOLDER_ID} = ?", List(repositoryId, id))
    val sql = s"""
      INSERT INTO $CLOSED (${FieldConst.REPO_ID}, ${D.EXTERNAL_FOLDER_ID}, ${D.REL_PATH}, ${D.LOOK}, ${D.FOUND_AT})
           VALUES (?, ?, ?, ?, ?)
    """
    batchBySql(
      sql,
      directories.map(
        one => List(repositoryId, id, one.relPath, one.look, nativeUtcTimestamp(one.foundAt.atOffset(ZoneOffset.UTC))))
    ): Unit

  // By `external_removal_01`. They are few: one a scan at most, and none older than a day once another is added
  override def removalsSince(id: String, since: OffsetDateTime): Removals =
    import dialect.*
    val rows = ExternalRemovalRow.select.filter(row => row.repositoryId === repositoryId && row.externalFolderId === id)
    val removals = Db.read(dialect)(_.run(rows)).filter(_.removedAt.isAfter(since))
    Removals(
      assets = removals.map(_.assets).sum,
      files = removals.map(_.files).sum,
      lostSince = removals.map(removal => toLocalDateTime(removal.lostAt)).minOption)

  override def addRemoval(id: String, removal: Removals, at: OffsetDateTime, forgottenBy: OffsetDateTime): Unit =
    updateByBySql(
      s"DELETE FROM $REMOVALS WHERE ${FieldConst.REPO_ID} = ? AND ${R.EXTERNAL_FOLDER_ID} = ? AND ${R.REMOVED_AT} <= ?",
      List(repositoryId, id, nativeUtcTimestamp(forgottenBy))
    )
    val sql = s"""
      INSERT INTO $REMOVALS (${FieldConst.REPO_ID}, ${R.EXTERNAL_FOLDER_ID}, ${R.REMOVED_AT}, ${R.LOST_AT}, ${R.ASSETS}, ${R.FILES})
           SELECT ${FieldConst.REPO_ID}, ${FieldConst.ID}, ?, ?, ?, ?
             FROM $tableName
            WHERE ${FieldConst.REPO_ID} = ?
              AND ${FieldConst.ID} = ?
    """
    val lostAt = removal.lostSince.fold(at)(_.atOffset(ZoneOffset.UTC))
    addRecord(sql, List(nativeUtcTimestamp(at), nativeUtcTimestamp(lostAt), removal.assets, removal.files, repositoryId, id))

  /** Writes the column where it differs; how many rows changed */
  private def set(id: String, column: String, value: Any): Int =
    val sql = s"""
      UPDATE $tableName
         SET $column = ?
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND $column IS DISTINCT FROM ?
    """

    updateByBySql(sql, List(value, id, repositoryId, value))
