package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.NearDuplicateDao.Copy
import altitude.core.dao.NearDuplicateDao.ShownPair
import altitude.core.dao.sql.tables.NearDuplicatePairRow
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.ExtractedMetadata
import altitude.core.models.NearDuplicateCopy
import altitude.core.models.NearDuplicatePair
import altitude.core.models.PerceptualHash
import altitude.core.models.Picture
import altitude.core.models.SceneEmbedding
import altitude.core.models.SceneModel

abstract class NearDuplicateDao(override val config: Config)
  extends BaseDao[NearDuplicatePair]
  with altitude.core.dao.NearDuplicateDao:

  final override val tableName = "near_duplicate_pair"

  final override type Row[T[_]] = NearDuplicatePairRow[T]
  final override protected def table: Table[Row] = NearDuplicatePairRow

  private val A = FieldConst.Asset
  private val T = FieldConst.AssetType
  private val P = FieldConst.NearDuplicatePair

  private def repositoryId: String = RequestContext.getRepository.persistedId

  override protected def toModel(row: NearDuplicatePairRow[Sc]): NearDuplicatePair =
    NearDuplicatePair(row.assetId, row.otherAssetId, row.score, row.isDismissed)

  override protected def makeModel(rec: Map[String, AnyRef]): NearDuplicatePair =
    NearDuplicatePair(
      assetId = rec(P.ASSET_ID).toString,
      otherAssetId = rec(P.OTHER_ASSET_ID).toString,
      score = getDoubleField(rec(P.SCORE)).get,
      isDismissed = getBooleanField(rec(P.IS_DISMISSED))
    )

  private val ofAsset = s"${FieldConst.REPO_ID} = ? AND (${P.ASSET_ID} = ? OR ${P.OTHER_ASSET_ID} = ?)"

  private def isStored(asset: String): String = s"$asset.${A.IS_PIPELINE_PROCESSED} = TRUE AND $asset.${A.IS_PURGED} = FALSE"

  private def isLive(asset: String): String = s"${isStored(asset)} AND $asset.${A.IS_RECYCLED} = FALSE"

  override def getWaiting: List[String] =
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${A.NEEDS_DUPLICATE_CHECK} = TRUE AND ${isLive("asset")}
    ORDER BY ${A.AREA_SIZE} DESC, ${FieldConst.ID}
    """
    manyBySqlQuery(sql, List(repositoryId)).map(_(FieldConst.ID).toString)

  override def clearWaiting(assetId: String): Int =
    val sql = s"UPDATE asset SET ${A.NEEDS_DUPLICATE_CHECK} = FALSE WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?"
    updateByBySql(sql, List(repositoryId, assetId))

  private def orientation: String =
    jsonText(s"${A.EXTRACTED_METADATA}->'${ExtractedMetadata.EXIF_IFD0}'", ExtractedMetadata.ORIENTATION)

  private def uprightSizeOf(rec: Map[String, AnyRef]): (Int, Int) =
    val stored = (getIntField(rec(A.WIDTH)), getIntField(rec(A.HEIGHT)))
    Asset.upright(stored, Option(rec("orientation")).map(_.toString))

  override def getCandidates: List[Picture] =
    val sql = s"""
      SELECT ${FieldConst.ID}, ${T.MEDIA_TYPE}, ${A.WIDTH}, ${A.HEIGHT}, ${A.DURATION_MS}, ${A.PERCEPTUAL_HASH},
             $orientation AS orientation
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${isStored("asset")}
         AND ${A.EXTERNAL_FOLDER_ID} IS NULL
         AND ${T.MEDIA_TYPE} = 'image'
         AND ${A.DURATION_MS} IS NULL
         AND ${A.PERCEPTUAL_HASH} IS NOT NULL
         AND ${A.DINOV2_EMBEDDING} IS NOT NULL
    ORDER BY ${A.IS_RECYCLED}, ${A.AREA_SIZE} DESC, ${FieldConst.ID}
    """
    collectBySqlQuery(sql, List(repositoryId)) {
      rec =>
        val (width, height) = uprightSizeOf(rec)
        Some(
          Picture(
            assetId = rec(FieldConst.ID).toString,
            mediaType = rec(T.MEDIA_TYPE).toString,
            width = width,
            height = height,
            durationMs = getLongField(rec(A.DURATION_MS)),
            perceptualHash = getLongField(rec(A.PERCEPTUAL_HASH)).map(PerceptualHash(_))
          ))
    }.kept

  override def getEmbeddings(assetIds: Set[String]): Map[String, SceneEmbedding] =
    if assetIds.isEmpty then return Map.empty

    val column = SceneModel.Dinov2.column
    val sql = s"SELECT ${FieldConst.ID}, $column FROM asset WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet"
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds))).flatMap {
      rec => getVectorField(rec(column)).map(rec(FieldConst.ID).toString -> _)
    }.toMap

  override def getDismissed(assetId: String): Set[String] =
    val sql = s"""
      SELECT ${P.ASSET_ID}, ${P.OTHER_ASSET_ID}
        FROM $tableName
       WHERE $ofAsset AND ${P.IS_DISMISSED} = TRUE
    """
    manyBySqlQuery(sql, List(repositoryId, assetId, assetId))
      .flatMap(rec => List(rec(P.ASSET_ID).toString, rec(P.OTHER_ASSET_ID).toString))
      .toSet - assetId

  override def replacePairs(assetId: String, scores: Map[String, Double]): Unit =
    val delete = s"DELETE FROM $tableName WHERE $ofAsset AND ${P.IS_DISMISSED} = FALSE"
    updateByBySql(delete, List(repositoryId, assetId, assetId)): Unit

    val insert = s"""
      INSERT INTO $tableName (${FieldConst.REPO_ID}, ${P.ASSET_ID}, ${P.OTHER_ASSET_ID}, ${P.SCORE})
           VALUES (?, ?, ?, ?)
      ON CONFLICT (${P.ASSET_ID}, ${P.OTHER_ASSET_ID}) DO NOTHING
    """
    batchBySql(insert, scores.toList.map((otherId, score) => repositoryId :: List(assetId, otherId).sorted ::: List(score))): Unit

  override def getShown(maxScore: Double): List[ShownPair] =
    val sides = List("copy", "other")
    val columns =
      List(FieldConst.ID, A.OWNER_USER_ID, A.IS_TRIAGED, T.MEDIA_TYPE, T.MEDIA_SUBTYPE, T.MIME_TYPE, FieldConst.CREATED_AT)
    val selected = for side <- sides; column <- columns yield s"$side.$column AS ${side}_$column"
    val isShown =
      sides.map(side => s"${isLive(side)} AND $side.${A.EXTERNAL_FOLDER_ID} IS NULL AND $side.${A.NEEDS_DUPLICATE_CHECK} = FALSE")
    val stacks = sides.map(side => s"COALESCE($side.${A.STACK_PRIMARY_ID}, $side.${FieldConst.ID})")
    // With `repository_id` on the assets too, PostgreSQL pairs all with all while its statistics are older than the Library
    val sql = s"""
      SELECT ${selected.mkString(", ")}
        FROM $tableName pair
        JOIN asset copy ON copy.${FieldConst.ID} = pair.${P.ASSET_ID}
        JOIN asset other ON other.${FieldConst.ID} = pair.${P.OTHER_ASSET_ID}
       WHERE pair.${FieldConst.REPO_ID} = ?
         AND pair.${P.IS_DISMISSED} = FALSE
         AND pair.${P.SCORE} <= ?
         AND ${isShown.mkString(" AND ")}
         AND ${stacks.mkString(" <> ")}
    """
    manyBySqlQuery(sql, List(repositoryId, maxScore)).map(rec => ShownPair(copyOf(rec, "copy"), copyOf(rec, "other")))

  private def copyOf(rec: Map[String, AnyRef], side: String): Copy =
    def text(column: String): String = rec(s"${side}_$column").toString
    Copy(
      assetId = text(FieldConst.ID),
      ownerUserId = text(A.OWNER_USER_ID),
      isTriaged = getBooleanField(rec(s"${side}_${A.IS_TRIAGED}")),
      assetType = AssetType(text(T.MEDIA_TYPE), text(T.MEDIA_SUBTYPE), text(T.MIME_TYPE)),
      importedAt = getDateTimeField(rec.get(s"${side}_${FieldConst.CREATED_AT}")).get
    )

  override def getCopies(assetIds: Set[String]): List[NearDuplicateCopy] =
    if assetIds.isEmpty then return Nil

    val sql = s"""
      SELECT ${FieldConst.ID}, ${A.FILENAME}, ${A.FILE_KEY}, ${A.WIDTH}, ${A.HEIGHT}, ${A.SIZE_BYTES}, ${A.FOLDER_ID},
             ${A.IS_TRIAGED}, ${T.MEDIA_TYPE}, ${T.MEDIA_SUBTYPE}, ${T.MIME_TYPE}, $orientation AS orientation
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds))).map {
      rec =>
        val (width, height) = uprightSizeOf(rec)
        NearDuplicateCopy(
          assetId = rec(FieldConst.ID).toString,
          fileName = rec(A.FILENAME).toString,
          fileKey = rec(A.FILE_KEY).toString,
          assetType = AssetType(rec(T.MEDIA_TYPE).toString, rec(T.MEDIA_SUBTYPE).toString, rec(T.MIME_TYPE).toString),
          width = width,
          height = height,
          sizeBytes = getLongField(rec(A.SIZE_BYTES)).get,
          folderId = Option(rec(A.FOLDER_ID)).map(_.toString),
          isTriaged = getBooleanField(rec(A.IS_TRIAGED))
        )
    }

  override def dismiss(assetIds: Set[String]): Set[(String, String)] =
    val sql = s"""
      UPDATE $tableName
         SET ${P.IS_DISMISSED} = TRUE
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${P.ASSET_ID} $inIdSet
         AND ${P.OTHER_ASSET_ID} $inIdSet
         AND ${P.IS_DISMISSED} = FALSE
      RETURNING ${P.ASSET_ID}, ${P.OTHER_ASSET_ID}
    """
    manyBySqlQuery(sql, List(repositoryId, idSet(assetIds), idSet(assetIds)))
      .map(rec => rec(P.ASSET_ID).toString -> rec(P.OTHER_ASSET_ID).toString)
      .toSet

  override def undismiss(pairs: Set[(String, String)]): Set[(String, String)] =
    val sql = s"""
      UPDATE $tableName
         SET ${P.IS_DISMISSED} = FALSE
       WHERE ${FieldConst.REPO_ID} = ? AND ${P.ASSET_ID} = ? AND ${P.OTHER_ASSET_ID} = ? AND ${P.IS_DISMISSED} = TRUE
    """
    pairs.filter((assetId, otherId) => updateByBySql(sql, List(repositoryId, assetId, otherId)) > 0)
