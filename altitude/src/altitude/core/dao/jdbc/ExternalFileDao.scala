package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import scalasql.Sc
import scalasql.Table

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.dao.ExternalFileDao.Recoverable
import altitude.core.dao.ExternalFileDao.RemovedFile
import altitude.core.dao.sql.tables.ExternalFileRow
import altitude.core.models.ExternalFile
import altitude.core.models.ExternalFileCounts
import altitude.core.models.ExternalFileState
import altitude.core.models.PerceptualHash
import altitude.core.models.Picture
import altitude.core.models.UnreadableOriginals

abstract class ExternalFileDao(override val config: Config)
  extends BaseDao[ExternalFile]
  with ScannedFileDao[ExternalFile]
  with altitude.core.dao.ExternalFileDao:

  final override val tableName = "external_file"

  final override type Row[T[_]] = ExternalFileRow[T]
  final override protected def table: Table[Row] = ExternalFileRow

  private val F = FieldConst.ExternalFile

  override protected def directoryColumn: String = F.EXTERNAL_FOLDER_ID
  override protected def seenColumn: String = F.FOUND_AT
  override protected def retryState: String = ExternalFileState.Retry.dbValue
  override protected def parkedState: String = ExternalFileState.Parked.dbValue

  override protected def ownColumns: List[(String, ExternalFile => Any)] = List(F.VOLUME -> (_.volume.orNull))

  // An asset's original stays one, with the checksum of the content the asset was made from, stamped with when it first changed
  // (`external_file_03`): one that had changed before keeps its own. It keeps the volume its asset was made on, as it may be
  // another file only because another volume is there. Any other file is a new one, on the volume it is on now. The row says
  // which it is: a completion may have linked it since the scan read the memory. Either is there
  override protected def changedFile: String = s"""
    ${F.STATE} = CASE WHEN ${F.ASSET_ID} IS NULL THEN '${ExternalFileState.Seen.dbValue}'
                      ELSE '${ExternalFileState.Changed.dbValue}' END,
    ${F.CHECKSUM} = CASE WHEN ${F.ASSET_ID} IS NULL THEN NULL ELSE ${F.CHECKSUM} END,
    ${F.CHANGED_AT} = CASE WHEN ${F.ASSET_ID} IS NULL THEN ${F.CHANGED_AT} ELSE COALESCE(${F.CHANGED_AT}, ?) END,
    ${F.VOLUME} = CASE WHEN ${F.ASSET_ID} IS NULL THEN ? ELSE ${F.VOLUME} END,
    ${F.NEW_CHECKSUM} = NULL,
    ${F.IS_SAME_PICTURE} = NULL,
    $thereAgain
  """

  override protected def changedValues(file: ExternalFile, seen: Any): List[Any] = List(seen, file.volume.orNull)

  // What is no longer so of a file that is found again
  private def thereAgain: String = s"${F.GONE_AT} = NULL, ${F.MAYBE_SEEN_AT} = NULL"

  // What is no longer so of an original that is as its asset was made from it
  private def asItWas: String = s"${F.CHANGED_AT} = NULL, ${F.ACCEPTED_CHECKSUM} = NULL"

  override protected def toModel(row: ExternalFileRow[Sc]): ExternalFile =
    ExternalFile(
      id = Option(row.id),
      externalFolderId = row.externalFolderId,
      relPath = row.relPath,
      sizeBytes = row.sizeBytes,
      modifiedAt = row.modifiedAt,
      foundAt = Some(toLocalDateTime(row.foundAt)),
      goneAt = row.goneAt.map(toLocalDateTime),
      maybeSeenAt = row.maybeSeenAt.map(toLocalDateTime),
      changedAt = row.changedAt.map(toLocalDateTime),
      volume = row.volume,
      checksum = row.checksum,
      newChecksum = row.newChecksum,
      isSamePicture = row.isSamePicture,
      acceptedChecksum = row.acceptedChecksum,
      refreshBeganAt = row.refreshBeganAt.map(toLocalDateTime),
      state = ExternalFileState.fromDbValue(row.state),
      attempts = row.attempts,
      assetId = row.assetId,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): ExternalFile =
    ExternalFile(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      externalFolderId = rec(F.EXTERNAL_FOLDER_ID).asInstanceOf[String],
      relPath = rec(F.REL_PATH).asInstanceOf[String],
      sizeBytes = getLongField(rec(F.SIZE_BYTES)).get,
      modifiedAt = getLongField(rec(F.MODIFIED_AT)).get,
      foundAt = getDateTimeField(rec.get(F.FOUND_AT)),
      goneAt = getDateTimeField(rec.get(F.GONE_AT)),
      maybeSeenAt = getDateTimeField(rec.get(F.MAYBE_SEEN_AT)),
      changedAt = getDateTimeField(rec.get(F.CHANGED_AT)),
      volume = Option(rec(F.VOLUME)).map(_.toString),
      checksum = Option(rec(F.CHECKSUM)).map(_.toString),
      newChecksum = Option(rec(F.NEW_CHECKSUM)).map(_.toString),
      isSamePicture = Option(rec(F.IS_SAME_PICTURE)).map(getBooleanField),
      acceptedChecksum = Option(rec(F.ACCEPTED_CHECKSUM)).map(_.toString),
      refreshBeganAt = getDateTimeField(rec.get(F.REFRESH_BEGAN_AT)),
      state = ExternalFileState.fromDbValue(rec(F.STATE).asInstanceOf[String]),
      attempts = getIntField(rec(F.ATTEMPTS)),
      assetId = Option(rec(F.ASSET_ID)).map(_.toString),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  // By `external_file_02`
  override def ofAsset(assetId: String): Option[ExternalFile] =
    val sql = s"SELECT * FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${F.ASSET_ID} = ?"
    manyBySqlQuery(sql, List(repositoryId, assetId)).headOption.map(makeModel)

  // By `external_file_02`
  override def asTheyWere(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty

    val sql = s"""
      SELECT ${F.ASSET_ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.ASSET_ID} IS NOT NULL
         AND ${F.ASSET_ID} $inIdSet
         AND ${F.STATE} = ?
         AND ${F.GONE_AT} IS NULL
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds), ExternalFileState.Indexed.dbValue)).map(_(F.ASSET_ID).toString).toSet

  // By `external_file_02`. `ExternalFolder.isUnavailable` as SQL
  override def unreadableOf(assetIds: Set[String]): UnreadableOriginals =
    if assetIds.isEmpty then return UnreadableOriginals()

    val D = FieldConst.ExternalFolder
    val isUnavailable = s"d.${D.IS_PAUSED} = FALSE AND d.${D.STATUS_REASON} IS NOT NULL"
    val sql = s"""
      SELECT f.${F.ASSET_ID}, f.${F.EXTERNAL_FOLDER_ID}, f.${F.GONE_AT},
             CASE WHEN $isUnavailable THEN 1 ELSE 0 END AS is_unavailable
        FROM $tableName f
        JOIN external_folder d ON d.${FieldConst.ID} = f.${F.EXTERNAL_FOLDER_ID}
       WHERE f.${FieldConst.REPO_ID} = ?
         AND f.${F.ASSET_ID} IS NOT NULL
         AND f.${F.ASSET_ID} $inIdSet
         AND (f.${F.GONE_AT} IS NOT NULL OR $isUnavailable)
    """
    val unreadable = manyBySqlQuery(sql, List(repositoryId, idSet(assetIds)))
    UnreadableOriginals(
      gone = unreadable.filter(_(F.GONE_AT) != null).map(_(F.ASSET_ID).toString).toSet,
      unavailable = unreadable.filter(rec => getIntField(rec("is_unavailable")) == 1).map(_(F.EXTERNAL_FOLDER_ID).toString).toSet
    )

  // The memory first, then by `recoverable_asset_01`
  override def hasOriginals(externalFolderId: String): Boolean =
    val sql = s"""
      SELECT 1
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.ASSET_ID} IS NOT NULL
       LIMIT 1
    """

    manyBySqlQuery(sql, List(repositoryId, externalFolderId)).nonEmpty || hasRecoverable(externalFolderId)

  override def setIndexed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0, ${F.CHECKSUM} = ?, ${F.ASSET_ID} = ?
      $asIs
         AND ${F.ASSET_ID} IS NULL
    """

    updateByBySql(
      sql,
      List(ExternalFileState.Indexed.dbValue, checksum, assetId)
        ++ valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt))

  override def setState(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      state: ExternalFileState,
      checksum: Option[String]): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0, ${F.CHECKSUM} = ?
      $asIs
         AND ${F.ASSET_ID} IS NULL
    """

    updateByBySql(sql, List(state.dbValue, checksum.orNull) ++ valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt))

  override def clockWasSetBack(externalFolderId: String, now: OffsetDateTime): Int =
    val stamps = List(F.FOUND_AT, F.GONE_AT, F.MAYBE_SEEN_AT, F.CHANGED_AT)
    val sql = s"""
      UPDATE $tableName
         SET ${stamps.map(stamp => s"$stamp = CASE WHEN $stamp > ? THEN ? ELSE $stamp END").mkString(", ")}
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND (${stamps.map(stamp => s"$stamp > ?").mkString(" OR ")})
    """
    val at = nativeUtcTimestamp(now)
    updateByBySql(sql, stamps.flatMap(_ => List(at, at)) ::: List(repositoryId, externalFolderId) ::: stamps.map(_ => at))

  // By `external_file_01`
  override def countsOf(externalFolderId: String): ExternalFileCounts =
    val sql = s"""
      SELECT CASE WHEN ${F.GONE_AT} IS NOT NULL THEN '${ExternalFileState.Gone.dbValue}'
                  WHEN $isGivenUp THEN '${ExternalFileState.Parked.dbValue}'
                  ELSE ${F.STATE} END AS kind,
             COUNT(*) AS files
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
       GROUP BY kind
    """
    ExternalFileCounts(manyBySqlQuery(sql, List(repositoryId, externalFolderId)).map {
      rec => ExternalFileState.fromDbValue(rec("kind").toString) -> getIntField(rec("files"))
    }.toMap)

  // `ExternalFile.isGivenUp` as SQL
  private def isGivenUp: String =
    s"${F.STATE} = '${ExternalFileState.Changed.dbValue}' AND ${F.ATTEMPTS} >= ${Const.ExternalFolder.MAX_ATTEMPTS}"

  // By `external_file_03`
  override def rereadFailed(externalFolderId: String): Int =
    val failed = List(ExternalFileState.Final, ExternalFileState.Retry, ExternalFileState.Parked)
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = CASE WHEN ${F.ASSET_ID} IS NULL THEN '${ExternalFileState.Seen.dbValue}' ELSE ${F.STATE} END,
             ${F.ATTEMPTS} = 0
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.STATE} <> '${ExternalFileState.Indexed.dbValue}'
         AND (${F.STATE} IN (${failed.map(state => s"'${state.dbValue}'").mkString(", ")}) OR $isGivenUp)
    """
    updateByBySql(sql, List(repositoryId, externalFolderId))

  // Streamed straight into the set, as `memoryOf` is into its map
  override def pathsOf(externalFolderId: String): Set[String] =
    val sql = s"SELECT ${F.REL_PATH} FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${F.EXTERNAL_FOLDER_ID} = ?"
    val paths = Set.newBuilder[String]
    foreachBySqlQuery(sql, List(repositoryId, externalFolderId))(rec => paths += rec(F.REL_PATH).toString): Unit
    paths.result()

  // By `external_file_03`, and `asset_01` for each duplicate
  override def rereadFreed(externalFolderId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.STATE} = ?
         AND ${F.STATE} <> '${ExternalFileState.Indexed.dbValue}'
         AND NOT EXISTS (
               SELECT 1
                 FROM asset a
                WHERE a.${FieldConst.REPO_ID} = $tableName.${FieldConst.REPO_ID}
                  AND a.${FieldConst.Asset.CHECKSUM} = $tableName.${F.CHECKSUM}
                  AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE)
    """

    updateByBySql(sql, List(ExternalFileState.Seen.dbValue, repositoryId, externalFolderId, ExternalFileState.Duplicate.dbValue))

  // Each original by its asset (`external_file_02`). It keeps its checksum, of the content that its asset was made from
  override def setDuplicates(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0, ${F.ASSET_ID} = NULL, ${F.NEW_CHECKSUM} = NULL, ${F.IS_SAME_PICTURE} = NULL,
             ${F.CHANGED_AT} = NULL, ${F.ACCEPTED_CHECKSUM} = NULL, ${F.REFRESH_BEGAN_AT} = NULL
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.ASSET_ID} $inIdSet
    """
    updateByBySql(sql, List(ExternalFileState.Duplicate.dbValue, repositoryId, idSet(assetIds)))

  /**
   * Writes the files of the External folder at the paths, where `condition` holds of them. The paths are bound as one set
   * parameter, as a set of IDs is (`inIdSet`), however many a scan finds gone.
   */
  private def updateAt(externalFolderId: String, relPaths: Set[String])(assignments: String, condition: String = "TRUE")(
      values: Any*): Int =
    if relPaths.isEmpty then return 0

    val sql = s"""
      UPDATE $tableName
         SET $assignments
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.REL_PATH} $inIdSet
         AND $condition
    """

    updateByBySql(sql, values.toList ++ List(repositoryId, externalFolderId, idSet(relPaths)))

  override def wentAway(externalFolderId: String, relPaths: Set[String], at: OffsetDateTime): Int =
    updateAt(externalFolderId, relPaths)(s"${F.GONE_AT} = ?", s"${F.GONE_AT} IS NULL")(nativeUtcTimestamp(at))

  override def maybeSeen(externalFolderId: String, relPaths: Set[String], at: OffsetDateTime): Int =
    updateAt(externalFolderId, relPaths)(s"${F.MAYBE_SEEN_AT} = ?", s"${F.GONE_AT} IS NOT NULL")(nativeUtcTimestamp(at))

  // One statement for each volume that files are on now, and one for the files back on the volume they were on. A file that is
  // not back is left as it is by all but its volume
  override def foundAgain(
      externalFolderId: String,
      back: Set[String],
      volumes: Map[String, Option[String]],
      at: OffsetDateTime): Int =
    val wasGone = s"${F.GONE_AT} IS NOT NULL"
    val indexed = ExternalFileState.Indexed.dbValue
    val again = List(
      s"${F.GONE_AT} = NULL",
      s"${F.MAYBE_SEEN_AT} = CASE WHEN $wasGone THEN NULL ELSE ${F.MAYBE_SEEN_AT} END",
      s"${F.FOUND_AT} = CASE WHEN $wasGone THEN ? ELSE ${F.FOUND_AT} END",
      s"${F.STATE} = CASE WHEN $wasGone AND ${F.STATE} = '${ExternalFileState.Gone.dbValue}' THEN '$indexed' ELSE ${F.STATE} END"
    )
    val stamp = nativeUtcTimestamp(at)
    (back ++ volumes.keySet)
      .groupBy(volumes.get)
      .toList
      .map {
        case (None, relPaths) => updateAt(externalFolderId, relPaths)(again.mkString(", "), wasGone)(stamp)
        case (Some(volume), relPaths) =>
          updateAt(externalFolderId, relPaths)((again :+ s"${F.VOLUME} = ?").mkString(", "))(stamp, volume.orNull)
      }
      .sum

  override def lookAgain(externalFolderId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET $thereAgain
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.GONE_AT} IS NOT NULL
         AND NOT EXISTS (
               SELECT 1 FROM external_folder e
                WHERE e.${FieldConst.ID} = ${F.EXTERNAL_FOLDER_ID}
                  AND e.${FieldConst.ExternalFolder.HELD_UP_TO} >= ${F.GONE_AT})
    """

    updateByBySql(sql, List(repositoryId, externalFolderId))

  override def setRead(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      isSamePicture: Boolean): Int =
    val (seen, changed, indexed) =
      (ExternalFileState.Seen.dbValue, ExternalFileState.Changed.dbValue, ExternalFileState.Indexed.dbValue)
    val isOriginal = s"${F.ASSET_ID} IS NOT NULL"
    // Not where a refresh was cut off as it wrote: what the store has of the asset may be of another content then
    val isAsItWas = s"$isOriginal AND ${F.CHECKSUM} = ? AND ${F.REFRESH_BEGAN_AT} IS NULL"
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = CASE WHEN $isAsItWas THEN '$indexed' ELSE ${F.STATE} END,
             ${F.ATTEMPTS} = CASE WHEN $isAsItWas THEN 0 ELSE ${F.ATTEMPTS} END,
             ${F.CHANGED_AT} = CASE WHEN $isAsItWas THEN NULL ELSE ${F.CHANGED_AT} END,
             ${F.ACCEPTED_CHECKSUM} = CASE WHEN $isAsItWas THEN NULL ELSE ${F.ACCEPTED_CHECKSUM} END,
             ${F.NEW_CHECKSUM} = CASE WHEN $isOriginal AND NOT ($isAsItWas) THEN ? ELSE NULL END,
             ${F.IS_SAME_PICTURE} = CASE WHEN $isOriginal AND NOT ($isAsItWas) THEN ? ELSE NULL END,
             ${F.CHECKSUM} = CASE WHEN $isOriginal THEN ${F.CHECKSUM} ELSE ? END
      $asIs
         AND ${F.STATE} IN ('$seen', '$changed', '${ExternalFileState.Retry.dbValue}', '${ExternalFileState.Parked.dbValue}')
    """

    updateByBySql(
      sql,
      List(checksum, checksum, checksum, checksum, checksum, checksum, checksum, nativeBool(isSamePicture), checksum)
        ++ valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt)
    )

  // One that changed, with this content and as it was read, and the original of this asset still
  private def isToRefresh: String = s"""
      $asIs
         AND ${F.STATE} = '${ExternalFileState.Changed.dbValue}'
         AND ${F.ASSET_ID} = ?
         AND ${F.NEW_CHECKSUM} = ?
  """

  override def refreshBegins(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String,
      at: OffsetDateTime): Int =
    updateByBySql(
      s"UPDATE $tableName SET ${F.REFRESH_BEGAN_AT} = ? $isToRefresh",
      nativeUtcTimestamp(at) :: valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt) ::: List(assetId, checksum)
    )

  override def setRefreshed(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      assetId: String): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = '${ExternalFileState.Indexed.dbValue}', ${F.ATTEMPTS} = 0, ${F.CHECKSUM} = ?,
             ${F.NEW_CHECKSUM} = NULL, ${F.IS_SAME_PICTURE} = NULL, ${F.REFRESH_BEGAN_AT} = NULL, $asItWas
      $isToRefresh
    """

    updateByBySql(sql, checksum :: valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt) ::: List(assetId, checksum))

  // The right-hand side reads the row as it is before this update
  override def refreshFailed(externalFolderId: String, relPath: String, sizeBytes: Long, modifiedAt: Long, attempts: Int): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.ATTEMPTS} = ${F.ATTEMPTS} + ?
      $asIs
         AND ${F.STATE} = '${ExternalFileState.Changed.dbValue}'
    """

    updateByBySql(sql, attempts :: valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt))

  override def accept(ids: Set[String]): Int =
    if ids.isEmpty then return 0

    val sql = s"""
      UPDATE $tableName
         SET ${F.ACCEPTED_CHECKSUM} = ${F.NEW_CHECKSUM}
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
         AND ${F.STATE} = '${ExternalFileState.Changed.dbValue}'
         AND ${F.NEW_CHECKSUM} IS NOT NULL
    """
    updateByBySql(sql, List(repositoryId, idSet(ids)))

  // Only one whose file was its asset's original to the last: one that had changed stays so, for its content to be told once the
  // file is back
  override def hold(externalFolderId: String, upTo: OffsetDateTime): Int =
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${F.STATE} = ?
         AND ${F.GONE_AT} <= ?
    """

    updateByBySql(
      sql,
      List(
        ExternalFileState.Gone.dbValue,
        repositoryId,
        externalFolderId,
        ExternalFileState.Indexed.dbValue,
        nativeUtcTimestamp(upTo)))

  // An asset has one file at most (`external_file_02`), also while two files change places, so each lets go of its asset first
  override def relink(files: Seq[ExternalFile]): Unit =
    if files.nonEmpty then
      val let = s"""
        UPDATE $tableName
           SET ${F.ASSET_ID} = NULL, ${F.STATE} = ?
         WHERE ${FieldConst.REPO_ID} = ?
           AND ${FieldConst.ID} $inIdSet
      """
      updateByBySql(let, List(ExternalFileState.Seen.dbValue, repositoryId, idSet(files.map(_.persistedId).toSet))): Unit

      def instant(at: Option[java.time.LocalDateTime]): Any = at.map(_.atOffset(ZoneOffset.UTC)).map(nativeUtcTimestamp).orNull
      val columns = List[(String, ExternalFile => Any)](
        F.SIZE_BYTES -> (_.sizeBytes),
        F.MODIFIED_AT -> (_.modifiedAt),
        F.FOUND_AT -> (file => instant(file.foundAt)),
        F.GONE_AT -> (file => instant(file.goneAt)),
        F.MAYBE_SEEN_AT -> (file => instant(file.maybeSeenAt)),
        F.CHANGED_AT -> (file => instant(file.changedAt)),
        F.VOLUME -> (_.volume.orNull),
        F.CHECKSUM -> (_.checksum.orNull),
        F.NEW_CHECKSUM -> (_.newChecksum.orNull),
        F.IS_SAME_PICTURE -> (_.isSamePicture.map(nativeBool).orNull),
        F.ACCEPTED_CHECKSUM -> (_.acceptedChecksum.orNull),
        F.REFRESH_BEGAN_AT -> (file => instant(file.refreshBeganAt)),
        F.STATE -> (_.state.dbValue),
        F.ATTEMPTS -> (_.attempts),
        F.ASSET_ID -> (_.assetId.orNull),
        FieldConst.CREATED_AT -> (file => instant(file.createdAt))
      )
      val link = s"""
        UPDATE $tableName
           SET ${columns.map(column => s"${column._1} = ?").mkString(", ")}
         WHERE ${FieldConst.REPO_ID} = ?
           AND ${FieldConst.ID} = ?
      """
      batchBySql(link, files.map(file => columns.map(_._2(file)) ++ List(repositoryId, file.persistedId))): Unit

  override def forget(ids: Set[String]): Int =
    if ids.isEmpty then return 0

    val sql = s"DELETE FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet"
    updateByBySql(sql, List(repositoryId, idSet(ids)))

  // Each original by its asset (`external_file_02`)
  override def keepPlaces(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val R = FieldConst.RecoverableAsset
    val sql = s"""
      INSERT INTO recoverable_asset
             (${FieldConst.REPO_ID}, ${R.ASSET_ID}, ${R.EXTERNAL_FOLDER_ID}, ${R.REL_PATH}, ${R.SIZE_BYTES}, ${R.VOLUME})
      SELECT ${FieldConst.REPO_ID}, ${F.ASSET_ID}, ${F.EXTERNAL_FOLDER_ID}, ${F.REL_PATH}, ${F.SIZE_BYTES}, ${F.VOLUME}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${F.ASSET_ID} $inIdSet
    """
    updateByBySql(sql, List(repositoryId, idSet(assetIds)))

  override def dropPlaces(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val R = FieldConst.RecoverableAsset
    updateByBySql(
      s"DELETE FROM recoverable_asset WHERE ${FieldConst.REPO_ID} = ? AND ${R.ASSET_ID} $inIdSet",
      List(repositoryId, idSet(assetIds)))

  override def placesOf(assetIds: Set[String]): Map[String, String] =
    if assetIds.isEmpty then return Map.empty

    val R = FieldConst.RecoverableAsset
    val sql = s"""
      SELECT ${R.ASSET_ID}, ${R.REL_PATH}
        FROM recoverable_asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${R.ASSET_ID} $inIdSet
    """
    val places = Map.newBuilder[String, String]
    foreachBySqlQuery(sql, List(repositoryId, idSet(assetIds)))(
      rec => places += rec(R.ASSET_ID).toString -> rec(R.REL_PATH).toString): Unit
    places.result()

  // What a scan wrote of it otherwise stays: where it was found, and since when
  override def setReturned(
      externalFolderId: String,
      relPath: String,
      sizeBytes: Long,
      modifiedAt: Long,
      checksum: String,
      newChecksum: Option[String],
      assetId: String,
      at: OffsetDateTime): Int =
    val state = if newChecksum.isDefined then ExternalFileState.Changed else ExternalFileState.Indexed
    val sql = s"""
      UPDATE $tableName
         SET ${F.STATE} = ?, ${F.ATTEMPTS} = 0, ${F.CHECKSUM} = ?, ${F.NEW_CHECKSUM} = ?, ${F.IS_SAME_PICTURE} = ?,
             ${F.CHANGED_AT} = ?, ${F.ACCEPTED_CHECKSUM} = NULL, ${F.REFRESH_BEGAN_AT} = NULL, ${F.ASSET_ID} = ?
      $asIs
         AND ${F.ASSET_ID} IS NULL
    """

    updateByBySql(
      sql,
      List(
        state.dbValue,
        checksum,
        newChecksum.orNull,
        newChecksum.map(_ => nativeBool(true)).orNull,
        newChecksum.map(_ => nativeUtcTimestamp(at)).orNull,
        assetId) ++ valuesOfAsIs(externalFolderId, relPath, sizeBytes, modifiedAt)
    )

  // By `recoverable_asset_01` alone, so it reads no row of an External folder that has none, however many assets it has
  override def hasRecoverable(externalFolderId: String): Boolean =
    val R = FieldConst.RecoverableAsset
    val sql = s"""
      SELECT 1
        FROM recoverable_asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${R.EXTERNAL_FOLDER_ID} = ?
       LIMIT 1
    """
    manyBySqlQuery(sql, List(repositoryId, externalFolderId)).nonEmpty

  // By `external_file_01`, and each asset by its key. Streamed into the set, as a deleted External folder may have as many as its
  // directory had files
  override def recoverableRemembered(externalFolderId: String): Set[String] =
    val sql = s"""
      SELECT f.${F.ASSET_ID}
        FROM $tableName f
        JOIN asset a
          ON a.${FieldConst.ID} = f.${F.ASSET_ID}
         AND a.${FieldConst.REPO_ID} = f.${FieldConst.REPO_ID}
       WHERE f.${FieldConst.REPO_ID} = ?
         AND f.${F.EXTERNAL_FOLDER_ID} = ?
         AND f.${F.ASSET_ID} IS NOT NULL
         AND a.${FieldConst.Asset.IS_RECOVERABLE} = TRUE
    """
    val ids = Set.newBuilder[String]
    foreachBySqlQuery(sql, List(repositoryId, externalFolderId))(rec => ids += rec(F.ASSET_ID).toString): Unit
    ids.result()

  // By `recoverable_asset_01`, and each asset by its key. Streamed into the list, as there may be as many as a removal took
  override def recoverableOf(externalFolderId: String): List[Recoverable] =
    val R = FieldConst.RecoverableAsset
    val A = FieldConst.Asset
    val sql = s"""
      SELECT a.${FieldConst.ID}, a.${A.CHECKSUM}, a.${A.FILENAME}, a.${FieldConst.AssetType.MEDIA_TYPE},
             a.${A.WIDTH}, a.${A.HEIGHT}, a.${A.DURATION_MS}, a.${A.PERCEPTUAL_HASH}
        FROM recoverable_asset r
        JOIN asset a
          ON a.${FieldConst.ID} = r.${R.ASSET_ID}
         AND a.${FieldConst.REPO_ID} = r.${FieldConst.REPO_ID}
       WHERE r.${FieldConst.REPO_ID} = ?
         AND r.${R.EXTERNAL_FOLDER_ID} = ?
    """
    collectBySqlQuery(sql, List(repositoryId, externalFolderId)) {
      rec =>
        val picture = Picture(
          assetId = rec(FieldConst.ID).toString,
          mediaType = rec(FieldConst.AssetType.MEDIA_TYPE).toString,
          width = getIntField(rec(A.WIDTH)),
          height = getIntField(rec(A.HEIGHT)),
          durationMs = getLongField(rec(A.DURATION_MS)),
          perceptualHash = getLongField(rec(A.PERCEPTUAL_HASH)).map(PerceptualHash(_))
        )
        Some(Recoverable(rec(A.CHECKSUM).toString, rec(A.FILENAME).toString, picture))
    }.kept

  // By `recoverable_asset_01`, and each asset by its key. Streamed into the list, as a deleted External folder may have as many as
  // its directory had files
  // By `recoverable_asset_01`, or by its key among the IDs, and each asset by its key
  override def removedBy(externalFolderId: String, at: LocalDateTime, among: Option[Set[String]]): List[RemovedFile] =
    if among.exists(_.isEmpty) then return Nil

    val R = FieldConst.RecoverableAsset
    val A = FieldConst.Asset
    val sql = s"""
      SELECT r.${R.ASSET_ID}, r.${R.REL_PATH}, r.${R.SIZE_BYTES}, r.${R.VOLUME}, a.${A.RECYCLED_AT}, a.${A.CHECKSUM},
             a.${A.SIZE_BYTES} AS content_size, a.${A.FILENAME}
        FROM recoverable_asset r
        JOIN asset a
          ON a.${FieldConst.ID} = r.${R.ASSET_ID}
         AND a.${FieldConst.REPO_ID} = r.${FieldConst.REPO_ID}
       WHERE r.${FieldConst.REPO_ID} = ?
         AND r.${R.EXTERNAL_FOLDER_ID} = ?
         AND a.${A.IS_RECOVERABLE} = TRUE
         AND a.${A.RECYCLED_AT} <= ?
         ${if among.isDefined then s"AND r.${R.ASSET_ID} $inIdSet" else ""}
    """
    val values = List(repositoryId, externalFolderId, nativeUtcTimestamp(at.atOffset(ZoneOffset.UTC))) ++ among.map(idSet)
    collectBySqlQuery(sql, values) {
      rec =>
        Some(
          RemovedFile(
            assetId = rec(R.ASSET_ID).toString,
            relPath = rec(R.REL_PATH).toString,
            sizeBytes = getLongField(rec(R.SIZE_BYTES)).get,
            volume = Option(rec(R.VOLUME)).map(_.toString),
            removedAt = getDateTimeField(rec.get(A.RECYCLED_AT)).get,
            checksum = rec(A.CHECKSUM).toString,
            contentSize = getLongField(rec("content_size")).get,
            fileName = rec(A.FILENAME).toString
          ))
    }.kept

  // By `recoverable_asset_01`, or by its key among the IDs, and each asset by its key. Streamed into the map, as a deleted
  // External folder may have as many as its directory had files
  override def removedAt(externalFolderId: String, among: Option[Set[String]]): Map[String, LocalDateTime] =
    if among.exists(_.isEmpty) then return Map.empty

    val R = FieldConst.RecoverableAsset
    val A = FieldConst.Asset
    val sql = s"""
      SELECT r.${R.ASSET_ID}, a.${A.RECYCLED_AT}
        FROM recoverable_asset r
        JOIN asset a
          ON a.${FieldConst.ID} = r.${R.ASSET_ID}
         AND a.${FieldConst.REPO_ID} = r.${FieldConst.REPO_ID}
       WHERE r.${FieldConst.REPO_ID} = ?
         AND r.${R.EXTERNAL_FOLDER_ID} = ?
         AND a.${A.IS_RECOVERABLE} = TRUE
         ${if among.isDefined then s"AND r.${R.ASSET_ID} $inIdSet" else ""}
    """
    val removed = Map.newBuilder[String, LocalDateTime]
    foreachBySqlQuery(sql, List(repositoryId, externalFolderId) ++ among.map(idSet)) {
      rec => removed += rec(R.ASSET_ID).toString -> getDateTimeField(rec.get(A.RECYCLED_AT)).get
    }: Unit
    removed.result()

  /**
   * The statement of [[originalsAfter]]: by `external_file_01`, from the first path or the one after `after`, in the order of the
   * index, so it stops at `limit`. A path is the External folder's once, so it alone tells where a page begins
   */
  def originalsStatement(externalFolderId: String, after: Option[String], limit: Int): (String, List[Any]) =
    val sql = s"""
      SELECT *
        FROM $tableName
       WHERE ${F.EXTERNAL_FOLDER_ID} = ?
         AND ${FieldConst.REPO_ID} = ?
         AND ${F.ASSET_ID} IS NOT NULL
         ${if after.isDefined then s"AND ${F.REL_PATH} > ?" else ""}
       ORDER BY ${F.REL_PATH}
       LIMIT ?
    """
    (sql, List(externalFolderId, repositoryId) ++ after :+ limit)

  override def originalsAfter(externalFolderId: String, after: Option[String], limit: Int): List[ExternalFile] =
    val (sql, values) = originalsStatement(externalFolderId, after, limit)
    manyBySqlQuery(sql, values).map(makeModel)
