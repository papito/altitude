package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.AssetVersionRow
import altitude.core.models.AssetType
import altitude.core.models.AssetVersion
import altitude.core.models.VersionSource
import altitude.core.util.Util

abstract class AssetVersionDao(override val config: Config) extends BaseDao[AssetVersion] with altitude.core.dao.AssetVersionDao:
  final override val tableName = "asset_version"

  final override type Row[T[_]] = AssetVersionRow[T]
  final override protected def table: Table[Row] = AssetVersionRow

  private val V = FieldConst.AssetVersion

  override protected def toModel(row: AssetVersionRow[Sc]): AssetVersion =
    AssetVersion(
      assetId = row.assetId,
      version = row.version,
      fileKey = row.fileKey,
      checksum = row.checksum,
      assetType = AssetType(mediaType = row.mediaType, mediaSubtype = row.mediaSubtype, mime = row.mimeType),
      fileName = row.filename,
      sizeBytes = row.sizeBytes,
      width = row.width,
      height = row.height,
      source = VersionSource.fromDbValue(row.source),
      restoredFrom = row.restoredFrom,
      comment = row.comment,
      createdByAccountId = row.createdByAccountId,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): AssetVersion =
    AssetVersion(
      assetId = rec(V.ASSET_ID).toString,
      version = getIntField(rec(V.VERSION)),
      fileKey = rec(V.FILE_KEY).toString,
      checksum = rec(V.CHECKSUM).toString,
      assetType = AssetType(
        mediaType = rec(FieldConst.AssetType.MEDIA_TYPE).toString,
        mediaSubtype = rec(FieldConst.AssetType.MEDIA_SUBTYPE).toString,
        mime = rec(FieldConst.AssetType.MIME_TYPE).toString
      ),
      fileName = rec(V.FILENAME).toString,
      sizeBytes = getLongField(rec(V.SIZE_BYTES)).get,
      width = getIntField(rec(V.WIDTH)),
      height = getIntField(rec(V.HEIGHT)),
      source = VersionSource.fromDbValue(rec(V.SOURCE).toString),
      restoredFrom = Option(rec(V.RESTORED_FROM)).map(getIntField),
      comment = Option(rec(V.COMMENT)).map(_.toString),
      createdByAccountId = Option(rec(V.CREATED_BY_ACCOUNT_ID)).map(_.toString),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def getChecksums(assetIds: Set[String]): Map[String, Set[String]] =
    if assetIds.isEmpty then return Map.empty

    val sql = s"SELECT ${V.ASSET_ID}, ${V.CHECKSUM} FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${V.ASSET_ID} $inIdSet"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .groupMap(_(V.ASSET_ID).toString)(_(V.CHECKSUM).toString)
      .view
      .mapValues(_.toSet)
      .toMap

  override def getAssetsOnceWith(checksum: String): Set[String] =
    val sql = s"""
      SELECT v.${V.ASSET_ID}
        FROM $tableName v
        JOIN asset a ON a.${FieldConst.REPO_ID} = v.${FieldConst.REPO_ID} AND a.${FieldConst.ID} = v.${V.ASSET_ID}
       WHERE v.${FieldConst.REPO_ID} = ? AND v.${V.CHECKSUM} = ? AND v.${V.VERSION} < a.${FieldConst.Asset.VERSION}
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, checksum)).map(_(V.ASSET_ID).toString).toSet

  override def add(version: AssetVersion): AssetVersion =
    val sql = s"""
      INSERT INTO $tableName (${FieldConst.REPO_ID}, ${V.ASSET_ID}, ${V.VERSION}, ${V.FILE_KEY}, ${V.CHECKSUM},
                              ${FieldConst.AssetType.MEDIA_TYPE}, ${FieldConst.AssetType.MEDIA_SUBTYPE},
                              ${FieldConst.AssetType.MIME_TYPE}, ${V.FILENAME}, ${V.SIZE_BYTES}, ${V.WIDTH}, ${V.HEIGHT},
                              ${V.SOURCE}, ${V.RESTORED_FROM}, ${V.COMMENT}, ${V.CREATED_BY_ACCOUNT_ID},
                              ${FieldConst.CREATED_AT})
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      """
    val createdAt = Util.utcNow
    val values = List[Any](
      RequestContext.getRepository.persistedId,
      version.assetId,
      version.version,
      version.fileKey,
      version.checksum,
      version.assetType.mediaType,
      version.assetType.mediaSubtype,
      version.assetType.mime,
      version.fileName,
      version.sizeBytes,
      version.width,
      version.height,
      version.source.dbValue,
      version.restoredFrom.map(Int.box).orNull,
      version.comment.orNull,
      version.createdByAccountId.orNull,
      nativeUtcTimestamp(createdAt)
    )
    addRecord(sql, values)
    version.copy(createdAt = Some(toLocalDateTime(createdAt)))
