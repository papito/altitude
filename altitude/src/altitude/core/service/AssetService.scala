package altitude.core.service

import com.drew.imaging.ImageProcessingException
import java.io.InputStream
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.sql.SQLException
import javax.imageio.ImageIO
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.collection.mutable
import scala.util.Try
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.ImageException
import altitude.core.NotFoundException
import altitude.core.SceneEmbedderClosedException
import altitude.core.dao.AssetDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.DetailPanelData
import altitude.core.models.DetectedFaces
import altitude.core.models.MimedPreviewData
import altitude.core.models.PerceptualHash
import altitude.core.models.Picture
import altitude.core.models.SceneModel
import altitude.core.util.ImageMeasurement
import altitude.core.util.ImageUtil
import altitude.core.util.ImageUtil.makeImageThumbnail
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.Util

object AssetService:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * An original as `open` opens it, or none when it is gone, or is there and cannot be read: its permissions, its disk or its
   * server do not let it, which is worth a warning, as a file that is gone is not
   */
  def opened(open: => FileChannel): Option[FileChannel] =
    try Some(open)
    catch
      case _: NoSuchFileException => None
      case unreadable: IOException =>
        // It names the file, whose name on the disk may hold control characters
        logger.warn(s"An original cannot be read: ${Util.printable(unreadable)}")
        None

