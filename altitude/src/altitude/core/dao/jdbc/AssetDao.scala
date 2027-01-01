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
import altitude.core.dao.AssetDao.HAS_KNOWN_TIME
import altitude.core.dao.AssetDao.Original
import altitude.core.dao.AssetDao.Standing
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.BulkyMetadata
import altitude.core.models.AccountSnapshot
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.AssetWork
import altitude.core.models.CaptureDateSource
import altitude.core.models.DatesToShift
import altitude.core.models.ExtractedMetadata
import altitude.core.models.Histogram
import altitude.core.models.ImageQuality
import altitude.core.models.LibraryChange.DateTaken
import altitude.core.models.PerceptualHash
import altitude.core.models.PublicMetadata
import altitude.core.models.QueuedSequence
import altitude.core.models.SceneEmbeddings
import altitude.core.models.SceneModel
import altitude.core.models.SequenceMembers
import altitude.core.util.JsonCodec
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.SequenceRule
import altitude.core.util.SortKey
import altitude.core.util.Util

object AssetDao:
  // PostgreSQL refuses a jsonb array over 256 MB, which a million assets bound in one statement would come near
  private val JSON_ROWS_PER_STATEMENT = 50_000

abstract class AssetDao(val config: Config) extends BaseDao[Asset] with altitude.core.dao.AssetDao:
  final override val tableName = "asset"

  final override type Row[T[_]] = AssetRow[T]
  final override protected def table: Table[Row] = AssetRow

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
      version = row.version,
      fileKey = row.fileKey,
      storedBytes = row.storedBytes,
      needsPreview = row.needsPreview,
      createdAt = row.createdAt.map(toLocalDateTime)
    )

  private def assetTypeOf(rec: Map[String, AnyRef]): AssetType =
    AssetType(
      mediaType = rec(FieldConst.AssetType.MEDIA_TYPE).asInstanceOf[String],
      mediaSubtype = rec(FieldConst.AssetType.MEDIA_SUBTYPE).asInstanceOf[String],
      mime = rec(FieldConst.AssetType.MIME_TYPE).asInstanceOf[String]
    )

  override protected def makeModel(rec: Map[String, AnyRef]): Asset =
    Asset(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      ownerUserId = rec(FieldConst.Asset.OWNER_USER_ID).asInstanceOf[String],
      originalOwner = JsonCodec.read[AccountSnapshot](rec(FieldConst.Asset.ORIGINAL_OWNER).toString),
      fileName = rec(FieldConst.Asset.FILENAME).asInstanceOf[String],
      checksum = rec(FieldConst.Asset.CHECKSUM).asInstanceOf[String],
      assetType = assetTypeOf(rec),
      width = rec(FieldConst.Asset.WIDTH).asInstanceOf[Int],
      height = rec(FieldConst.Asset.HEIGHT).asInstanceOf[Int],
      durationMs = getLongField(rec(FieldConst.Asset.DURATION_MS)),
      sizeBytes = getLongField(rec(FieldConst.Asset.SIZE_BYTES)).get,
      extractedMetadata = getJsonFromColumn(rec.get(FieldConst.Asset.EXTRACTED_METADATA).orNull): ExtractedMetadata,
      publicMetadata = getJsonFromColumn(rec(FieldConst.Asset.PUBLIC_METADATA)): PublicMetadata,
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
      sceneEmbeddings = SceneEmbeddings(
        dinov2 = rec.get(SceneModel.Dinov2.column).flatMap(getVectorField),
        siglip2 = rec.get(SceneModel.Siglip2.column).flatMap(getVectorField)),
      sequenceId = Option(rec(FieldConst.Asset.SEQUENCE_ID)).map(_.toString),
      stackPrimaryId = Option(rec(FieldConst.Asset.STACK_PRIMARY_ID)).map(_.toString),
      version = getIntField(rec(FieldConst.Asset.VERSION)),
      fileKey = rec(FieldConst.Asset.FILE_KEY).toString,
      storedBytes = getLongField(rec(FieldConst.Asset.STORED_BYTES)).get,
      needsPreview = getBooleanField(rec(FieldConst.Asset.NEEDS_PREVIEW)),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def queryNotRecycled(q: Query): QueryResult[Asset] =
    queryRecords(q.add(FieldConst.Asset.IS_RECYCLED -> false))

  override def queryRecycled(q: Query): QueryResult[Asset] =
    queryRecords(q.add(FieldConst.Asset.IS_RECYCLED -> true))

  override def queryAll(q: Query): QueryResult[Asset] =
    queryRecords(q)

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

  override def getFileKey(assetId: String): Option[String] =
    val sql = s"""
      SELECT ${FieldConst.Asset.FILE_KEY}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).headOption
      .map(_(FieldConst.Asset.FILE_KEY).toString)

  override def add(asset: Asset): Asset =
    val sql = s"""
        INSERT INTO asset (
             ${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Asset.OWNER_USER_ID}, ${FieldConst.Asset.ORIGINAL_OWNER},
             ${FieldConst.Asset.CHECKSUM}, ${FieldConst.Asset.FILE_KEY},
             ${FieldConst.Asset.FILENAME}, ${FieldConst.Asset.FILENAME_SORT}, ${FieldConst.Asset.SIZE_BYTES},
             ${FieldConst.Asset.STORED_BYTES},
             ${FieldConst.AssetType.MEDIA_TYPE}, ${FieldConst.AssetType.MEDIA_SUBTYPE}, ${FieldConst.AssetType.MIME_TYPE},
             ${FieldConst.Asset.FOLDER_ID}, ${FieldConst.Asset.IS_TRIAGED}, ${FieldConst.Asset.ORIGINAL_CREATED_AT}, ${FieldConst.Asset.ORIGINAL_CREATED_AT_SOURCE},
             ${FieldConst.Asset.LATITUDE}, ${FieldConst.Asset.LONGITUDE},
             ${FieldConst.CREATED_AT},
             ${FieldConst.Asset.WIDTH}, ${FieldConst.Asset.HEIGHT}, ${FieldConst.Asset.AREA_SIZE}, ${FieldConst.Asset.DURATION_MS},
             ${FieldConst.Asset.EXTRACTED_METADATA}, ${FieldConst.Asset.PUBLIC_METADATA})
            VALUES(?, ?, ?, $jsonFunc, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, $jsonFunc, $jsonFunc)
    """

    val id = asset.id match
      case Some(id) => id
      case None => BaseDao.genId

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
      asset.fileKey,
      asset.fileName,
      SortKey.of(asset.fileName).bytes,
      asset.sizeBytes,
      asset.sizeBytes,
      asset.assetType.mediaType,
      asset.assetType.mediaSubtype,
      asset.assetType.mime,
      Option(asset.folderId).filter(_.nonEmpty).orNull,
      asset.isTriaged,
      capture,
      captureSource,
      latitude,
      longitude,
      // The column's default on SQLite has whole seconds, so assets imported within one second would lose their order
      nativeUtcTimestamp(Util.utcNow),
      asset.width,
      asset.height,
      areaOf(asset),
      durationMs,
      asset.extractedMetadata.toJson.toString,
      asset.publicMetadata.toJson.toString
    )

    addRecord(sql, sqlVals)
    asset.copy(id = Some(id), storedBytes = asset.sizeBytes)

  private val assetWithoutBulkyMetadata: String = AssetRow.columnList(BulkyMetadata.Omitted)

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

  override def setOfFile(asset: Asset): Int = writeOfFile(asset, Nil)

  // `setOfFile` cannot name these columns too: SQLite's `asset_updated_at` goes by the columns named, changed or not
  override def setLatestVersion(asset: Asset): Int =
    writeOfFile(
      asset,
      List(
        FieldConst.Asset.VERSION -> asset.version,
        FieldConst.Asset.FILENAME -> asset.fileName,
        FieldConst.Asset.FILENAME_SORT -> SortKey.of(asset.fileName).bytes,
        FieldConst.Asset.NEEDS_DUPLICATE_CHECK -> true
      )
    )

  private def writeOfFile(asset: Asset, others: List[(String, Any)]): Int =
    val (measurements, measured) = measurementsOf(asset)
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.CHECKSUM} = ?,
             ${FieldConst.Asset.FILE_KEY} = ?,
             ${FieldConst.Asset.SIZE_BYTES} = ?,
             ${FieldConst.Asset.STORED_BYTES} = ?,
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
             ${others.map(_._1 + " = ?, ").mkString}
             $measurements
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?
    """
    val ofFile = List[Any](
      asset.checksum,
      asset.fileKey,
      asset.sizeBytes,
      asset.storedBytes,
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
    updateByBySql(
      sql,
      ofFile ::: others.map(_._2) ::: measured ::: List(RequestContext.getRepository.persistedId, asset.persistedId))

  private def areaOf(asset: Asset): Long = asset.width.toLong * asset.height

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

  override def setDates(dates: Map[String, DateTaken]): Int =
    dates.grouped(AssetDao.JSON_ROWS_PER_STATEMENT).map(setDatesOfGroup).sum

  private def setDatesOfGroup(dates: Map[String, DateTaken]): Int =
    val A = FieldConst.Asset
    val columns = List(FieldConst.ID, A.ORIGINAL_CREATED_AT, A.ORIGINAL_CREATED_AT_SOURCE)
    val sql = s"""
      UPDATE asset
         SET ${A.ORIGINAL_CREATED_AT} = ${jsonRowDateTime("dated", A.ORIGINAL_CREATED_AT)},
             ${A.ORIGINAL_CREATED_AT_SOURCE} = ${jsonRowColumn("dated", A.ORIGINAL_CREATED_AT_SOURCE)},
             ${FieldConst.UPDATED_AT} = ?
        FROM ${jsonRows("dated", columns, json = Set.empty)}
       WHERE asset.${FieldConst.ID} = ${jsonRowId("dated", FieldConst.ID)} AND asset.${FieldConst.REPO_ID} = ?
    """
    val rows = dates.toList.map {
      (assetId, date) =>
        val row = ujson.Obj(FieldConst.ID -> assetId)
        date.at.foreach(at => row(A.ORIGINAL_CREATED_AT) = nativeLocalDateTime(at).toString)
        date.source.foreach(source => row(A.ORIGINAL_CREATED_AT_SOURCE) = source.dbValue)
        row
    }
    updateByBySql(sql, List(nativeUtcTimestamp(Util.utcNow), jsonRowsBind(rows), RequestContext.getRepository.persistedId))

  override def stampUpdated(assetIds: Set[String]): Unit =
    if assetIds.nonEmpty then
      val sql = s"UPDATE asset SET ${FieldConst.UPDATED_AT} = ? WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet"
      updateByBySql(sql, List(nativeUtcTimestamp(Util.utcNow), RequestContext.getRepository.persistedId, idSet(assetIds))): Unit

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
    assets.grouped(AssetDao.JSON_ROWS_PER_STATEMENT).map(putBackGroup(_, recycledAt)).sum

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

  override def setMerged(assets: List[Asset]): Unit =
    val A = FieldConst.Asset
    val sql = s"""
      UPDATE asset
         SET ${A.FOLDER_ID} = ?, ${A.IS_TRIAGED} = ?, ${A.SEQUENCE_ID} = ?, ${A.STACK_PRIMARY_ID} = ?,
             ${A.ORIGINAL_CREATED_AT} = ?, ${A.ORIGINAL_CREATED_AT_SOURCE} = ?, ${A.LATITUDE} = ?, ${A.LONGITUDE} = ?,
             ${A.PUBLIC_METADATA} = $jsonFunc
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?
    """
    val rows = assets.map {
      asset =>
        List[Any](
          Option(asset.folderId).filter(_.nonEmpty).orNull,
          nativeBool(asset.isTriaged),
          asset.sequenceId.orNull,
          asset.stackPrimaryId.orNull,
          asset.originalCreatedAt.map(nativeLocalDateTime).orNull,
          asset.originalCreatedAtSource.map(_.dbValue).orNull,
          asset.latitude.map(Double.box).orNull,
          asset.longitude.map(Double.box).orNull,
          asset.publicMetadata.toJson.toString,
          RequestContext.getRepository.persistedId,
          asset.persistedId
        )
    }
    batchBySql(sql, rows): Unit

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

  override def getNeedingCleanup: List[String] =
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.NEEDS_CLEANUP} = TRUE
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId)).map(_(FieldConst.ID).toString)

  override def setNeedsCleanup(assetId: String, needsCleanup: Boolean): Int =
    val sql = s"UPDATE asset SET ${FieldConst.Asset.NEEDS_CLEANUP} = ? WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} = ?"
    updateByBySql(sql, List(nativeBool(needsCleanup), RequestContext.getRepository.persistedId, assetId))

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

  override def getLiveIdsWithStacks(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty
    changeableIds(withStacks(assetIds), isRecycled = false)

  // PostgreSQL's FOR UPDATE misses rows that came to match while it waited for its locks, so a second read has to find them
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
      (s"$picked AND ${FieldConst.Asset.ORIGINAL_CREATED_AT} IS NOT NULL AND $HAS_KNOWN_TIME", values),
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
    val timed = s"CASE WHEN $HAS_KNOWN_TIME THEN $date END"
    val sql = s"""
      SELECT COUNT(*) AS assets, COUNT($date) AS dated, COUNT($timed) AS timed, MIN($timed) AS earliest,
             COUNT(CASE WHEN ${FieldConst.ID} $inIdSet THEN NULL ELSE $timed END) AS hidden
        FROM asset
       WHERE $condition
    """
    val rec = manyBySqlQuery(sql, idSet(assetIds) :: values).head
    val dated = getIntField(rec("dated"))
    val timedCount = getIntField(rec("timed"))
    DatesToShift(
      timed = timedCount,
      dateOnly = dated - timedCount,
      undated = getIntField(rec("assets")) - dated,
      earliest = getDateTimeField(rec.get("earliest")),
      hidden = getIntField(rec("hidden"))
    )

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

  override def countByFolder(assetIds: Set[String]): Map[Option[String], Int] =
    if assetIds.isEmpty then return Map.empty

    val sql = s"""
      SELECT ${FieldConst.Asset.FOLDER_ID}, COUNT(*) AS assets
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
    GROUP BY ${FieldConst.Asset.FOLDER_ID}
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .map(rec => Option(rec(FieldConst.Asset.FOLDER_ID)).map(_.toString) -> getIntField(rec("assets")))
      .toMap

  override def getIdsOfExternalFolder(externalFolderId: String, liveOnly: Boolean): Set[String] =
    val live = if liveOnly then s"AND ${FieldConst.Asset.IS_RECYCLED} = FALSE" else ""
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.EXTERNAL_FOLDER_ID} = ? $live
    """
    idsOf(sql, List(RequestContext.getRepository.persistedId, externalFolderId))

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

  override def getWork(assetIds: Set[String]): AssetWork =
    if assetIds.isEmpty then return AssetWork(0, 0, 0, 0)

    val F = FieldConst.Face
    val (named, isNamed) = ("person p", s"p.${FieldConst.ID} = t.${F.PERSON_ID} AND p.${FieldConst.Person.IS_NAMED} = TRUE")
    def membersOf(table: String, kept: String) = s"""
      (SELECT COUNT(*) FROM (
         SELECT asset_id FROM $table WHERE ${FieldConst.REPO_ID} = ? AND asset_id $inIdSet
          UNION
         SELECT asset_id FROM recoverable_membership WHERE ${FieldConst.REPO_ID} = ? AND asset_id $inIdSet AND $kept IS NOT NULL
       ) AS m)"""
    val sql = s"""
      SELECT ${membersOf("album_asset", FieldConst.RecoverableMembership.ALBUM_ID)} AS in_albums,
             ${membersOf("location_asset", FieldConst.RecoverableMembership.LOCATION_ID)} AS at_locations,
             (SELECT COUNT(DISTINCT t.${F.PERSON_ID})
                FROM face t
               WHERE t.${FieldConst.REPO_ID} = ? AND t.asset_id $inIdSet AND EXISTS (SELECT 1 FROM $named WHERE $isNamed)) AS people
    """
    val values = List(RequestContext.getRepository.persistedId, idSet(assetIds))
    val rec = executeAndGetOne(sql, List.fill(5)(values).flatten)
    def count(column: String): Int = getIntField(rec(column))
    AssetWork(assetIds.size, count("in_albums"), count("at_locations"), count("people"))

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
    val (picked, pickedValues) = withStacks(assetIds)
    val selection = if withTriaged then picked else s"$picked AND ${A.IS_TRIAGED} = FALSE"
    val (condition, values) = changeable((selection, pickedValues), isRecycled = Some(false), triagedOnly = false)
    val sql = s"""
      SELECT ${FieldConst.ID}, ${A.FILENAME}, ${A.FOLDER_ID}, ${A.EXTERNAL_FOLDER_ID}, ${A.SIZE_BYTES}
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
            sizeBytes = getLongField(rec(A.SIZE_BYTES)).get
          ))
    }.kept

  override def getContentHolders(checksums: Set[String]): List[ContentHolder] =
    if checksums.isEmpty then return List.empty

    val sql = s"""
      SELECT ${FieldConst.ID}, ${FieldConst.Asset.CHECKSUM}, ${FieldConst.Asset.EXTERNAL_FOLDER_ID},
             ${FieldConst.Asset.IS_PIPELINE_PROCESSED}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Asset.IS_RECYCLED} = FALSE
         AND ${FieldConst.Asset.CHECKSUM} $inIdSet
       UNION
      SELECT a.${FieldConst.ID}, v.${FieldConst.AssetVersion.CHECKSUM}, a.${FieldConst.Asset.EXTERNAL_FOLDER_ID},
             a.${FieldConst.Asset.IS_PIPELINE_PROCESSED}
        FROM asset_version v
        JOIN asset a ON a.${FieldConst.REPO_ID} = v.${FieldConst.REPO_ID} AND a.${FieldConst.ID} = v.${FieldConst.AssetVersion.ASSET_ID}
       WHERE v.${FieldConst.REPO_ID} = ?
         AND a.${FieldConst.Asset.IS_RECYCLED} = FALSE
         AND v.${FieldConst.AssetVersion.CHECKSUM} $inIdSet
    """
    val ofLibrary = List(RequestContext.getRepository.persistedId, idSet(checksums))
    collectBySqlQuery(sql, ofLibrary ::: ofLibrary) {
      rec =>
        Some(
          ContentHolder(
            assetId = rec(FieldConst.ID).toString,
            checksum = rec(FieldConst.Asset.CHECKSUM).toString,
            isExternal = rec(FieldConst.Asset.EXTERNAL_FOLDER_ID) != null,
            isPipelineProcessed = getBooleanField(rec(FieldConst.Asset.IS_PIPELINE_PROCESSED))
          ))
    }.kept

  override def getPurgePending(among: Option[Set[String]]): List[Asset] =
    // The purge mark implies is_recycled, but the planner cannot know: without that test, no index narrows the read to the Trash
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

  override def getOriginals: mutable.Map[String, List[Original]] =
    val V = FieldConst.AssetVersion
    val sql = s"""
      SELECT DISTINCT v.${V.ASSET_ID}, v.${V.FILE_KEY}, v.${FieldConst.AssetType.MEDIA_TYPE},
             v.${FieldConst.AssetType.MEDIA_SUBTYPE}, v.${FieldConst.AssetType.MIME_TYPE}, v.${V.SIZE_BYTES}, v.${V.CHECKSUM}
        FROM asset_version v
        JOIN asset a ON a.${FieldConst.REPO_ID} = v.${FieldConst.REPO_ID} AND a.${FieldConst.ID} = v.${V.ASSET_ID}
       WHERE v.${FieldConst.REPO_ID} = ?
         AND a.${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
         AND a.${FieldConst.Asset.IS_PURGED} = FALSE
    """
    val originals = mutable.HashMap[String, List[Original]]()
    foreachBySqlQuery(sql, List(RequestContext.getRepository.persistedId)) {
      row =>
        val assetId = row(V.ASSET_ID).toString
        val original = Original(
          row(V.FILE_KEY).toString,
          assetTypeOf(row),
          getLongField(row(V.SIZE_BYTES)).get,
          HexFormat.of().parseHex(row(V.CHECKSUM).toString)
        )
        originals(assetId) = original :: originals.getOrElse(assetId, Nil)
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

  def lockPurgedStatement(assetId: String): (String, List[Any]) =
    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    // With the OR alone, SQLite reads every asset of the Library when it has no statistics. With the IN alone, PostgreSQL would
    // not test again a row that changed while it waited for the lock.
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

  override def shareLockLive(assetIds: Set[String]): Unit =
    lockRows(assetIds, forKeyShare, s"AND ${FieldConst.Asset.IS_RECYCLED} = FALSE")

  override def shareLockRemaining(assetIds: Set[String]): Unit =
    lockRows(assetIds, forKeyShare, s"AND (${FieldConst.Asset.IS_PURGED} = FALSE OR ${FieldConst.Asset.IS_RECOVERABLE} = TRUE)")

  override def lockInAnyState(assetIds: Set[String]): Unit = lockRows(assetIds, forNoKeyUpdate, "")

  private def lockRows(assetIds: Set[String], lock: String, test: String): Unit =
    if assetIds.isEmpty || lock.isEmpty then return

    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.ID} $inIdSet
         $test
    ORDER BY ${FieldConst.ID}
         $lock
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

    val (inSequences, sequenceValues) =
      if sequenceIds.isEmpty then ("", Nil) else (s" OR ${FieldConst.Asset.SEQUENCE_ID} $inIdSet", List(idSet(sequenceIds)))
    lockWhere(
      (s"AND (${FieldConst.ID} $inIdSet$inSequences)", idSet(assetIds) :: sequenceValues),
      isRecycled = None,
      triagedOnly = true,
      lock = forNoKeyUpdate)

  override def lockCompleted(assetIds: Set[String]): List[Asset] =
    if assetIds.isEmpty then return List.empty[Asset]
    lockWhere(among(assetIds), isRecycled = None, triagedOnly = false)

  override def lockWithPrimaries(assetIds: Set[String]): List[Asset] = lockCompleted(assetIds ++ primariesOf(assetIds))

  private def lockWhere(
      selection: (String, List[Any]),
      isRecycled: Option[Boolean],
      triagedOnly: Boolean,
      lock: String = forUpdate): List[Asset] =
    val (condition, values) = changeable(selection, isRecycled, triagedOnly)
    val sql = s"""
      SELECT $assetWithoutBulkyMetadata
        FROM asset
       WHERE $condition
    ORDER BY ${FieldConst.ID}
         $lock
    """
    collectBySqlQuery(sql, values)(rec => Some(makeModel(rec))).kept

  private def among(assetIds: Set[String]): (String, List[Any]) = (s"AND id $inIdSet", List(idSet(assetIds)))

  private def withStacks(assetIds: Set[String], ofTrash: Boolean = false, besides: Set[String] = Set.empty): (String, List[Any]) =
    val live = if ofTrash then "" else s" AND ${FieldConst.Asset.IS_RECYCLED} = FALSE"
    (
      s"AND (id $inIdSet OR (${FieldConst.Asset.STACK_PRIMARY_ID} $inIdSet$live))",
      List(idSet(assetIds ++ besides), idSet(assetIds)))

  // A statement of its own: as a subquery in the OR of the locking select, it would make PostgreSQL read every asset
  private def primariesOf(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty

    val primary = FieldConst.Asset.STACK_PRIMARY_ID
    val sql =
      s"SELECT DISTINCT $primary FROM asset WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND $primary IS NOT NULL"
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds))).map(_(primary).toString).toSet

  private def ofOriginals(selection: (String, List[Any]), areExternal: Boolean): (String, List[Any]) =
    (s"${selection._1} AND ${FieldConst.Asset.EXTERNAL_FOLDER_ID} IS ${if areExternal then "NOT NULL" else "NULL"}", selection._2)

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

  def sequenceCandidatesStatement(asset: Asset, gapMs: Int): Option[(String, List[Any])] =
    asset.originalCreatedAt.map {
      capturedAt =>
        val from = capturedAt.minus(gapMs, ChronoUnit.MILLIS)
        val to = capturedAt.plus(gapMs, ChronoUnit.MILLIS)
        val days = Iterator.iterate(from.toLocalDate)(_.plusDays(1)).takeWhile(!_.isAfter(to.toLocalDate)).toList
        val sources = SequenceRule.CameraClockSources.map(_.dbValue).toList.sorted
        def placeholders(values: List[?]): String = values.map(_ => "?").mkString(", ")
        val deviceModel = jsonText(FieldConst.Asset.PUBLIC_METADATA, FieldConst.PublicMetadata.DEVICE_MODEL)
        val (sameCamera, cameraValues) =
          asset.publicMetadata.deviceModel.fold((s"$deviceModel IS NULL", Nil))(model => (s"$deviceModel = ?", List(model)))

        // `IN (FALSE, TRUE)` drops no row: is_recycled comes before the day in the index, which cannot seek to the day without it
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
        QueuedSequence(
          members.sequenceId,
          members.members,
          members.firstCapturedAt,
          coverId = rec("cover_id").toString,
          coverFileKey = rec("cover_file_key").toString)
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

  private val firstCapture = s"MIN(${FieldConst.Asset.ORIGINAL_CREATED_AT})"

  private def ownerTest(owner: Option[String], table: String = "asset"): (String, List[Any]) =
    owner.fold(("", Nil))(id => (s"AND $table.${FieldConst.Asset.OWNER_USER_ID} = ?", List(id)))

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

  def sequencesToCurateStatement(owner: Option[String] = None): (String, List[Any]) =
    val capturedAt = FieldConst.Asset.ORIGINAL_CREATED_AT
    val sequenceId = FieldConst.Asset.SEQUENCE_ID
    val (frameByOwner, frameOwnerValues) = ownerTest(owner, "frame")
    val firstFrame = s"""
      (SELECT frame.${FieldConst.ID}
         FROM asset AS frame
        WHERE frame.$sequenceId = to_curate.$sequenceId
          AND frame.${FieldConst.REPO_ID} = ?
          AND frame.${FieldConst.Asset.IS_PIPELINE_PROCESSED} = TRUE
          AND frame.${FieldConst.Asset.IS_RECYCLED} = FALSE
          AND frame.${FieldConst.Asset.IS_PURGED} = FALSE
          $frameByOwner
        ORDER BY frame.$capturedAt IS NULL, frame.$capturedAt, frame.${FieldConst.CREATED_AT}, frame.${FieldConst.ID}
        LIMIT 1)
    """
    val (toCurate, toCurateValues) = sequencesToCurate(owner)
    val repositoryId = RequestContext.getRepository.persistedId
    val sql = s"""
      SELECT to_curate.*, cover.${FieldConst.ID} AS cover_id, cover.${FieldConst.Asset.FILE_KEY} AS cover_file_key
        FROM ($toCurate) AS to_curate
        JOIN asset AS cover ON cover.${FieldConst.REPO_ID} = ? AND cover.${FieldConst.ID} = $firstFrame
       ORDER BY first_captured_at IS NULL, first_captured_at, to_curate.$sequenceId
    """
    (sql, toCurateValues ++ (repositoryId :: repositoryId :: frameOwnerValues))

  def countSequencesToCurateStatement(owner: Option[String] = None): (String, List[Any]) =
    val (toCurate, values) = sequencesToCurate(owner)
    (s"SELECT COUNT(*) AS sequences FROM ($toCurate) AS to_curate", values)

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

  def sequenceFramesStatement(sequenceId: String, limit: Int, owner: Option[String] = None): (String, List[Any]) =
    val capturedAt = FieldConst.Asset.ORIGINAL_CREATED_AT
    val (frames, values) = liveFramesOfSequences("= ?", owner)
    val sql = s"""
      SELECT $assetWithoutBulkyMetadata $frames
       ORDER BY $capturedAt IS NULL, $capturedAt, ${FieldConst.CREATED_AT}, ${FieldConst.ID}
       LIMIT $limit
    """
    (sql, sequenceId :: values)

  def countSequenceFramesStatement(sequenceId: String, owner: Option[String] = None): (String, List[Any]) =
    val (frames, values) = liveFramesOfSequences("= ?", owner)
    (s"SELECT COUNT(*) AS frames $frames", sequenceId :: values)

  override def lockSequences(): Unit = advisoryLock(s"sequences:${RequestContext.getRepository.persistedId}")

  override def lockLiveFrames(sequenceIds: Set[String], assetIds: Set[String]): List[Asset] =
    if sequenceIds.isEmpty && assetIds.isEmpty then return List.empty[Asset]

    val (sql, values) = liveSequenceMembersStatement(sequenceIds, assetIds)
    manyBySqlQuery(sql, values).map(makeModel)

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

    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.SEQUENCE_ID} = ?
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet AND ${FieldConst.Asset.IS_TRIAGED} = TRUE
    """
    updateByBySql(sql, List(sequenceId, RequestContext.getRepository.persistedId, idSet(assetIds)))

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

  // Without the cast PostgreSQL compares the ID as text, which the primary key's index cannot serve
  private def jsonRowId(alias: String, column: String): String = s"CAST(${jsonRowColumn(alias, column)} AS CHAR(36))"

  override def setStackPrimaries(primaryOf: Map[String, Option[String]], leavingSequence: Set[String]): Int =
    require(leavingSequence.subsetOf(primaryOf.keySet), "A Sequence is written with the primary alone")
    if primaryOf.isEmpty then return 0

    val sequence = FieldConst.Asset.SEQUENCE_ID
    val columns = List(FieldConst.ID, FieldConst.Asset.STACK_PRIMARY_ID)
    val (sequences, leaving) =
      if leavingSequence.isEmpty then ("", Nil)
      else
        val set = s", $sequence = CASE WHEN asset.${FieldConst.ID} $inIdSet THEN NULL ELSE asset.$sequence END"
        (set, List(idSet(leavingSequence)))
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
        row
    }
    updateByBySql(sql, leaving ::: List(jsonRowsBind(rows), RequestContext.getRepository.persistedId))

  override def getStack(primaryId: String): List[String] =
    liveOfStack(primaryId, FieldConst.ID).map(_(FieldConst.ID).toString)

  override def getStackMembers(primaryId: String): List[Asset] =
    liveOfStack(primaryId, assetWithoutBulkyMetadata).map(makeModel)

  private def liveOfStack(primaryId: String, columns: String): List[Map[String, AnyRef]] =
    val (stack, values) = withStacks(Set(primaryId))
    val taken = FieldConst.Asset.ORIGINAL_CREATED_AT
    val sql = s"""
      SELECT $columns
        FROM asset
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.Asset.IS_RECYCLED} = FALSE $stack
    ORDER BY CASE WHEN ${FieldConst.Asset.STACK_PRIMARY_ID} IS NULL THEN 0 ELSE 1 END,
             CASE WHEN $taken IS NULL THEN 1 ELSE 0 END, $taken, ${FieldConst.ID}
    """
    manyBySqlQuery(sql, RequestContext.getRepository.persistedId :: values)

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

  override def deleteNext(after: String, limit: Int, hiddenInStacks: Boolean): Option[String] =
    val repositoryId = RequestContext.getRepository.persistedId
    val hidden = if hiddenInStacks then s"AND ${FieldConst.Asset.STACK_PRIMARY_ID} IS NOT NULL" else ""
    val sql = s"""
      SELECT ${FieldConst.ID}
        FROM $tableName
       WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} > ? $hidden
    ORDER BY ${FieldConst.ID}
       LIMIT ? $forUpdate
    """
    val ids = manyBySqlQuery(sql, List(repositoryId, after, limit)).map(_(FieldConst.ID).toString)
    if ids.nonEmpty then
      updateByBySql(
        s"DELETE FROM $tableName WHERE ${FieldConst.REPO_ID} = ? AND ${FieldConst.ID} $inIdSet",
        List(repositoryId, idSet(ids.toSet))): Unit
    ids.lastOption

  override def countOwnedBy(accountId: String): Int =
    val sql = s"SELECT COUNT(*) AS assets FROM asset WHERE ${FieldConst.Asset.OWNER_USER_ID} = ?"
    getLongField(executeAndGetOne(sql, List(accountId))("assets")).get.toInt

  override def lockOfAccount(accountId: String): Unit =
    if forNoKeyUpdate.nonEmpty then
      val V = FieldConst.AssetVersion
      val sql = s"""
        SELECT ${FieldConst.ID}
          FROM asset
         WHERE ${FieldConst.ID} IN (
                 SELECT ${FieldConst.ID} FROM asset WHERE ${FieldConst.Asset.OWNER_USER_ID} = ?
                  UNION
                 SELECT ${V.ASSET_ID} FROM asset_version WHERE ${V.CREATED_BY_ACCOUNT_ID} = ?)
      ORDER BY ${FieldConst.ID}
           $forNoKeyUpdate
      """
      manyBySqlQuery(sql, List(accountId, accountId)): Unit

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

  def rewriteImporterRecordsStatement(snapshot: AccountSnapshot): (String, List[Any]) =
    val sql = s"""
      UPDATE asset
         SET ${FieldConst.Asset.ORIGINAL_OWNER} = $jsonFunc
       WHERE ${inIdOrder(s"${jsonText(FieldConst.Asset.ORIGINAL_OWNER, "id")} = ?")}
    """
    (sql, List(ujson.write(snapshot.toJson), snapshot.id))

  // PostgreSQL's UPDATE locks rows in the order it scans them, so without the ordered subquery it can deadlock with another
  // writer of the same rows
  private def inIdOrder(test: String): String =
    s"${FieldConst.ID} IN (SELECT ${FieldConst.ID} FROM asset WHERE $test ORDER BY ${FieldConst.ID} $forNoKeyUpdate)"
