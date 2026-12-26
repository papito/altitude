package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import scalasql.Sc
import scalasql.Table

import scala.collection.mutable

import altitude.core.{ Const => C }
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.AssetDao.ContentHolder
import altitude.core.dao.AssetDao.Exportable
import altitude.core.dao.AssetDao.Original
import altitude.core.dao.AssetDao.Standing
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.BulkyMetadata
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.AssetWork
import altitude.core.models.CaptureDateSource
import altitude.core.models.CurrentImages
import altitude.core.models.DatesToShift
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Histogram
import altitude.core.models.ImageQuality
import altitude.core.models.PerceptualHash
import altitude.core.models.PublicMetadata
import altitude.core.models.QueuedSequence
import altitude.core.models.SceneEmbeddings
import altitude.core.models.SceneModel
import altitude.core.models.SequenceMembers
import altitude.core.models.UserMetadata
import altitude.core.util.JsonCodec
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.SequenceRule
import altitude.core.util.SortKey
import altitude.core.util.Util

object AssetDao:
  /**
   * How many assets one statement of [[AssetDao.putBack]] writes. They are bound as one JSON value, and PostgreSQL refuses one
   * over 256 MB, which a million assets would come near.
   */
  private val PUT_BACK_PER_STATEMENT = 50_000

abstract class AssetDao(val config: Config) extends BaseDao[Asset] with altitude.core.dao.AssetDao:
  final override val tableName = "asset"

  final override type Row[T[_]] = AssetRow[T]
  final override protected def table: Table[Row] = AssetRow

  // The key is in no row class: the file name sort addresses it beside `filename` (`SearchQueries.sortColumn`)
  override protected val sortKeyColumns: Map[String, String] = Map(FieldConst.Asset.FILENAME -> FieldConst.Asset.FILENAME_SORT)

  override protected def toModel(row: AssetRow[Sc]): Asset =
    val assetType = AssetType(mediaType = row.mediaType, mediaSubtype = row.mediaSubtype, mime = row.mimeType)

    Asset(
      id = Option(row.id),
      ownerUserId = row.ownerUserId,
      originalOwner = JsonCodec.read[AccountSnapshot](row.originalOwner),
      fileName = row.filename,
      checksum = row.checksum,
      assetType = assetType,
      width = row.width,
      height = row.height,
      durationMs = row.durationMs,
      sizeBytes = row.sizeBytes,
      extractedMetadata = getJsonFromColumn(row.extractedMetadata.orNull): ExtractedMetadata,
      publicMetadata = getJsonFromColumn(row.publicMetadata.orNull): PublicMetadata,
      userMetadata = getJsonFromColumn(row.userMetadata.orNull): UserMetadata,
      folderId = row.folderId.fold("")(_.trim),
      externalFolderId = row.externalFolderId,
      isRecycled = row.isRecycled,
      isTriaged = row.isTriaged,
      isPipelineProcessed = row.isPipelineProcessed,
      originalCreatedAt = row.originalCreatedAt,
      originalCreatedAtSource = row.originalCreatedAtSource.flatMap(CaptureDateSource.fromDbValue),
      latitude = row.latitude,
      longitude = row.longitude,
      imageQuality =
        ImageQuality.fromColumns(row.sharpness, row.luminance, row.clippedHighlights, row.crushedShadows, row.imageQuality),
      perceptualHash = row.perceptualHash.map(PerceptualHash(_)),
      sequenceId = row.sequenceId,
      stackPrimaryId = row.stackPrimaryId,
      editRev = row.editRev,
      needsPreview = row.needsPreview,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  override protected def makeModel(rec: Map[String, AnyRef]): Asset =
    val assetType = AssetType(
      mediaType = rec(FieldConst.AssetType.MEDIA_TYPE).asInstanceOf[String],
      mediaSubtype = rec(FieldConst.AssetType.MEDIA_SUBTYPE).asInstanceOf[String],
      mime = rec(FieldConst.AssetType.MIME_TYPE).asInstanceOf[String]
    )

    Asset(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      ownerUserId = rec(FieldConst.Asset.OWNER_USER_ID).asInstanceOf[String],
      originalOwner = JsonCodec.read[AccountSnapshot](rec(FieldConst.Asset.ORIGINAL_OWNER).toString),
      fileName = rec(FieldConst.Asset.FILENAME).asInstanceOf[String],
      checksum = rec(FieldConst.Asset.CHECKSUM).asInstanceOf[String],
      assetType = assetType,
      width = rec(FieldConst.Asset.WIDTH).asInstanceOf[Int],
      height = rec(FieldConst.Asset.HEIGHT).asInstanceOf[Int],
      durationMs = getLongField(rec(FieldConst.Asset.DURATION_MS)),
      sizeBytes = getLongField(rec(FieldConst.Asset.SIZE_BYTES)).get,
      // The two bulky JSON columns a hand-written read may leave out of its select (`assetWithoutBulkyMetadata`) read as empty
      extractedMetadata = getJsonFromColumn(rec.get(FieldConst.Asset.EXTRACTED_METADATA).orNull): ExtractedMetadata,
      publicMetadata = getJsonFromColumn(rec(FieldConst.Asset.PUBLIC_METADATA)): PublicMetadata,
      userMetadata = getJsonFromColumn(rec.get(FieldConst.Asset.USER_METADATA).orNull): UserMetadata,
      // NULL for a triaged asset (in no folder), empty in the model
      folderId = Option(rec(FieldConst.Asset.FOLDER_ID)).fold("")(_.toString.trim),
      externalFolderId = Option(rec(FieldConst.Asset.EXTERNAL_FOLDER_ID)).map(_.toString),
      isRecycled = getBooleanField(rec(FieldConst.Asset.IS_RECYCLED)),
      isTriaged = getBooleanField(rec(FieldConst.Asset.IS_TRIAGED)),
      isPipelineProcessed = getBooleanField(rec(FieldConst.Asset.IS_PIPELINE_PROCESSED)),
      originalCreatedAt = getDateTimeField(rec.get(FieldConst.Asset.ORIGINAL_CREATED_AT)),
      originalCreatedAtSource =
        Option(rec(FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE)).flatMap(value => CaptureDateSource.fromDbValue(value.toString)),
      latitude = getDoubleField(rec(FieldConst.Asset.LATITUDE)),
      longitude = getDoubleField(rec(FieldConst.Asset.LONGITUDE)),
      imageQuality = ImageQuality.fromColumns(
        sharpness = getDoubleField(rec(FieldConst.Asset.SHARPNESS)),
        luminance = getDoubleField(rec(FieldConst.Asset.LUMINANCE)),
        clippedHighlights = getDoubleField(rec(FieldConst.Asset.CLIPPED_HIGHLIGHTS)),
        crushedShadows = getDoubleField(rec(FieldConst.Asset.CRUSHED_SHADOWS)),
        score = getLongField(rec(FieldConst.Asset.IMAGE_QUALITY)).map(_.toInt)
      ),
      perceptualHash = getLongField(rec(FieldConst.Asset.PERCEPTUAL_HASH)).map(PerceptualHash(_)),
      // Absent unless the read selected `candidateColumns`
      sceneEmbeddings = SceneEmbeddings(
        dinov2 = rec.get(SceneModel.Dinov2.column).flatMap(getVectorField),
        siglip2 = rec.get(SceneModel.Siglip2.column).flatMap(getVectorField)),
      sequenceId = Option(rec(FieldConst.Asset.SEQUENCE_ID)).map(_.toString),
      stackPrimaryId = Option(rec(FieldConst.Asset.STACK_PRIMARY_ID)).map(_.toString),
      editRev = getIntField(rec(FieldConst.Asset.EDIT_REV)),
      needsPreview = getBooleanField(rec(FieldConst.Asset.NEEDS_PREVIEW)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def queryNotRecycled(q: Query): QueryResult[Asset] =
    queryRecords(q.add(FieldConst.Asset.IS_RECYCLED -> false))

  override def queryRecycled(q: Query): QueryResult[Asset] =
    queryRecords(q.add(FieldConst.Asset.IS_RECYCLED -> true))

  override def queryAll(q: Query): QueryResult[Asset] =
    queryRecords(q)

  // A Recoverable asset is marked for purging too
  override def getById(id: String): Asset =
    getOneByQuery(new Query().add(FieldConst.ID -> id).add(FieldConst.Asset.IS_PURGED -> false))

  override def getByIds(ids: Set[String]): List[Asset] =
    if ids.isEmpty then Nil
    else
      queryRecords(
        new Query()
          .add(FieldConst.ID -> Query.IN(ids.toSet[Any]))
          .add(FieldConst.Asset.IS_RECOVERABLE -> false)).records

  override def getIncludingRecoverable(assetId: String): Asset = super.getById(assetId)

  override def isMarkedForPurging(id: String): Boolean =
    val sql = s"""
      SELECT 1 AS found
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} = ?
         AND ${FieldConst.Asset.IS_PURGED} = TRUE
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, id)).nonEmpty

  override def getCurrentImages(assetId: String): Option[CurrentImages] =
    val sql = s"""
      SELECT ${FieldConst.Asset.EXTERNAL_FOLDER_ID}, ${FieldConst.Asset.CHECKSUM}, ${FieldConst.Asset.EDIT_REV}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).headOption.map {
      rec =>
        val isExternal = rec(FieldConst.Asset.EXTERNAL_FOLDER_ID) != null
        CurrentImages(
          contentKey = Option.when(isExternal)(Asset.contentKeyOf(rec(FieldConst.Asset.CHECKSUM).toString)),
          editRev = getIntField(rec(FieldConst.Asset.EDIT_REV)))
    }

  override def getUserMetadata(assetId: String): UserMetadata =
    val sql = s"""
      SELECT ${FieldConst.Asset.USER_METADATA}
         FROM asset
       WHERE ${FieldConst.ID} = ?
         AND ${FieldConst.REPO_ID} = ?
      """

    val rec = executeAndGetOne(sql, List(assetId, RequestContext.getRepository.persistedId))
    UserMetadata.fromJson(getJsonFromColumn(rec(FieldConst.Asset.USER_METADATA)))

  override def add(asset: Asset): Asset =
    val sql = s"""
        INSERT INTO asset (
             ${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Asset.OWNER_USER_ID}, ${FieldConst.Asset.ORIGINAL_OWNER},
             ${FieldConst.Asset.CHECKSUM},
             ${FieldConst.Asset.FILENAME}, ${FieldConst.Asset.FILENAME_SORT}, ${FieldConst.Asset.SIZE_BYTES},
             ${FieldConst.AssetType.MEDIA_TYPE}, ${FieldConst.AssetType.MEDIA_SUBTYPE}, ${FieldConst.AssetType.MIME_TYPE},
             ${FieldConst.Asset.FOLDER_ID}, ${FieldConst.Asset.IS_TRIAGED}, ${FieldConst.Asset.ORIGINAL_CREATED_AT}, ${FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE},
             ${FieldConst.Asset.LATITUDE}, ${FieldConst.Asset.LONGITUDE},
             ${FieldConst.CREATED_AT},
             ${FieldConst.Asset.WIDTH}, ${FieldConst.Asset.HEIGHT}, ${FieldConst.Asset.AREA_SIZE}, ${FieldConst.Asset.DURATION_MS},
             ${FieldConst.Asset.USER_METADATA}, ${FieldConst.Asset.EXTRACTED_METADATA}, ${FieldConst.Asset.PUBLIC_METADATA})
            VALUES(?, ?, ?, $jsonFunc, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, $jsonFunc, $jsonFunc, $jsonFunc)
    """

    val id = asset.id match
      case Some(id) => id
      case None => BaseDao.genId

    // Unknown values bind as SQL NULL; resolving the capture date is the pipeline's job
    val capture: Any = asset.originalCreatedAt.map(nativeLocalDateTime).orNull
    val captureSource: Any = asset.originalCreatedAtSource.map(_.dbValue).orNull
    val latitude: Any = asset.latitude.map(Double.box).orNull
    val longitude: Any = asset.longitude.map(Double.box).orNull
    val durationMs: Any = asset.durationMs.map(Long.box).orNull

    val sqlVals: List[Any] = List(
      id,
      RequestContext.getRepository.persistedId,
      asset.ownerUserId,
      asset.originalOwner.toJson.toString,
      asset.checksum,
      asset.fileName,
      SortKey.of(asset.fileName).bytes,
      asset.sizeBytes.asInstanceOf[Object],
      asset.assetType.mediaType,
      asset.assetType.mediaSubtype,
      asset.assetType.mime,
      // A triaged asset is in no folder: NULL, which the folder key does not check
      Option(asset.folderId).filter(_.nonEmpty).orNull,
      asset.isTriaged,
      capture,
      captureSource,
      latitude,
      longitude,
      // Bound explicitly in UTC rather than left to the engine default, whose value depends on the server zone, and to the
      // microsecond, the precision PostgreSQL keeps, so SQLite's text stores the same value
      nativeUtcTimestamp(Util.utcNow),
      asset.width,
      asset.height,
      areaOf(asset),
      durationMs,
      UserMetadata.withIds(asset.userMetadata).toJson.toString,
      asset.extractedMetadata.toJson.toString,
      asset.publicMetadata.toJson.toString
    )

    addRecord(sql, sqlVals)
    asset.copy(id = Some(id))

  override def setUserMetadata(assetId: String, userMetadata: UserMetadata): Int =
    val metadataWithIds = UserMetadata.withIds(userMetadata)

    // A Recoverable asset's row is no asset to write (`altitude.core.dao.AssetDao`)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.USER_METADATA} = $jsonFunc
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? AND ${FieldConst.Asset.IS_RECOVERABLE} = FALSE
      """

    updateByBySql(sql, List(metadataWithIds.toJson.toString, RequestContext.getRepository.persistedId, assetId))

  /** The row's columns without the bulky metadata JSON; the Scene embeddings are not among them either */
  private val assetWithoutBulkyMetadata: String = AssetRow.columnList(BulkyMetadata.Omitted)

  /** For the Sequence candidates statements alone: the embeddings are a few KB a row, toasted out of line on PostgreSQL */
  private val candidateColumns: String =
    s"$assetWithoutBulkyMetadata, ${SceneModel.values.map(model => s"asset.${model.column}").mkString(", ")}"

  override def markAsCompleted(asset: Asset): Int =
    val (measurements, measured) = measurementsOf(asset)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE,
             $measurements
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?
    """
    updateByBySql(sql, measured ::: List(RequestContext.getRepository.persistedId, asset.persistedId))

  override def getNotFaceScanned: List[String] =
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_FACE_SCANNED} = FALSE
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
    ORDER BY ${FieldConst.CREATED_AT}, ${FieldConst.ID}
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId)).map(_(FieldConst.ID).toString.trim)

  override def setFaceScanned(asset: Asset): Int =
    val quality = qualityOf(asset)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.IS_FACE_SCANNED} = TRUE,
             ${quality.map(_._1 + " = ?").mkString(", ")}
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? AND ${FieldConst.Asset.IS_FACE_SCANNED} = FALSE
    """
    updateByBySql(sql, quality.map(_._2) ::: List(RequestContext.getRepository.persistedId, asset.persistedId))

  override def setOfFile(asset: Asset): Int =
    val (measurements, measured) = measurementsOf(asset)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.CHECKSUM} = ?,
             ${FieldConst.Asset.SIZE_BYTES} = ?,
             ${FieldConst.AssetType.MEDIA_TYPE} = ?,
             ${FieldConst.AssetType.MEDIA_SUBTYPE} = ?,
             ${FieldConst.AssetType.MIME_TYPE} = ?,
             ${FieldConst.Asset.WIDTH} = ?,
             ${FieldConst.Asset.HEIGHT} = ?,
             ${FieldConst.Asset.AREA_SIZE} = ?,
             ${FieldConst.Asset.DURATION_MS} = ?,
             ${FieldConst.Asset.ORIGINAL_CREATED_AT} = ?,
             ${FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE} = ?,
             ${FieldConst.Asset.LATITUDE} = ?,
             ${FieldConst.Asset.LONGITUDE} = ?,
             ${FieldConst.Asset.EXTRACTED_METADATA} = $jsonFunc,
             ${FieldConst.Asset.PUBLIC_METADATA} = $jsonFunc,
             $measurements
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?
    """
    val ofFile = List[Any](
      asset.checksum,
      asset.sizeBytes,
      asset.assetType.mediaType,
      asset.assetType.mediaSubtype,
      asset.assetType.mime,
      asset.width,
      asset.height,
      areaOf(asset),
      asset.durationMs.map(Long.box).orNull,
      asset.originalCreatedAt.map(nativeLocalDateTime).orNull,
      asset.originalCreatedAtSource.map(_.dbValue).orNull,
      asset.latitude.map(Double.box).orNull,
      asset.longitude.map(Double.box).orNull,
      asset.extractedMetadata.toJson.toString,
      asset.publicMetadata.toJson.toString
    )
    updateByBySql(sql, ofFile ::: measured ::: List(RequestContext.getRepository.persistedId, asset.persistedId))

  // In 64 bits: an image over 2^31 pixels (46,341 × 46,341) overflows an Int
  private def areaOf(asset: Asset): Long = asset.width.toLong * asset.height

  /**
   * The assignments of what the pipeline measured of the asset's file, each absent one as NULL, and their values. Whether faces
   * were looked for in it is among them, where the pipeline says so.
   */
  private def measurementsOf(asset: Asset): (String, List[Any]) =
    SceneModel.values.foreach {
      model =>
        asset.sceneEmbeddings.of(model).foreach {
          embedding =>
            require(
              embedding.values.length == model.dimensions,
              s"A ${model.name} embedding has ${model.dimensions} dimensions, not ${embedding.values.length}")
        }
    }

    val columns = qualityOf(asset) ::: List[(String, Any)](
      FieldConst.Asset.PERCEPTUAL_HASH -> asset.perceptualHash.map(h => Long.box(h.bits)).orNull,
      FieldConst.Asset.HISTOGRAM -> asset.histogram.map(_.toBytes).orNull
    )
    val embeddings = SceneModel.values.toList.map(model => model.column -> vectorBind(asset.sceneEmbeddings.of(model)))
    val scanned = asset.isFaceScanned.toList.map(FieldConst.Asset.IS_FACE_SCANNED -> _)
    val assignments = (columns ::: scanned).map(_._1 + " = ?") ::: embeddings.map(_._1 + s" = $vectorPlaceholder")
    (assignments.mkString(", "), (columns ::: scanned ::: embeddings).map(_._2))

  private def qualityOf(asset: Asset): List[(String, Any)] =
    val quality = asset.imageQuality
    List(
      FieldConst.Asset.SHARPNESS -> quality.map(q => Double.box(q.sharpness)).orNull,
      FieldConst.Asset.LUMINANCE -> quality.map(q => Double.box(q.luminance)).orNull,
      FieldConst.Asset.CLIPPED_HIGHLIGHTS -> quality.map(q => Double.box(q.clippedHighlights)).orNull,
      FieldConst.Asset.CRUSHED_SHADOWS -> quality.map(q => Double.box(q.crushedShadows)).orNull,
      FieldConst.Asset.IMAGE_QUALITY -> quality.map(q => Int.box(q.score)).orNull
    )

  /**
   * What takes those `leavingStack` out of their Stacks in an update of assets: an assignment that ends its `SET`, and its bind
   * values; nothing where none leaves
   */
  private def unstacking(leavingStack: Set[String]): (String, List[Any]) =
    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    if leavingStack.isEmpty then ("", Nil)
    else (s", $primary = CASE WHEN ${FieldConst.ID} $inIdSet THEN NULL ELSE $primary END", List(idSet(leavingStack)))

  override def setRecycled(assetIds: Set[String], recycledAt: Option[java.time.OffsetDateTime], leavingStack: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val (unstacked, leaving) = unstacking(leavingStack)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.IS_RECYCLED} = ?, ${FieldConst.Asset.RECYCLED_AT} = ?$unstacked
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    val values: List[Any] = List(nativeBool(recycledAt.isDefined), recycledAt.map(nativeUtcTimestamp).orNull) ::: leaving :::
      List(RequestContext.getRepository.persistedId, idSet(assetIds))
    updateByBySql(sql, values)

  override def shiftDates(assetIds: Set[String], minutes: Long, source: Option[CaptureDateSource]): Int =
    if assetIds.isEmpty then return 0

    val date = FieldConst.Asset.ORIGINAL_CREATED_AT
    // `asset_updated_at` leaves the date out, as a refresh writes it too
    val sql = s"""
      UPDATE asset
         SET $date = ${plusMinutes(date)}, ${FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE} = ?, ${FieldConst.UPDATED_AT} = ?
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    val values = List[Any](
      minutes,
      source.map(_.dbValue).orNull,
      nativeUtcTimestamp(Util.utcNow),
      RequestContext.getRepository.persistedId,
      idSet(assetIds))
    updateByBySql(sql, values)

  override def setRemoved(assetIds: Set[String], at: java.time.OffsetDateTime): Int =
    if assetIds.isEmpty then return 0

    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.IS_RECYCLED} = TRUE, ${FieldConst.Asset.IS_PURGED} = TRUE, ${FieldConst.Asset.RECYCLED_AT} = ?,
             ${FieldConst.Asset.IS_RECOVERABLE} = TRUE
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    updateByBySql(sql, List(nativeUtcTimestamp(at), RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def setReturned(assetId: String, folderId: String, fileName: String, leavingStack: Set[String]): Int =
    val A = FieldConst.Asset
    val (unstacked, leaving) = unstacking(leavingStack)
    val sql = s"""
      UPDATE asset
         SET ${A.IS_RECYCLED} = FALSE, ${A.IS_PURGED} = FALSE, ${A.RECYCLED_AT} = NULL, ${A.IS_RECOVERABLE} = FALSE,
             ${A.FOLDER_ID} = ?, ${A.FILENAME} = ?, ${A.FILENAME_SORT} = ?$unstacked
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? AND ${A.IS_RECOVERABLE} = TRUE
    """
    val place = List[Any](folderId, fileName, SortKey.of(fileName).bytes)
    updateByBySql(sql, place ::: leaving ::: List(RequestContext.getRepository.persistedId, assetId))

  override def setRestored(assetIds: Set[String], leavingStack: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val A = FieldConst.Asset
    val (unstacked, leaving) = unstacking(leavingStack)
    val sql = s"""
      UPDATE asset
         SET ${A.IS_RECYCLED} = FALSE, ${A.IS_PURGED} = FALSE, ${A.RECYCLED_AT} = NULL, ${A.IS_RECOVERABLE} = FALSE$unstacked
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND ${A.IS_RECOVERABLE} = TRUE
    """
    updateByBySql(sql, leaving ::: List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def moveTo(assetIds: Set[String], folderId: String, leavingStack: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val (unstacked, leaving) = unstacking(leavingStack)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.FOLDER_ID} = ?, ${FieldConst.Asset.IS_RECYCLED} = FALSE, ${FieldConst.Asset.RECYCLED_AT} = NULL$unstacked
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    updateByBySql(sql, (folderId :: leaving) ::: List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def putBack(assets: List[Asset], recycledAt: Map[String, java.time.LocalDateTime]): Int =
    assets.grouped(AssetDao.PUT_BACK_PER_STATEMENT).map(putBackGroup(_, recycledAt)).sum

  private def putBackGroup(assets: List[Asset], recycledAt: Map[String, java.time.LocalDateTime]): Int =
    val A = FieldConst.Asset
    val columns =
      List(FieldConst.ID, A.FOLDER_ID, A.IS_TRIAGED, A.SEQUENCE_ID, A.STACK_PRIMARY_ID, A.IS_RECYCLED, A.RECYCLED_AT)
    val sql = s"""
      UPDATE asset
         SET ${A.FOLDER_ID} = ${jsonRowId("former", A.FOLDER_ID)},
             ${A.IS_TRIAGED} = CAST(${jsonRowColumn("former", A.IS_TRIAGED)} AS BOOLEAN),
             ${A.SEQUENCE_ID} = ${jsonRowId("former", A.SEQUENCE_ID)},
             ${A.STACK_PRIMARY_ID} = ${jsonRowId("former", A.STACK_PRIMARY_ID)},
             ${A.IS_RECYCLED} = CAST(${jsonRowColumn("former", A.IS_RECYCLED)} AS BOOLEAN),
             ${A.RECYCLED_AT} = ${jsonRowInstant("former", A.RECYCLED_AT)}
        FROM ${jsonRows("former", columns, json = Set.empty)}
       WHERE asset.${FieldConst.ID} = ${jsonRowId("former", FieldConst.ID)} AND asset.${FieldConst.REPO_ID} = ?
    """
    val rows = assets.map {
      asset =>
        val row =
          ujson.Obj(FieldConst.ID -> asset.persistedId, A.IS_TRIAGED -> asset.isTriaged, A.IS_RECYCLED -> asset.isRecycled)
        if asset.folderId.nonEmpty then row(A.FOLDER_ID) = asset.folderId
        asset.sequenceId.foreach(row(A.SEQUENCE_ID) = _)
        asset.stackPrimaryId.foreach(row(A.STACK_PRIMARY_ID) = _)
        recycledAt.get(asset.persistedId).foreach {
          at => row(A.RECYCLED_AT) = nativeUtcTimestamp(at.atOffset(java.time.ZoneOffset.UTC)).toString
        }
        row
    }
    updateByBySql(sql, List(jsonRowsBind(rows), RequestContext.getRepository.persistedId))

  override def getOwner(assetId: String): Option[String] =
    val sql = s"SELECT ${FieldConst.Asset.OWNER_USER_ID} FROM asset WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).headOption
      .map(_(FieldConst.Asset.OWNER_USER_ID).toString.trim)

  override def getNeedingPreview: List[String] =
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.NEEDS_PREVIEW} = TRUE
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId)).map(_(FieldConst.ID).toString)

  override def clearNeedsPreview(assetId: String): Int =
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.NEEDS_PREVIEW} = FALSE
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ? AND ${FieldConst.Asset.IS_PURGED} = FALSE
    """
    updateByBySql(sql, List(RequestContext.getRepository.persistedId, assetId))

  override def getRecycledAt(assetIds: Set[String]): Map[String, java.time.LocalDateTime] =
    if assetIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT ${FieldConst.ID}, ${FieldConst.Asset.RECYCLED_AT}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND ${FieldConst.Asset.RECYCLED_AT} IS NOT NULL
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))).flatMap {
      rec => getDateTimeField(rec.get(FieldConst.Asset.RECYCLED_AT)).map(rec(FieldConst.ID).toString.trim -> _)
    }.toMap

  override def standingOf(assetIds: Set[String]): Map[String, Standing] =
    if assetIds.isEmpty then return Map.empty

    val A = FieldConst.Asset
    val sql = s"""
      SELECT ${FieldConst.ID}, ${A.IS_RECOVERABLE}, ${A.IS_PURGED}, ${A.RECYCLED_AT}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))).map {
      rec =>
        val standing =
          if getBooleanField(rec(A.IS_RECOVERABLE)) then Standing.Recoverable(getDateTimeField(rec.get(A.RECYCLED_AT)).get)
          else if getBooleanField(rec(A.IS_PURGED)) then Standing.Purging
          else Standing.Live
        rec(FieldConst.ID).toString.trim -> standing
    }.toMap

  override def getLatestRecycle: Option[java.time.LocalDateTime] =
    val (condition, values) = changeable(("", Nil), isRecycled = Some(true), triagedOnly = false)
    val sql = s"SELECT MAX(${FieldConst.Asset.RECYCLED_AT}) AS latest FROM asset WHERE $condition"
    getDateTimeField(executeAndGetOne(sql, values).get("latest"))

  override def getHistograms(assetIds: Set[String]): Map[String, Histogram] =
    if assetIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT ${FieldConst.ID}, ${FieldConst.Asset.HISTOGRAM}
        FROM asset
       WHERE ${FieldConst.ID} $inIdSet
         AND ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.HISTOGRAM} IS NOT NULL
    """
    manyBySqlQuery(sql, List(idSet(assetIds), RequestContext.getRepository.persistedId)).map {
      rec =>
        rec(FieldConst.ID).asInstanceOf[String] -> Histogram.fromBytes(rec(FieldConst.Asset.HISTOGRAM).asInstanceOf[Array[Byte]])
    }.toMap

  override def getAssetsToRecycle(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]
    lockWhere(ofOriginals(withStacks(assetIds), areExternal = false), isRecycled = Some(false), triagedOnly = false)

  override def getAssetsToMove(assetIds: Set[String], isRecycled: Option[Boolean]): List[Asset] =
    if isRecycled.contains(false) then return getAssetsToRecycle(assetIds)
    if assetIds.isEmpty then return List.empty[Asset]

    // With the primaries that those in the Trash name, which are none of the move's unless it names them or hides them too
    val (stacks, values) = withStacks(assetIds, besides = primariesOf(assetIds))
    lockWhere(ofOriginals((stacks, values), areExternal = false), isRecycled = None, triagedOnly = false).filter {
      asset =>
        val isNamed = assetIds.contains(asset.persistedId)
        if asset.isRecycled then isNamed
        else isRecycled.isEmpty && (isNamed || asset.stackPrimaryId.exists(assetIds.contains))
    }

  override def lockLiveStacks(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]
    lockWhere(withStacks(assetIds), isRecycled = Some(false), triagedOnly = false)

  // By `asset_stack` alone
  override def getHiddenMeanwhile(locked: Set[String]): Set[String] =
    if locked.isEmpty || forUpdate.isEmpty then return Set.empty

    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.STACK_PRIMARY_ID} $inIdSet AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
    """
    val hidden = manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(locked)))
    hidden.map(_(FieldConst.ID).toString).filterNot(locked.contains).toSet

  override def getIdsWithStacks(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty

    val (stacks, values) = withStacks(assetIds)
    val sql = s"SELECT ${FieldConst.ID} FROM asset WHERE ${FieldConst.REPO_ID} = ? $stacks"
    idsOf(sql, RequestContext.getRepository.persistedId :: values)

  override def getExternalIds(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty
    changeableIds(ofOriginals(withStacks(assetIds), areExternal = true), isRecycled = false)

  override def getAssetsToSort(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]
    lockWhere(withStacks(assetIds), isRecycled = Some(false), triagedOnly = true)

  override def getTriaged(): List[Asset] = lockWhere(("", Nil), isRecycled = None, triagedOnly = true)

  override def getAssetsToShift(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]

    val (picked, values) = withStacks(assetIds)
    lockWhere(
      (s"$picked AND ${FieldConst.Asset.ORIGINAL_CREATED_AT} IS NOT NULL", values),
      isRecycled = Some(false),
      triagedOnly = false)

  override def getAssetsToRestore(assetIds: Set[String]): List[Asset] =
    lockWithPrimaries(assetIds).filter(asset => asset.isRecycled && assetIds.contains(asset.persistedId))

  override def getAssetsToPurge(assetIds: Option[Set[String]], recycledUpTo: Option[java.time.LocalDateTime]): List[Asset] =
    if assetIds.exists(_.isEmpty) then return List.empty[Asset]

    val (picked, pickedValues) = assetIds.fold(("", List.empty[Any]))(among)
    val (bounded, stamp) = recycledUpTo.fold(("", List.empty[Any])) {
      at =>
        val column = FieldConst.Asset.RECYCLED_AT
        (s" AND ($column IS NULL OR $column <= ?)", List(nativeUtcTimestamp(at.atOffset(java.time.ZoneOffset.UTC))))
    }
    lockWhere((picked + bounded, pickedValues ++ stamp), isRecycled = Some(true), triagedOnly = false)

  override def getIdsInTrash(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty
    changeableIds(among(assetIds), isRecycled = true)

  override def countDates(assetIds: Set[String]): DatesToShift =
    val (condition, values) = changeable(withStacks(assetIds), isRecycled = Some(false), triagedOnly = false)
    val date = FieldConst.Asset.ORIGINAL_CREATED_AT
    val sql = s"""
      SELECT COUNT(*) AS assets, COUNT($date) AS dated, MIN($date) AS earliest,
             COUNT(CASE WHEN ${FieldConst.ID} $inIdSet THEN NULL ELSE $date END) AS hidden
        FROM asset
       WHERE $condition
    """
    val rec = manyBySqlQuery(sql, idSet(assetIds) :: values).head
    val dated = getIntField(rec("dated"))
    DatesToShift(
      dated,
      undated = getIntField(rec("assets")) - dated,
      earliest = getDateTimeField(rec.get("earliest")),
      hidden = getIntField(rec("hidden")))

  override def getIdsInFolders(folderIds: Set[String]): Set[String] =
    if folderIds.isEmpty then return Set.empty

    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.FOLDER_ID} $inIdSet
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(folderIds)))
      .map(_(FieldConst.ID).asInstanceOf[String])
      .toSet

  // By `asset_external`
  override def getIdsOfExternalFolder(externalFolderId: String, liveOnly: Boolean): Set[String] =
    val live = if liveOnly then s"AND ${FieldConst.Asset.IS_RECYCLED} = FALSE" else ""
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.EXTERNAL_FOLDER_ID} = ? $live
    """
    idsOf(sql, List(RequestContext.getRepository.persistedId, externalFolderId))

  // By `asset_external`, counted where they are read rather than read, as a deleted External folder may have a great many
  override def countOfExternalFolder(externalFolderId: String): (Int, Int) =
    val sql = s"""
      SELECT ${FieldConst.Asset.IS_RECOVERABLE}, COUNT(*) AS n
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.EXTERNAL_FOLDER_ID} = ?
       GROUP BY ${FieldConst.Asset.IS_RECOVERABLE}
    """
    val counts = manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, externalFolderId))
      .map(rec => getBooleanField(rec(FieldConst.Asset.IS_RECOVERABLE)) -> getIntField(rec("n")))
      .toMap
    (counts.getOrElse(true, 0), counts.getOrElse(false, 0))

  // Each by the index that leads with the asset, as the purge's cascade reads them
  override def getWork(assetIds: Set[String]): AssetWork =
    if assetIds.isEmpty then return AssetWork(0, 0, 0, 0, 0)

    val F = FieldConst.Face
    val (named, isNamed) = ("person p", s"p.${FieldConst.ID} = t.${F.PERSON_ID} AND p.${FieldConst.Person.IS_NAMED} = TRUE")
    def countOf(column: String, table: String, where: String = "TRUE") =
      s"(SELECT COUNT(DISTINCT t.$column) FROM $table t WHERE t.${FieldConst.REPO_ID} = ? AND t.asset_id $inIdSet AND $where)"
    // The assets that are members, or whose removal kept the membership aside as they became recoverable
    def membersOf(table: String, kept: String) = s"""
      (SELECT COUNT(*) FROM (
         SELECT asset_id FROM $table WHERE ${FieldConst.REPO_ID} = ? AND asset_id $inIdSet
          UNION
         SELECT asset_id FROM recoverable_membership WHERE ${FieldConst.REPO_ID} = ? AND asset_id $inIdSet AND $kept IS NOT NULL
       ) AS m)"""
    val sql = s"""
      SELECT ${membersOf("album_asset", FieldConst.RecoverableMembership.ALBUM_ID)} AS in_albums,
             ${membersOf("location_asset", FieldConst.RecoverableMembership.LOCATION_ID)} AS at_locations,
             ${countOf("asset_id", "asset_edit", s"t.${FieldConst.AssetEdit.IS_EDITED} = TRUE")} AS edited,
             ${countOf(F.PERSON_ID, "face", s"EXISTS (SELECT 1 FROM $named WHERE $isNamed)")} AS people
    """
    val values = List(RequestContext.getRepository.persistedId, idSet(assetIds))
    val rec = executeAndGetOne(sql, List.fill(6)(values).flatten)
    def count(column: String): Int = getIntField(rec(column))
    AssetWork(assetIds.size, count("in_albums"), count("at_locations"), count("edited"), count("people"))

  /**
   * Share-locks the albums, and then the Locations, whose IDs each of the subselects names, in ID order, before rows that refer
   * to them are written: a delete of one that commits meanwhile would fail the write at its key. Each takes `values`. SQLite has
   * no row locks, and its one write connection already holds off a delete.
   */
  private def shareLockGroups(albumIds: String, locationIds: String, values: List[Any]): Unit =
    if forKeyShare.nonEmpty then
      for (table, ids) <- List("album" -> albumIds, "location" -> locationIds) do
        val sql = s"""
          SELECT ${FieldConst.ID}
            FROM $table
           WHERE ${FieldConst.REPO_ID} = ?
             AND ${FieldConst.ID} IN ($ids)
        ORDER BY ${FieldConst.ID}
             $forKeyShare
        """
        manyBySqlQuery(sql, RequestContext.getRepository.persistedId :: values): Unit

  // One statement whatever the number of assets, each read by the index that leads with the asset. The albums and Locations are
  // locked first, so the rows of one that is deleted meanwhile are gone by the time they are read
  override def keepMemberships(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val M = FieldConst.RecoverableMembership
    val values = List(RequestContext.getRepository.persistedId, idSet(assetIds))
    def groupsOf(table: String, group: String, asset: String): String =
      s"SELECT $group FROM $table WHERE ${FieldConst.REPO_ID} = ? AND $asset $inIdSet"
    shareLockGroups(
      groupsOf("album_asset", FieldConst.Album.ALBUM_ID, FieldConst.Album.ASSET_ID),
      groupsOf("location_asset", FieldConst.Location.LOCATION_ID, FieldConst.Location.ASSET_ID),
      values
    )

    val sql = s"""
      INSERT INTO recoverable_membership (${FieldConst.REPO_ID}, ${M.ASSET_ID}, ${M.ALBUM_ID}, ${M.LOCATION_ID})
      SELECT ${FieldConst.REPO_ID}, ${FieldConst.Album.ASSET_ID}, ${FieldConst.Album.ALBUM_ID}, NULL
        FROM album_asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Album.ASSET_ID} $inIdSet
       UNION ALL
      SELECT ${FieldConst.REPO_ID}, ${FieldConst.Location.ASSET_ID}, NULL, ${FieldConst.Location.LOCATION_ID}
        FROM location_asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Location.ASSET_ID} $inIdSet
    """
    updateByBySql(sql, values ::: values)

  // What was kept of the assets by the index that leads with the asset, each album and Location by its key
  override def returnMemberships(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val M = FieldConst.RecoverableMembership
    val values = List(RequestContext.getRepository.persistedId, idSet(assetIds))
    val kept = s"FROM recoverable_membership WHERE ${FieldConst.REPO_ID} = ? AND ${M.ASSET_ID} $inIdSet"
    val groups = List(
      ("album_asset", M.ALBUM_ID, FieldConst.Album.ALBUM_ID),
      ("location_asset", M.LOCATION_ID, FieldConst.Location.LOCATION_ID))
    def groupsKept(column: String): String = s"SELECT $column $kept AND $column IS NOT NULL"
    shareLockGroups(groupsKept(M.ALBUM_ID), groupsKept(M.LOCATION_ID), values)

    // Each group's rows in asset ID order, and each asset's in ID order, as an add writes them. The `WHERE` stays ahead of the
    // `ORDER BY`: SQLite reads an upsert after a `SELECT` with none as a join's `ON`
    val returned = groups.map {
      (membershipTable, keptColumn, column) =>
        val sql = s"""
          INSERT INTO $membershipTable (${FieldConst.REPO_ID}, $column, ${M.ASSET_ID})
          SELECT ${FieldConst.REPO_ID}, $keptColumn, ${M.ASSET_ID}
            $kept AND $keptColumn IS NOT NULL
           ORDER BY ${M.ASSET_ID}, $keptColumn
              ON CONFLICT DO NOTHING
        """
        updateByBySql(sql, values)
    }.sum
    updateByBySql(s"DELETE $kept", values): Unit
    returned

  // Streamed straight into the map, as the other reads of a whole Library's assets are
  override def getSizes(assetIds: Set[String]): Map[String, Long] =
    if assetIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT ${FieldConst.ID}, ${FieldConst.Asset.SIZE_BYTES}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    val sizes = Map.newBuilder[String, Long]
    foreachBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))) {
      rec => sizes += rec(FieldConst.ID).toString -> getLongField(rec(FieldConst.Asset.SIZE_BYTES)).get
    }: Unit
    sizes.result()

  override def getExportable(assetIds: Set[String], withTriaged: Boolean): List[Exportable] =
    if assetIds.isEmpty then return List.empty

    val A = FieldConst.Asset
    val T = FieldConst.AssetType
    val (picked, pickedValues) = withStacks(assetIds)
    val selection = if withTriaged then picked else s"$picked AND ${A.IS_TRIAGED} = FALSE"
    val (condition, values) = changeable((selection, pickedValues), isRecycled = Some(false), triagedOnly = false)
    val sql = s"""
      SELECT ${FieldConst.ID}, ${A.FILENAME}, ${A.FOLDER_ID}, ${A.EXTERNAL_FOLDER_ID}, ${T.MEDIA_TYPE}, ${T.MEDIA_SUBTYPE},
             ${T.MIME_TYPE}, ${A.SIZE_BYTES}, ${A.EDIT_REV}
        FROM asset
       WHERE $condition
    ORDER BY ${A.FILENAME_SORT}, ${FieldConst.ID}
    """
    collectBySqlQuery(sql, values) {
      rec =>
        Some(
          Exportable(
            assetId = rec(FieldConst.ID).toString,
            fileName = rec(A.FILENAME).toString,
            folderId = Option(rec(A.FOLDER_ID)).map(_.toString),
            externalFolderId = Option(rec(A.EXTERNAL_FOLDER_ID)).map(_.toString),
            assetType = AssetType(
              mediaType = rec(T.MEDIA_TYPE).toString,
              mediaSubtype = rec(T.MEDIA_SUBTYPE).toString,
              mime = rec(T.MIME_TYPE).toString),
            sizeBytes = getLongField(rec(A.SIZE_BYTES)).get,
            isEdited = getIntField(rec(A.EDIT_REV)) > 0
          ))
    }.kept

  // By `asset_01`
  override def getContentHolders(checksums: Set[String]): List[ContentHolder] =
    if checksums.isEmpty then return List.empty

    val sql = s"""
      SELECT ${FieldConst.ID}, ${FieldConst.Asset.CHECKSUM}, ${FieldConst.Asset.EXTERNAL_FOLDER_ID},
             ${FieldConst.Asset.IS_PIPELINE_PROCESSED}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
         AND ${FieldConst.Asset.CHECKSUM} $inIdSet
    """
    collectBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(checksums))) {
      rec =>
        Some(
          ContentHolder(
            assetId = rec(FieldConst.ID).toString,
            checksum = rec(FieldConst.Asset.CHECKSUM).toString,
            isExternal = rec(FieldConst.Asset.EXTERNAL_FOLDER_ID) != null,
            isPipelineProcessed = getBooleanField(rec(FieldConst.Asset.IS_PIPELINE_PROCESSED))
          ))
    }.kept

  // Only a recycled asset is ever marked for purging, so the recycled flag adds nothing to the match, but it narrows the read to
  // the Trash through the indexes led by (repository_id, is_recycled)
  override def getPurgePending(among: Option[Set[String]]): List[Asset] =
    val sql = s"""
      SELECT $assetWithoutBulkyMetadata
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_RECYCLED} = TRUE
         AND ${FieldConst.Asset.IS_PURGED} = TRUE
         AND ${FieldConst.Asset.IS_RECOVERABLE} = FALSE
         ${among.fold("")(_ => s"AND ${FieldConst.ID} $inIdSet")}
    """
    manyBySqlQuery(sql, RequestContext.getRepository.persistedId :: among.map(idSet).toList).map(makeModel)

  override def getOriginals: mutable.Map[String, Original] =
    val sql = s"""
      SELECT ${FieldConst.ID}, ${FieldConst.Asset.SIZE_BYTES}, ${FieldConst.Asset.CHECKSUM}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
         AND ${FieldConst.Asset.EXTERNAL_FOLDER_ID} IS NULL
    """
    val originals = mutable.HashMap[String, Original]()
    foreachBySqlQuery(sql, List(RequestContext.getRepository.persistedId)) {
      row =>
        originals(row(FieldConst.ID).toString) = Original(
          getLongField(row(FieldConst.Asset.SIZE_BYTES)).get,
          HexFormat.of().parseHex(row(FieldConst.Asset.CHECKSUM).toString))
    }: Unit
    originals

  override def lockUnpurged(assetId: String): Boolean =
    val sql = s"""
      SELECT id
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND id = ? AND ${FieldConst.Asset.IS_PURGED} = FALSE
      $forNoKeyUpdate
      """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).nonEmpty

  override def lockPurged(assetId: String): Boolean =
    val (sql, values) = lockPurgedStatement(assetId)
    manyBySqlQuery(sql, values).exists(_(FieldConst.ID).toString == assetId)

  /**
   * Public so the query-plan test can explain it. The `IN` finds the rows through their indexes: with the `OR` alone, SQLite
   * reads every asset of the Library when it has no statistics. PostgreSQL tests the `OR` again on a row that it waited for.
   */
  def lockPurgedStatement(assetId: String): (String, List[Any]) =
    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    val sql = s"""
      SELECT id
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND id IN (
               SELECT id FROM asset WHERE ${FieldConst.REPO_ID} = ? AND id = ?
               UNION ALL
               SELECT id FROM asset WHERE ${FieldConst.REPO_ID} = ? AND $primary = ?)
         AND ((id = ? AND ${FieldConst.Asset.IS_PURGED} = TRUE AND ${FieldConst.Asset.IS_RECOVERABLE} = FALSE) OR $primary = ?)
    ORDER BY id
      $forUpdate
      """
    val repositoryId = RequestContext.getRepository.persistedId
    (sql, List(repositoryId, repositoryId, assetId, repositoryId, assetId, assetId, assetId))

  override def leaveStackOf(primaryId: String): Int =
    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    val sql = s"UPDATE asset SET $primary = NULL WHERE ${FieldConst.REPO_ID} = ? AND $primary = ?"
    updateByBySql(sql, List(RequestContext.getRepository.persistedId, primaryId))

  override def lockRecoverable(assetId: String): Boolean =
    val sql = s"""
      SELECT id
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND id = ? AND ${FieldConst.Asset.IS_RECOVERABLE} = TRUE
      $forUpdate
      """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).nonEmpty

  override def lockRecoverableAmong(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return Nil

    val sql = s"""
      SELECT $assetWithoutBulkyMetadata
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
         AND ${FieldConst.Asset.IS_RECOVERABLE} = TRUE
    ORDER BY ${FieldConst.ID}
         $forUpdate
    """
    // Each row's map goes as its asset is built: a deleted External folder may have as many as its directory had files
    collectBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))(rec => Some(makeModel(rec))).kept

  override def endRecovery(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.IS_RECOVERABLE} = FALSE
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND ${FieldConst.Asset.IS_RECOVERABLE} = TRUE
    """
    updateByBySql(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def lockUnfinished(assetId: String): Boolean =
    val sql = s"""
      SELECT id
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND id = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = FALSE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
      $forUpdate
      """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).nonEmpty

  override def shareLockLive(assetIds: Set[String]): Unit = shareLock(assetIds, s"${FieldConst.Asset.IS_RECYCLED} = FALSE")

  override def shareLockRemaining(assetIds: Set[String]): Unit =
    shareLock(assetIds, s"(${FieldConst.Asset.IS_PURGED} = FALSE OR ${FieldConst.Asset.IS_RECOVERABLE} = TRUE)")

  /** Share-locks those of the assets that pass the test, in ID order */
  private def shareLock(assetIds: Set[String], test: String): Unit =
    // SQLite has no row locks, and its one write connection already holds off a recycle
    if assetIds.isEmpty || forKeyShare.isEmpty then return

    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
         AND $test
    ORDER BY ${FieldConst.ID}
         $forKeyShare
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))): Unit

  override def anySorted(assetIds: Set[String]): Boolean =
    if assetIds.isEmpty then return false

    val sql = s"""
      SELECT 1 AS found
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
         AND ${FieldConst.Asset.IS_TRIAGED} = FALSE
       LIMIT 1
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))).nonEmpty

  override def lockSequenceFrames(assetIds: Set[String], sequenceIds: Set[String]): List[Asset] =
    if assetIds.isEmpty && sequenceIds.isEmpty then return List.empty[Asset]

    // Both tests in one statement, so the rows are locked in one pass in ID order
    val (inSequences, sequenceValues) =
      if sequenceIds.isEmpty then ("", Nil) else (s" OR ${FieldConst.Asset.SEQUENCE_ID} $inIdSet", List(idSet(sequenceIds)))
    lockWhere(
      (s"AND (${FieldConst.ID} $inIdSet$inSequences)", idSet(assetIds) :: sequenceValues),
      isRecycled = None,
      triagedOnly = true)

  override def lockCompleted(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]
    lockWhere(among(assetIds), isRecycled = None, triagedOnly = false)

  override def lockWithPrimaries(assetIds: Set[String]): List[Asset] = lockCompleted(assetIds ++ primariesOf(assetIds))

  /**
   * Locks the repository's completed, unpurged assets ([[changeable]]) that `selection` picks, a test, empty for every row, and
   * its bind values, in ID order
   */
  private def lockWhere(selection: (String, List[Any]), isRecycled: Option[Boolean], triagedOnly: Boolean): List[Asset] =
    val (condition, values) = changeable(selection, isRecycled, triagedOnly)
    val sql = s"""
      SELECT $assetWithoutBulkyMetadata
        FROM asset
       WHERE $condition
    ORDER BY ${FieldConst.ID}
         $forUpdate
    """
    // Each row's map goes as its asset is built: a whole search can match every asset of the Library
    collectBySqlQuery(sql, values)(rec => Some(makeModel(rec))).kept

  /** The selection of these assets alone, for [[lockWhere]] and [[changeable]] */
  private def among(assetIds: Set[String]): (String, List[Any]) = (s"AND id $inIdSet", List(idSet(assetIds)))

  /**
   * The selection of these assets, and of `besides`, with the live ones that name one of these as their Stack's primary, or with
   * `ofTrash` those in the Trash too. One statement reads them all, by the key and by `asset_stack`, so a lock of them is one
   * pass in ID order.
   */
  private def withStacks(assetIds: Set[String], ofTrash: Boolean = false, besides: Set[String] = Set.empty): (String, List[Any]) =
    val live = if ofTrash then "" else s" AND ${FieldConst.Asset.IS_RECYCLED} = FALSE"
    (
      s"AND (id $inIdSet OR (${FieldConst.Asset.STACK_PRIMARY_ID} $inIdSet$live))",
      List(idSet(assetIds ++ besides), idSet(assetIds)))

  /**
   * The primaries that these assets name, read ahead of the statement that locks them: a subquery in its `OR` would have
   * PostgreSQL read every asset. What an asset names changes under the tree's turn alone, which the callers that go by it hold.
   */
  private def primariesOf(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty

    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    val sql =
      s"SELECT DISTINCT $primary FROM asset WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND $primary IS NOT NULL"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))).map(_(primary).toString).toSet

  /** Of a selection, the assets whose original the Library keeps, which are all that a user moves or recycles, or the others */
  private def ofOriginals(selection: (String, List[Any]), areExternal: Boolean): (String, List[Any]) =
    (s"${selection._1} AND ${FieldConst.Asset.EXTERNAL_FOLDER_ID} IS ${if areExternal then "NOT NULL" else "NULL"}", selection._2)

  /**
   * Which rows a library operation may change: the repository's completed, unpurged assets that `selection` picks, in the state
   * asked for; the condition and its bind values. What an operation locks and what is read of it beforehand are told by this one
   * condition. The flags are SQL literals, which each engine reads as its own boolean, so no bind value differs by engine.
   */
  private def changeable(selection: (String, List[Any]), isRecycled: Option[Boolean], triagedOnly: Boolean): (String, List[Any]) =
    val recycledFilter = isRecycled.fold("")(flag => s"AND ${FieldConst.Asset.IS_RECYCLED} = ${if flag then "TRUE" else "FALSE"}")
    val triagedFilter = if triagedOnly then s"AND ${FieldConst.Asset.IS_TRIAGED} = TRUE" else ""

    val condition = s"""${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
         ${selection._1}
         $recycledFilter
         $triagedFilter"""
    (condition, RequestContext.getRepository.persistedId :: selection._2)

  private def changeableIds(selection: (String, List[Any]), isRecycled: Boolean): Set[String] =
    val (condition, values) = changeable(selection, Some(isRecycled), triagedOnly = false)
    manyBySqlQuery(s"SELECT ${FieldConst.ID} FROM asset WHERE $condition", values)
      .map(_(FieldConst.ID).asInstanceOf[String])
      .toSet

  override def getSequenceCandidates(asset: Asset, gapMs: Int)(keep: Asset => Boolean): BaseDao.Collected[Asset] =
    sequenceCandidatesStatement(asset, gapMs).fold(BaseDao.Collected(List.empty[Asset], 0)) {
      (sql, values) => collectBySqlQuery(sql, values)(rec => Some(makeModel(rec)).filter(keep))
    }

  /**
   * Binds the repository, the asset's owner, then the asset's ID. A copy of what `SequenceRule.isDated` and `isUndated` share,
   * with the owner `SequenceRule.matches` requires, to spare reading full rows; the rule stays the authority, so change both
   * together. The flags are literals so the partial triage index is read. `is_recycled` is left to each statement, as only the
   * dated one's index holds it.
   */
  private val sequenceCandidatesWhere: String = s"""
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.OWNER_USER_ID} = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND ${FieldConst.Asset.IS_TRIAGED} = TRUE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
         AND ${FieldConst.ID} <> ?
         AND ${FieldConst.AssetType.MEDIA_TYPE} = 'image'
         AND ${FieldConst.Asset.DURATION_MS} IS NULL
         AND ${FieldConst.Asset.PERCEPTUAL_HASH} IS NOT NULL"""

  /**
   * Public so the query-plan tests can explain it. Each calendar day of the window leads the triage capture-day index and the
   * timestamp seeks within it. `is_recycled` is probed for both values: an asset recycled from triage keeps its Sequence, so a
   * burst frame imported meanwhile still joins it. Not locked, as the undated statement is not: the matches are locked through
   * [[lockSequenceFrames]] before they are stamped. The source test completes the copy of `SequenceRule.isDated`; the size and
   * camera tests copy `SequenceRule.matches`, so a window of a wide gap holds only the frames that could pair, not every one shot
   * meanwhile, nor another account's. The caller streams the rows, so only the matches' embeddings are held.
   */
  def sequenceCandidatesStatement(asset: Asset, gapMs: Int): Option[(String, List[Any])] =
    asset.originalCreatedAt.map {
      capturedAt =>
        val from = capturedAt.minus(gapMs, ChronoUnit.MILLIS)
        val to = capturedAt.plus(gapMs, ChronoUnit.MILLIS)
        val days = Iterator.iterate(from.toLocalDate)(_.plusDays(1)).takeWhile(!_.isAfter(to.toLocalDate)).toList
        val sources = SequenceRule.CameraClockSources.map(_.dbValue).toList.sorted
        def placeholders(values: List[?]): String = values.map(_ => "?").mkString(", ")
        // The same camera model, or both naming none
        val deviceModel = jsonText(FieldConst.Asset.PUBLIC_METADATA, FieldConst.PublicMetadata.DEVICE_MODEL)
        val (sameCamera, cameraValues) =
          asset.publicMetadata.deviceModel.fold((s"$deviceModel IS NULL", Nil))(model => (s"$deviceModel = ?", List(model)))

        val sql = s"""
          SELECT $candidateColumns
            FROM asset
      $sequenceCandidatesWhere
             AND ${FieldConst.Asset.IS_RECYCLED} IN (FALSE, TRUE)
             AND ${dayOf(FieldConst.Asset.ORIGINAL_CREATED_AT)} IN (${placeholders(days)})
             AND ${FieldConst.Asset.ORIGINAL_CREATED_AT} BETWEEN ? AND ?
             AND ${FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE} IN (${placeholders(sources)})
             AND ${FieldConst.Asset.WIDTH} = ?
             AND ${FieldConst.Asset.HEIGHT} = ?
             AND $sameCamera
        """

        val values = RequestContext.getRepository.persistedId :: asset.ownerUserId :: asset.persistedId ::
          days.map(nativeLocalDate) :::
          List(nativeLocalDateTime(from), nativeLocalDateTime(to)) ::: sources ::: List(
            asset.width,
            asset.height) ::: cameraValues
        (sql, values)
    }

  override def getUndatedSequenceMatches(asset: Asset, limit: Int)(keep: Asset => Boolean): BaseDao.Collected[Asset] =
    val (sql, values) = undatedSequenceCandidatesStatement(asset, limit)
    collectBySqlQuery(sql, values)(rec => Some(makeModel(rec)).filter(keep))

  /**
   * Public so the query-plan tests can explain it. The asset's owner and size are one run of the partial index
   * `asset_triage_undated`, walked from the newest and stopped at the limit, so an undated import's cost is bounded by the limit
   * whatever else triage holds, another account's frames included (below the limit PostgreSQL may bitmap-scan and sort instead,
   * at the same cost). The capture-time and size tests complete the copy of `SequenceRule.isUndated`. Not locked: Sequence
   * writers take turns through [[lockSequences]], and the matches are re-read locked through [[lockSequenceFrames]] before they
   * are stamped. The caller streams the rows, so only the matches' embeddings are held.
   */
  def undatedSequenceCandidatesStatement(asset: Asset, limit: Int): (String, List[Any]) =
    val sql = s"""
      SELECT $candidateColumns
        FROM asset
  $sequenceCandidatesWhere
         AND ${FieldConst.Asset.ORIGINAL_CREATED_AT} IS NULL
         AND ${FieldConst.Asset.WIDTH} = ?
         AND ${FieldConst.Asset.HEIGHT} = ?
    ORDER BY ${FieldConst.CREATED_AT} DESC, ${FieldConst.ID} DESC
       LIMIT ?
    """
    (sql, List(RequestContext.getRepository.persistedId, asset.ownerUserId, asset.persistedId, asset.width, asset.height, limit))

  override def countSequenceMembers(sequenceIds: Set[String]): List[SequenceMembers] =
    if sequenceIds.isEmpty then return List.empty[SequenceMembers]

    val sql = s"""
      SELECT ${FieldConst.Asset.SEQUENCE_ID}, COUNT(*) AS members, MIN(${FieldConst.Asset.ORIGINAL_CREATED_AT}) AS first_captured_at
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.SEQUENCE_ID} $inIdSet
       GROUP BY ${FieldConst.Asset.SEQUENCE_ID}
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(sequenceIds))).map(toSequenceMembers)

  private def toSequenceMembers(rec: Map[String, AnyRef]): SequenceMembers =
    SequenceMembers(
      sequenceId = rec(FieldConst.Asset.SEQUENCE_ID).toString,
      members = getLongField(rec("members")).get.toInt,
      firstCapturedAt = getDateTimeField(rec.get("first_captured_at"))
    )

  override def getSequencesToCurate(owner: Option[String]): List[QueuedSequence] =
    val (sql, values) = sequencesToCurateStatement(owner)
    manyBySqlQuery(sql, values).map {
      rec =>
        val members = toSequenceMembers(rec)
        QueuedSequence(members.sequenceId, members.members, members.firstCapturedAt, rec("cover_id").toString)
    }

  override def countSequencesToCurate(owner: Option[String]): Int =
    val (sql, values) = countSequencesToCurateStatement(owner)
    getLongField(executeAndGetOne(sql, values)("sequences")).get.toInt

  override def getSequenceFrames(sequenceId: String, limit: Int, owner: Option[String]): List[Asset] =
    val (sql, values) = sequenceFramesStatement(sequenceId, limit, owner)
    manyBySqlQuery(sql, values).map(makeModel)

  override def countSequenceFrames(sequenceId: String, owner: Option[String]): Int =
    val (sql, values) = countSequenceFramesStatement(sequenceId, owner)
    getLongField(executeAndGetOne(sql, values)("frames")).get.toInt

  override def countOwnedSequenceFrames(sequenceIds: Set[String], owner: String): Map[String, Int] =
    if sequenceIds.isEmpty then return Map.empty

    val (frames, values) = liveFramesOfSequences(inIdSet, Some(owner))
    val sql = s"SELECT ${FieldConst.Asset.SEQUENCE_ID}, COUNT(*) AS frames $frames GROUP BY ${FieldConst.Asset.SEQUENCE_ID}"
    manyBySqlQuery(sql, idSet(sequenceIds) :: values).map {
      rec => rec(FieldConst.Asset.SEQUENCE_ID).toString.trim -> getLongField(rec("frames")).get.toInt
    }.toMap

  /** The first capture of a Sequence's frames, which the queue is ordered by; none for an undated Sequence */
  private val firstCapture = s"MIN(${FieldConst.Asset.ORIGINAL_CREATED_AT})"

  /** Keeps `owner`'s frames alone, for an account that curates only its own; `table` is the alias `asset` is read under */
  private def ownerTest(owner: Option[String], table: String = "asset"): (String, List[Any]) =
    owner.fold(("", Nil))(id => (s"AND $table.${FieldConst.Asset.OWNER_USER_ID} = ?", List(id)))

  /**
   * Counted over the live frames alone. `sequence_id IS NOT NULL` lets the partial index `asset_sequence` answer it, so the cost
   * scales with the rows that have a Sequence, not with the library.
   */
  private def sequencesToCurate(owner: Option[String]): (String, List[Any]) =
    val (byOwner, ownerValues) = ownerTest(owner)
    val sql = s"""
      SELECT ${FieldConst.Asset.SEQUENCE_ID},
             COUNT(*) AS members,
             $firstCapture AS first_captured_at
        FROM asset
       WHERE ${FieldConst.Asset.SEQUENCE_ID} IS NOT NULL
         AND ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
         $byOwner
       GROUP BY ${FieldConst.Asset.SEQUENCE_ID}
      HAVING COUNT(*) >= ${C.Curation.MIN_FRAMES}
    """
    (sql, RequestContext.getRepository.persistedId :: ownerValues)

  /**
   * Public so the query-plan tests can explain it. NULL sorts first on SQLite and last on PostgreSQL, so `IS NULL` puts undated
   * Sequences last on both. The cover, the first live frame in [[sequenceFramesStatement]]'s order, is a correlated subquery read
   * once per queued Sequence; the count statement leaves it out, as the toolbar reads the count after every mutation.
   */
  def sequencesToCurateStatement(owner: Option[String] = None): (String, List[Any]) =
    val capturedAt = FieldConst.Asset.ORIGINAL_CREATED_AT
    val (coverByOwner, coverOwnerValues) = ownerTest(owner, "cover")
    val cover = s"""
      (SELECT cover.${FieldConst.ID}
         FROM asset AS cover
        WHERE cover.${FieldConst.Asset.SEQUENCE_ID} = to_curate.${FieldConst.Asset.SEQUENCE_ID}
          AND cover.${FieldConst.REPO_ID} = ?
          AND cover.${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
          AND cover.${FieldConst.Asset.IS_RECYCLED} = FALSE
          AND cover.${FieldConst.Asset.IS_PURGED} = FALSE
          $coverByOwner
        ORDER BY cover.$capturedAt IS NULL, cover.$capturedAt, cover.${FieldConst.CREATED_AT}, cover.${FieldConst.ID}
        LIMIT 1) AS cover_id
    """
    val (toCurate, toCurateValues) = sequencesToCurate(owner)
    val sql = s"""
      SELECT to_curate.*, $cover
        FROM ($toCurate) AS to_curate
       ORDER BY first_captured_at IS NULL, first_captured_at, ${FieldConst.Asset.SEQUENCE_ID}
    """
    // The cover's placeholders come first in the text
    (sql, (RequestContext.getRepository.persistedId :: coverOwnerValues) ++ toCurateValues)

  /** Public so the query-plan tests can explain it */
  def countSequencesToCurateStatement(owner: Option[String] = None): (String, List[Any]) =
    val (toCurate, values) = sequencesToCurate(owner)
    (s"SELECT COUNT(*) AS sequences FROM ($toCurate) AS to_curate", values)

  /**
   * The `FROM` of the live frames whose Sequence passes `sequenceTest`, which may go on with `OR` (it is parenthesized); its
   * values follow the test's
   */
  private def liveFramesOfSequences(sequenceTest: String, owner: Option[String] = None): (String, List[Any]) =
    val (byOwner, ownerValues) = ownerTest(owner)
    val sql = s"""
        FROM asset
       WHERE (${FieldConst.Asset.SEQUENCE_ID} $sequenceTest)
         AND ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
         AND ${FieldConst.Asset.IS_PURGED} = FALSE
         $byOwner
    """
    (sql, RequestContext.getRepository.persistedId :: ownerValues)

  /**
   * Public so the query-plan tests can explain it. The order is `CurationRule.captureOrder`'s; the import time breaks ties ahead
   * of the random ID, so undated frames come in upload order.
   */
  def sequenceFramesStatement(sequenceId: String, limit: Int, owner: Option[String] = None): (String, List[Any]) =
    val capturedAt = FieldConst.Asset.ORIGINAL_CREATED_AT
    val (frames, values) = liveFramesOfSequences("= ?", owner)
    val sql = s"""
      SELECT $assetWithoutBulkyMetadata $frames
       ORDER BY $capturedAt IS NULL, $capturedAt, ${FieldConst.CREATED_AT}, ${FieldConst.ID}
       LIMIT $limit
    """
    (sql, sequenceId :: values)

  /** Public so the query-plan tests can explain it */
  def countSequenceFramesStatement(sequenceId: String, owner: Option[String] = None): (String, List[Any]) =
    val (frames, values) = liveFramesOfSequences("= ?", owner)
    (s"SELECT COUNT(*) AS frames $frames", sequenceId :: values)

  override def lockSequences(): Unit = advisoryLock(s"sequences:${RequestContext.getRepository.persistedId}")

  override def lockLiveFrames(sequenceIds: Set[String], assetIds: Set[String]): List[Asset] =
    if sequenceIds.isEmpty && assetIds.isEmpty then return List.empty[Asset]

    val (sql, values) = liveSequenceMembersStatement(sequenceIds, assetIds)
    manyBySqlQuery(sql, values).map(makeModel)

  /**
   * Public so the query-plan tests can explain it. The live frames of the Sequences and those among `assetIds`, in one pass in ID
   * order, as the library operations' locking select is, so a resolve that locks its whole set with its Picks' Sequences here
   * cannot deadlock with them.
   */
  def liveSequenceMembersStatement(sequenceIds: Set[String], assetIds: Set[String] = Set.empty): (String, List[Any]) =
    val ofTheSet = s"$inIdSet OR ${FieldConst.ID} $inIdSet OR ${FieldConst.Asset.STACK_PRIMARY_ID} $inIdSet"
    val (frames, values) = liveFramesOfSequences(if assetIds.isEmpty then inIdSet else ofTheSet)
    val tested = idSet(sequenceIds) :: (if assetIds.isEmpty then Nil else List.fill(2)(idSet(assetIds)))
    (s"SELECT $assetWithoutBulkyMetadata $frames ORDER BY ${FieldConst.ID} $forUpdate", tested ::: values)

  override def clearSequence(assetIds: Set[String]): Int =
    if assetIds.isEmpty then return 0

    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.SEQUENCE_ID} = NULL
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet
    """
    updateByBySql(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def setSequence(assetIds: Set[String], sequenceId: String): Int =
    if assetIds.isEmpty then return 0

    // Only a row still in triage takes a Sequence: a candidate sorted out of triage meanwhile is left as it is
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.SEQUENCE_ID} = ?
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND ${FieldConst.Asset.IS_TRIAGED} = TRUE
    """
    updateByBySql(sql, List(sequenceId, RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def repointSequences(fromIds: Set[String], toId: String): Int =
    if fromIds.isEmpty then return 0

    // A row marked for purging is left as it is: it is in no locking select, and its delete is under way
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.SEQUENCE_ID} = ?
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.SEQUENCE_ID} $inIdSet AND ${FieldConst.Asset.IS_PURGED} = FALSE
    """
    updateByBySql(sql, List(toId, RequestContext.getRepository.persistedId, idSet(fromIds)))

  // Not by `changeable`, as a Recoverable asset is marked for purging
  override def lockStacks(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]

    val (stacks, values) = withStacks(assetIds, ofTrash = true)
    val sql = s"""
      SELECT $assetWithoutBulkyMetadata
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND (${FieldConst.Asset.IS_PURGED} = FALSE OR ${FieldConst.Asset.IS_RECOVERABLE} = TRUE)
         $stacks
    ORDER BY ${FieldConst.ID}
         $forUpdate
    """
    collectBySqlQuery(sql, RequestContext.getRepository.persistedId :: values)(rec => Some(makeModel(rec))).kept

  /** An ID in a row of [[jsonRows]]. Without the cast PostgreSQL would compare it as text, not by the assets' key. */
  private def jsonRowId(alias: String, column: String): String = s"CAST(${jsonRowColumn(alias, column)} AS CHAR(36))"

  override def setStackPrimaries(primaryOf: Map[String, Option[String]], sequenceOf: Map[String, Option[String]]): Int =
    require(sequenceOf.keySet.subsetOf(primaryOf.keySet), "A Sequence is written with the primary alone")
    if primaryOf.isEmpty then return 0

    val sequence = FieldConst.Asset.SEQUENCE_ID
    val columns = List(FieldConst.ID, FieldConst.Asset.STACK_PRIMARY_ID, sequence)
    val (sequences, inSequences) =
      if sequenceOf.isEmpty then ("", Nil)
      else
        val named = jsonRowId("named", sequence)
        val set = s", $sequence = CASE WHEN asset.${FieldConst.ID} $inIdSet THEN $named ELSE asset.$sequence END"
        (set, List(idSet(sequenceOf.keySet)))
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.STACK_PRIMARY_ID} = ${jsonRowId("named", FieldConst.Asset.STACK_PRIMARY_ID)}$sequences
        FROM ${jsonRows("named", columns, json = Set.empty)}
       WHERE asset.${FieldConst.ID} = ${jsonRowId("named", FieldConst.ID)} AND asset.${FieldConst.REPO_ID} = ?
    """
    val rows = primaryOf.map {
      (assetId, primaryId) =>
        val row = ujson.Obj(FieldConst.ID -> assetId)
        primaryId.foreach(row(FieldConst.Asset.STACK_PRIMARY_ID) = _)
        sequenceOf.get(assetId).flatten.foreach(row(sequence) = _)
        row
    }
    updateByBySql(sql, inSequences ::: List(jsonRowsBind(rows), RequestContext.getRepository.persistedId))

  override def getStack(primaryId: String): List[String] =
    val (stack, values) = withStacks(Set(primaryId))
    val taken = FieldConst.Asset.ORIGINAL_CREATED_AT
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.IS_RECYCLED} = FALSE $stack
    ORDER BY CASE WHEN ${FieldConst.Asset.STACK_PRIMARY_ID} IS NULL THEN 0 ELSE 1 END,
             CASE WHEN $taken IS NULL THEN 1 ELSE 0 END, $taken, ${FieldConst.ID}
    """
    manyBySqlQuery(sql, RequestContext.getRepository.persistedId :: values).map(_(FieldConst.ID).toString)

  // By `asset_stack` alone
  override def countHiddenBy(primaryIds: Set[String]): Map[String, Int] =
    if primaryIds.isEmpty then return Map.empty

    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    val sql = s"""
      SELECT $primary, COUNT(*) AS n
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND $primary $inIdSet AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
    GROUP BY $primary
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(primaryIds)))
      .map(rec => rec(primary).toString -> getIntField(rec("n")))
      .toMap

  // The only asset statements without repository_id: these three act on an account across every Library
  override def countOwnedBy(accountId: String): Int =
    val sql = s"SELECT COUNT(*) AS assets FROM asset WHERE ${FieldConst.Asset.OWNER_USER_ID} = ?"
    getLongField(executeAndGetOne(sql, List(accountId))("assets")).get.toInt

  override def reassignOwner(fromAccountId: String, toAccountId: String): Int =
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.OWNER_USER_ID} = ?
       WHERE ${inIdOrder(s"${FieldConst.Asset.OWNER_USER_ID} = ?")}
    """
    updateByBySql(sql, List(toAccountId, fromAccountId))

  override def rewriteImporterRecords(snapshot: AccountSnapshot): Int =
    val (sql, values) = rewriteImporterRecordsStatement(snapshot)
    updateByBySql(sql, values)

  /** Public so the query-plan tests can explain it: it finds the account's assets through `asset_importer` */
  def rewriteImporterRecordsStatement(snapshot: AccountSnapshot): (String, List[Any]) =
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.ORIGINAL_OWNER} = $jsonFunc
       WHERE ${inIdOrder(s"${jsonText(FieldConst.Asset.ORIGINAL_OWNER, "id")} = ?")}
    """
    (sql, List(ujson.write(snapshot.toJson), snapshot.id))

  /**
   * The rows passing `test`, locked in ID order by a subquery before the update writes them, as a library operation locks its
   * rows: an update's own scan would lock them in its scan's order, and two writers of the same rows in different orders can
   * deadlock
   */
  private def inIdOrder(test: String): String =
    s"${FieldConst.ID} IN (SELECT ${FieldConst.ID} FROM asset WHERE $test ORDER BY ${FieldConst.ID} $forNoKeyUpdate)"

  def updateMetadata(assetId: String, metadata: UserMetadata, deletedFields: Set[String]): Int =
    val existingMetadata = getUserMetadata(assetId)
    logger.trace(s"Updating $existingMetadata with $metadata")
    val newData = (existingMetadata.data ++ metadata.data).filterNot(m => deletedFields.contains(m._1))
    val newMetadata = new UserMetadata(newData)
    logger.trace(s"New metadata -> $newMetadata")

    setUserMetadata(assetId, newMetadata)