class AssetService(val app: Altitude) extends BaseService[Asset]:
  override protected val dao: AssetDao = app.DAO.asset

  def getByChecksum(checksum: String): Option[Asset] =
    txManager.asReadOnly {
      val q = new Query(params = Map(FieldConst.Asset.CHECKSUM -> checksum))
      val existing = query(q)
      if existing.nonEmpty then Some(existing.records.head) else None
    }

  /** Into the folder and out of the trash, without a recycle stamp (`AssetDao.moveTo`); how many rows changed */
  def moveTo(assetIds: Set[String], folderId: String): Int =
    txManager.withTransaction {
      dao.moveTo(assetIds, folderId)
    }

  /** Which of these contents a live asset holds (`asset_01` allows one each), read in one statement whatever their number */
  def liveChecksums(checksums: Set[String]): Set[String] = liveWithContent(checksums).map(_.checksum).toSet

  /** The live assets that hold these contents, one each, those still being imported included */
  def liveWithContent(checksums: Set[String]): List[AssetDao.ContentHolder] =
    if checksums.isEmpty then Nil else txManager.asReadOnly(dao.getContentHolders(checksums))

  /** An External asset is refused, as its name is its file's */
  def rename(assetId: String, newFilename: String): Asset =
    txManager.withTransaction {
      val asset: Asset = getById(assetId)

      if asset.isExternal then throw IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
      if asset.isRecycled then throw IllegalOperationException(s"Cannot rename an asset in the Trash: [$asset]")
      renamed(assetId, newFilename)
    }

  /**
   * The asset under the name, as [[rename]] gives it one, and as the file of an External asset has it once it is renamed, then in
   * the folder `folderId` if one is given, as where that file was moved to: the row is written once, with both
   */
  private[service] def renamed(assetId: String, newFilename: String, folderId: Option[String] = None): Asset =
    txManager.withTransaction {
      val asset: Asset = getById(assetId)
      logger.debug(s"Renaming asset [$assetId] from [${asset.fileName}] to [$newFilename]")

      // The DAO writes the name's sort key with it
      updateById(assetId, Map(FieldConst.Asset.FILENAME -> newFilename) ++ folderId.map(FieldConst.Asset.FOLDER_ID -> _))
      val renamed = asset.copy(fileName = newFilename, folderId = folderId.getOrElse(asset.folderId))

      // The Search document holds the words of the file name
      app.service.search.reindexAsset(renamed)
      renamed
    }

  override def query(q: Query): QueryResult[Asset] =
    txManager.asReadOnly {
      dao.queryNotRecycled(q)
    }

  def queryRecycled(q: Query): QueryResult[Asset] =
    txManager.asReadOnly {
      dao.queryRecycled(q)
    }

  def queryAll(q: Query): QueryResult[Asset] =
    txManager.asReadOnly {
      dao.queryAll(q)
    }

  def getDanglingAssets: List[Asset] =
    txManager.asReadOnly {
      val danglingAssets = dao.queryAll(new Query(Map(FieldConst.Asset.IS_PIPELINE_PROCESSED -> false)))
      danglingAssets.records
    }

  /**
   * Stores the pipeline's measurements and embeddings in the same update that marks the import complete, so an asset is never
   * complete without them. Each stays NULL where the pipeline did not measure or embed. An asset not in the context Library is a
   * `NotFoundException`, never completed silently.
   */
  def markAsCompleted(asset: Asset): Asset =
    txManager.withTransaction {
      BaseService.requireFound(dao.tableName, asset.persistedId, dao.markAsCompleted(asset)): Unit
      asset.copy(isPipelineProcessed = true)
    }

  /**
   * Writes what is read off the file of an asset that the Library has, as the file is now (`AssetDao.setOfFile`), and answers the
   * asset. A content that another live asset has is a `DuplicateException`.
   */
  def setOfFile(asset: Asset): Asset =
    txManager.withTransaction {
      val updated =
        try dao.setOfFile(asset)
        catch case ex: SQLException if BaseDao.violates(ex, AssetDao.LIVE_CHECKSUM_INDEX) => throw DuplicateException()
      BaseService.requireFound(dao.tableName, asset.persistedId, updated): Unit
      getById(asset.persistedId)
    }

  /**
   * Measures and embeds a still image, and its detected faces' sharpness, over one upright decode of the staged file; any other
   * asset comes back as is. The Faces that a refresh keeps count in the score as those detected do. The metrics are derived and
   * NULL is a state every reader handles, so a failed measurement is logged and the asset imports unmeasured rather than being
   * dropped. The embedder fails a model at a time the same way, so an image can carry one embedding and not the other. Touches no
   * database.
   *
   * A file that cannot be read is no failed measurement either: nothing measures the asset again, so one read that fails for a
   * moment would leave it unmeasured for good. Its `UnreadableFileException` is thrown on, and the import fails, to be tried
   * again.
   *
   * A closed Scene embedder is no failed measurement: the server is stopping, and the image would be stored for good as one the
   * models could not embed. Its `SceneEmbedderClosedException` is thrown on, so the stage drops the asset and its file fails.
   */
  def measureImage(dataAsset: AssetWithData): AssetWithData =
    val asset = dataAsset.asset
    if !asset.isStillImage then
      logger.debug(s"Not measuring $asset")
      return dataAsset

    val detected = dataAsset.detectedFaces.toList.flatMap(_.faces)
    val faces = dataAsset.refresh.flatMap(_.keptFaces).getOrElse(detected.map(_._1))
    val bytes = dataAsset.bytes
    try
      val image = ImageUtil.matFromBytes(bytes)
      val (measurement, embeddings) =
        try (ImageMeasurement.measure(image, faces), app.sceneEmbedder.embed(image, asset.fileName))
        finally image.release()
      val quality = measurement.quality
      logger.debug(
        s"Measured $asset: score ${quality.score}, sharpness ${quality.sharpness}, hash ${measurement.hash}, " +
          s"embedded by ${SceneModel.values.filter(embeddings.of(_).isDefined).map(_.name).mkString(", ")}")
      dataAsset.copy(
        asset = asset.copy(
          imageQuality = Some(quality),
          perceptualHash = Some(measurement.hash),
          histogram = Some(measurement.histogram),
          sceneEmbeddings = embeddings),
        detectedFaces = dataAsset.detectedFaces.map(_ => DetectedFaces(measurement.faces.zip(detected.map(_._2))))
      )
    catch
      case closed: SceneEmbedderClosedException => throw closed
      case NonFatal(e) =>
        logger.warn(s"Could not measure ${asset.fileName}, importing it unmeasured", e)
        dataAsset

  /**
   * Whether the file has the picture that the asset was made from, whatever else of it is new: its metadata, or how it is
   * encoded. A still image has if it is of the size and the perceptual hash of the asset. A Video and an animated image have no
   * hash, so one has if it is of the size and the length of the asset, and makes the very Preview that the asset has. A file of
   * another kind has not, and neither has one that no decoder takes or an asset that was not measured, of which it cannot be
   * told.
   */
  def hasPictureOf(asset: Asset, dataAsset: AssetWithData): Boolean = picturesOf(dataAsset, List(Picture.of(asset))).nonEmpty

  /**
   * Those of the pictures that the file has, each told as [[hasPictureOf]] tells one: the file's header is read once for all of
   * them, and the file is decoded once at most, for those of its media type, size and length alone. A file that cannot be read is
   * an `IOException`.
   */
  def picturesOf(dataAsset: AssetWithData, among: List[Picture]): List[Picture] =
    // Each is read once, as the first picture asks for it, and a failure is kept as well, for every picture that asks after it
    lazy val dimensions = Try(getDimensionsAndDuration(dataAsset))
    lazy val hash = Try(perceptualHashOf(dataAsset.bytes))
    lazy val preview = Try(genPreviewData(dataAsset.copy(asset = dataAsset.asset.copy(durationMs = dimensions.get._3))))
    among.filter {
      picture =>
        try
          val (width, height, durationMs) = dimensions.get
          dataAsset.asset.assetType.mediaType == picture.mediaType &&
          (width, height, durationMs) == (picture.width, picture.height, picture.durationMs) && {
            if picture.isStillImage then picture.perceptualHash.contains(hash.get)
            else java.util.Arrays.equals(preview.get, getPreview(picture.assetId).data)
          }
        catch
          case unreadable: IOException => throw unreadable
          case NonFatal(failure) =>
            logger.debug(s"It cannot be told whether a file has the picture of asset [${picture.assetId}]: $failure")
            false
    }

  private def perceptualHashOf(bytes: Array[Byte]): PerceptualHash =
    val image = ImageUtil.matFromBytes(bytes)
    try ImageMeasurement.hashOf(image)
    finally image.release()

  private def genPreviewData(dataAsset: AssetWithData): Array[Byte] =
    dataAsset.asset.assetType.mediaType match
      case "image" =>
        makeImageThumbnail(dataAsset.bytes, C.AssetView.PREVIEW_BOX_PIXELS)
      case "video" =>
        // One of the Video's Sampled frames, upright already
        val frame = app.service.video.previewFrame(dataAsset.path, videoDuration(dataAsset))
        try makeImageThumbnail(frame.image, orientation = 1, C.AssetView.PREVIEW_BOX_PIXELS)
        finally frame.image.release()
      case _ => new Array[Byte](0)

  /**
   * The size and, for a Video or an animated GIF, the length. An image's are read from its header, without decoding it, so its
   * size is the stored one, not turned by its EXIF orientation ([[uprightSize]] is); a Video's size has the container's rotation
   * applied, so a portrait phone recording is portrait.
   */
  def getDimensionsAndDuration(dataAsset: AssetWithData): (Int, Int, Option[Long]) /* width, height, duration */ =
    dataAsset.asset.assetType.mediaType match
      case "image" =>
        val input = ImageIO.createImageInputStream(dataAsset.path.toFile)
        try
          val readers = ImageIO.getImageReaders(input)
          if !readers.hasNext then throw ImageException(s"No image reader takes ${dataAsset.path}")
          val reader = readers.next()
          try
            // Seekable and with metadata, so a GIF's frames can be counted and their delays read
            reader.setInput(input)
            // GIF alone: a multi-page TIFF also holds several images, and is no animation
            val durationMs = if reader.getFormatName == "gif" then ImageUtil.gifPlayingTimeMs(reader) else None
            (reader.getWidth(0), reader.getHeight(0), durationMs)
          catch case ex: IOException => throw ImageException(s"Cannot read the header of ${dataAsset.path}: ${ex.getMessage}")
          finally reader.dispose()
        finally input.close()
      case "video" =>
        val info = app.service.video.probe(dataAsset.path)
        (info.width, info.height, Some(info.durationMs))
      case _ =>
        (0, 0, None)

  /** The asset's once the pipeline has extracted it, else probed from the file */
  def videoDuration(dataAsset: AssetWithData): Long =
    dataAsset.asset.durationMs.getOrElse(app.service.video.probe(dataAsset.path).durationMs)

  def addPreview(dataAsset: AssetWithData): Option[MimedPreviewData] = madePreview(dataAsset)(app.service.fileStore.addPreview)

  /** Makes the Preview of a file that its asset is to be refreshed from, for [[LibraryService.completeRefresh]] to publish */
  def stagePreview(dataAsset: AssetWithData): Unit = madePreview(dataAsset)(app.service.fileStore.stagePreview): Unit

  private def madePreview(dataAsset: AssetWithData)(store: MimedPreviewData => Unit): Option[MimedPreviewData] =
    val previewData: Array[Byte] = genPreviewData(dataAsset)

    previewData.length match
      case size if size > 0 =>
        logger.trace(s"Preview of asset [${dataAsset.asset.persistedId}]: $size bytes")
        val preview: MimedPreviewData = MimedPreviewData(assetId = dataAsset.asset.persistedId, data = previewData)

        store(preview)

        Some(preview)
      case _ =>
        logger.trace(
          s"No preview for asset [${dataAsset.asset.persistedId}] of media type [${dataAsset.asset.assetType.mediaType}]")
        None

  /**
   * The size of the original turned by its EXIF orientation, the frame an Edit's geometry is in: the stored size, swapped for
   * orientations 5 to 8, which turn it a quarter. Unreadable metadata is taken as upright.
   */
  def uprightSize(asset: Asset): (Int, Int) = readOriginal(asset)(uprightSize(asset, _))

  /** [[uprightSize]] of the file that an asset is refreshed from, as it is read where it is */
  def uprightSize(dataAsset: AssetWithData): (Int, Int) =
    Using.resource(Files.newInputStream(dataAsset.path))(uprightSize(dataAsset.asset, _))

  private def uprightSize(asset: Asset, original: InputStream): (Int, Int) =
    val orientation =
      try ImageUtil.exifOrientation(original)
      catch
        case ex @ (_: ImageProcessingException | _: IOException) =>
          logger.warn(s"Cannot read the metadata of the original of $asset, taking it as upright: ${ex.getMessage}")
          1
    if orientation >= 5 && orientation <= 8 then (asset.height, asset.width) else (asset.width, asset.height)

  /**
   * The asset's original, or none when there is no file to read: the store's, or for an External asset the one of its External
   * folder's directory (`ExternalFolderService.originalOf`). The one place that says where an original is. The file is not to be
   * written, moved or deleted, as an External asset's is not the app's; and whatever reads it asks [[openOriginal]], since
   * another file may be at the path by the time it is opened.
   */
  def originalOf(asset: Asset): Option[Path] =
    if asset.isExternal then app.service.externalFolder.originalOf(asset.persistedId)
    else Some(app.service.fileStore.assetFile(asset.persistedId)).filter(Files.isRegularFile(_))

  /** The asset's original opened to read, for the caller to close, or none when there is none that the server may read */
  def openOriginal(asset: Asset): Option[FileChannel] =
    if asset.isExternal then app.service.externalFolder.openOriginal(asset.persistedId)
    else originalOf(asset).flatMap(file => AssetService.opened(FileChannel.open(file, StandardOpenOption.READ)))

  /**
   * Whether the asset is an External one whose original cannot be read now, as while its drive is away
   * (`ExternalFolderService.hasOriginal`). One the Library keeps is there.
   */
  def isOriginalUnavailable(asset: Asset): Boolean =
    asset.isExternal && !app.service.externalFolder.hasOriginal(asset.persistedId)

  /**
   * What `read` makes of the asset's original. With none that the server may read it is `ORIGINAL_MISSING`, or for an External
   * asset, whose may be back later, `ORIGINAL_UNAVAILABLE`.
   */
  @throws[IllegalOperationException]
  def readOriginal[A](asset: Asset)(read: InputStream => A): A =
    val original = openOriginal(asset).getOrElse {
      throw IllegalOperationException(if asset.isExternal then C.Msg.Err.ORIGINAL_UNAVAILABLE else C.Msg.Err.ORIGINAL_MISSING)
    }
    Using.resource(Channels.newInputStream(original))(read)

  /**
   * Whether the asset's original has the content that the asset was made from, as far as it is known. The store's never changes.
   * An External asset's may have been rewritten, and have another until the asset is refreshed
   * (`ExternalFolderService.contentOf`).
   */
  def isOfItsOriginal(asset: Asset): Boolean =
    !asset.isExternal || app.service.externalFolder.contentOf(asset.persistedId).contains(asset.checksum)

  /** The bytes of the original, read by [[readOriginal]], or none where they may not be what the asset was made from */
  def bytesOfItsOriginal(asset: Asset): Option[Array[Byte]] =
    val original = readOriginal(asset)(_.readAllBytes())
    // Asked once it has been read, so that a file which changed under the read is not taken for the asset's
    Option.when(isOfItsOriginal(asset))(original)

  def getPreview(assetId: String): MimedPreviewData =
    app.service.fileStore.getPreviewById(assetId)

  /** Whether the ID is of a Recoverable asset, or with `ofFace` of a Face of one (`AssetDao.isRecoverable`) */
  def isRecoverable(id: String, ofFace: Boolean = false): Boolean =
    txManager.asReadOnly {
      dao.isRecoverable(id, ofFace)
    }

  /**
   * Refuses the ID of a Recoverable asset, or with `ofFace` that of a Face of one, as an ID of no asset is refused: what is
   * stored of one is served to nobody. For a read that reads no asset; one by its ID finds none already ([[getById]]).
   */
  def requireNotRecoverable(id: String, ofFace: Boolean = false): Unit =
    if isRecoverable(id, ofFace) then
      throw NotFoundException.ofRow(
        if ofFace then NotFoundException.Row.Face else NotFoundException.Row.Asset,
        s"${if ofFace then "Face" else "Asset"} [$id] not found: it is of a Recoverable asset"
      )

  // The `getAssetsTo*` reads below lock the rows a library operation may change for the caller's transaction, so each is a write

  /** What the Detail panel shows of an asset, in the trash or not, read in one snapshot */
  def detailOf(assetId: String): DetailPanelData =
    txManager.asReadOnly {
      val asset: Asset = dao.getById(assetId)
      val folders = app.service.folder
      val folderPath =
        if asset.folderId.isEmpty || folders.isRootFolder(asset.folderId) then Nil
        else folders.getAncestors(asset.folderId) :+ folders.getById(asset.folderId)

      DetailPanelData(
        asset = asset,
        faces = app.service.person.getAssetFacesForDetail(assetId),
        folderPath = folderPath,
        albums = app.service.album.getAlbumsOfAsset(assetId),
        locations = app.service.location.getLocationsOfAsset(assetId),
        curationSetSize = app.service.curation.setSizeOf(asset)
      )
    }

  def lockPurged(assetId: String): Boolean =
    txManager.withTransaction {
      dao.lockPurged(assetId)
    }

  def lockUnfinished(assetId: String): Boolean =
    txManager.withTransaction {
      dao.lockUnfinished(assetId)
    }

  /**
   * The asset of the ID, read whole, while it is a Recoverable asset, its row locked for the caller's transaction
   * (`AssetDao.lockRecoverable`); none where it is none: purged, come back already, or never one. For its return alone.
   */
  def lockRecoverable(assetId: String): Option[Asset] =
    txManager.withTransaction {
      Option.when(dao.lockRecoverable(assetId))(dao.getIncludingRecoverable(assetId))
    }

  /**
   * The assets among the IDs that are Recoverable assets, their rows locked for the caller's transaction in one statement in ID
   * order (`AssetDao.lockRecoverableAmong`): one that came back or was purged since is not among them
   */
  def lockRecoverableAmong(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      dao.lockRecoverableAmong(assetIds)
    }

  def shareLockLive(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      dao.shareLockLive(assetIds)
    }

  /** Whether any of the assets is out of the trash and sorted (`AssetDao.anySorted`) */
  def anySorted(assetIds: Set[String]): Boolean =
    txManager.asReadOnly {
      dao.anySorted(assetIds)
    }

  def getAssetsToRecycle(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      dao.getAssetsToRecycle(assetIds)
    }

  def getAssetsToMove(assetIds: Set[String], isRecycled: Option[Boolean]): List[Asset] =
    txManager.withTransaction {
      dao.getAssetsToMove(assetIds, isRecycled)
    }

  /** The External assets among these, which a move or a recycle leaves as they are */
  def getExternalIds(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getExternalIds(assetIds)
    }

  def getAssetsToSort(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      dao.getAssetsToSort(assetIds)
    }

  def getAssetsToRestore(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      dao.getAssetsToRestore(assetIds)
    }

  def getAssetsToPurge(assetIds: Option[Set[String]], recycledUpTo: Option[java.time.LocalDateTime] = None): List[Asset] =
    txManager.withTransaction {
      dao.getAssetsToPurge(assetIds, recycledUpTo)
    }

  def getLatestRecycle: Option[java.time.LocalDateTime] =
    txManager.asReadOnly {
      dao.getLatestRecycle
    }

  def getIdsInTrash(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getIdsInTrash(assetIds)
    }

  def getIdsInFolders(folderIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getIdsInFolders(folderIds)
    }

  /** The sizes of the originals that the file store must have ([[AssetDao.getOriginalSizes]]) */
  def getOriginalSizes: mutable.Map[String, Long] =
    txManager.asReadOnly {
      dao.getOriginalSizes
    }

  def getPurgePending(among: Option[Set[String]] = None): List[Asset] =
    txManager.asReadOnly {
      dao.getPurgePending(among)
    }
