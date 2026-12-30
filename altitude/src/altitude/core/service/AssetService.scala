package altitude.core.service

import com.drew.imaging.ImageProcessingException
import com.drew.imaging.webp.WebpMetadataReader
import com.drew.metadata.webp.WebpDirectory
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.sql.SQLException
import javax.imageio.ImageIO

import scala.annotation.tailrec
import scala.collection.mutable
import scala.jdk.CollectionConverters._
import scala.util.Try
import scala.util.Using
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.AnimatedWebpException
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.ImageException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.SceneEmbedderClosedException
import altitude.core.StorageException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetDao.Standing
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetVersion
import altitude.core.models.AssetWithData
import altitude.core.models.CurrentImages
import altitude.core.models.DetailPanelData
import altitude.core.models.DetectedFaces
import altitude.core.models.Feature
import altitude.core.models.MimedPreviewData
import altitude.core.models.OriginalFile
import altitude.core.models.PerceptualHash
import altitude.core.models.Picture
import altitude.core.models.SceneModel
import altitude.core.service.filestore.FileStoreService
import altitude.core.service.filestore.OpenOriginal
import altitude.core.util.ImageMeasurement
import altitude.core.util.ImageUtil
import altitude.core.util.ImageUtil.makeImageThumbnail
import altitude.core.util.Query
import altitude.core.util.QueryResult
import altitude.core.util.StackRule
import altitude.core.util.StackRule.Place
import altitude.core.util.Util

class AssetService(val app: Altitude) extends BaseService[Asset]:
  override protected val dao: AssetDao = app.DAO.asset

  @volatile private[core] var beforeImageRead: String => Unit = _ => ()

  def getByChecksum(checksum: String): Option[Asset] =
    txManager.asReadOnly {
      liveWithContent(Set(checksum)).headOption.flatMap(holder => query(Query.withIds(Set(holder.assetId))).records.headOption)
    }

  def moveTo(assetIds: Set[String], folderId: String, leavingStack: Set[String]): Int =
    txManager.withTransaction {
      dao.moveTo(assetIds, folderId, leavingStack)
    }

  def putBack(back: List[Asset], staying: List[Asset]): Unit =
    txManager.withTransaction {
      dao.putBack(StackRule.unstacked(back, StackRule.returning(back, staying, Place.of))): Unit
      dao.setStackPrimaries(StackRule.settle(back, staying, asset => Some(Place.of(asset))).pointers): Unit
    }

  def liveChecksums(checksums: Set[String]): Set[String] = liveWithContent(checksums).map(_.checksum).toSet

  def liveWithContent(checksums: Set[String]): List[AssetDao.ContentHolder] =
    if checksums.isEmpty then Nil else txManager.asReadOnly(dao.getContentHolders(checksums))

  /** Call it after the write that gives the asset its content: `asset_01` keeps only the contents of latest versions unique */
  private[service] def requireOwnContent(asset: Asset): Unit =
    if liveWithContent(Set(asset.checksum)).exists(_.assetId != asset.persistedId) then throw DuplicateException()

  def rename(assetId: String, newFilename: String): Asset =
    txManager.withTransaction {
      val asset: Asset = getById(assetId)

      if asset.isExternal then throw IllegalOperationException(C.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
      if asset.isRecycled then throw IllegalOperationException(s"Cannot rename an asset in the Trash: [$asset]")
      renamed(assetId, newFilename)
    }

  private[service] def renamed(
      assetId: String,
      newFilename: String,
      folderId: Option[String] = None,
      leavesStack: Boolean = false): Asset =
    txManager.withTransaction {
      val asset: Asset = getById(assetId)
      logger.debug(s"Renaming asset [$assetId] from [${asset.fileName}] to [$newFilename]")

      updateById(
        assetId,
        Map(FieldConst.Asset.FILENAME -> newFilename) ++ folderId.map(FieldConst.Asset.FOLDER_ID -> _) ++
          Option.when(leavesStack)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
      )
      val renamed = asset.copy(fileName = newFilename, folderId = folderId.getOrElse(asset.folderId))

      app.service.search.indexAsset(assetId)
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
      val unfinished = Map(FieldConst.Asset.IS_PIPELINE_PROCESSED -> false, FieldConst.Asset.IS_PURGED -> false)
      val danglingAssets = dao.queryAll(new Query(unfinished))
      danglingAssets.records
    }

  def markAsCompleted(asset: Asset): Asset =
    txManager.withTransaction {
      BaseService.requireFound(dao.tableName, asset.persistedId, dao.markAsCompleted(asset)): Unit
      asset.copy(isPipelineProcessed = true)
    }

  def getNotFaceScanned: List[String] = txManager.asReadOnly(dao.getNotFaceScanned)

  def setOfFile(asset: Asset): Asset = txManager.withTransaction(writtenOfFile(asset, dao.setOfFile(asset)))

  private[service] def setLatestVersion(asset: Asset): Asset =
    txManager.withTransaction(writtenOfFile(asset, dao.setLatestVersion(asset)))

  private def writtenOfFile(asset: Asset, write: => Int): Asset =
    val updated =
      try write
      catch case ex: SQLException if BaseDao.violates(ex, AssetDao.LIVE_CHECKSUM_INDEX) => throw DuplicateException()
    BaseService.requireFound(dao.tableName, asset.persistedId, updated): Unit
    requireOwnContent(asset)
    getById(asset.persistedId)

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

  def measureFaces(dataAsset: AssetWithData): AssetWithData =
    val detected = dataAsset.detectedFaces.toList.flatMap(_.faces)
    if detected.isEmpty || !dataAsset.asset.isStillImage then dataAsset
    else
      val image = ImageUtil.matFromBytes(dataAsset.bytes)
      val measured =
        try ImageMeasurement.measure(image, detected.map(_._1))
        finally image.release()
      dataAsset.copy(
        asset = dataAsset.asset.copy(imageQuality = Some(measured.quality)),
        detectedFaces = Some(DetectedFaces(measured.faces.zip(detected.map(_._2)))))

  def hasPictureOf(asset: Asset, dataAsset: AssetWithData): Boolean = picturesOf(dataAsset, List(Picture.of(asset))).nonEmpty

  def picturesOf(dataAsset: AssetWithData, among: List[Picture]): List[Picture] =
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
          case unreadable @ (_: IOException | _: StorageException) => throw unreadable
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
        val frame = app.service.video.previewFrame(dataAsset.path, videoDuration(dataAsset))
        try makeImageThumbnail(frame.image, orientation = 1, C.AssetView.PREVIEW_BOX_PIXELS)
        finally frame.image.release()
      case _ => new Array[Byte](0)

  def getDimensionsAndDuration(dataAsset: AssetWithData): (Int, Int, Option[Long]) =
    dataAsset.asset.assetType.mediaType match
      case "image" if dataAsset.asset.assetType.mediaSubtype == "webp" =>
        // WebpMetadataReader swallows a failed read, and an unreadable file would pass for a damaged one
        val metadata = WebpMetadataReader.readMetadata(ByteArrayInputStream(dataAsset.bytes))
        val webp = metadata
          .getDirectoriesOfType(classOf[WebpDirectory])
          .asScala
          .find(_.containsTag(WebpDirectory.TAG_IMAGE_WIDTH))
          .getOrElse(throw ImageException(s"Cannot read the header of ${dataAsset.path}"))
        if Option(webp.getBooleanObject(WebpDirectory.TAG_IS_ANIMATION)).contains(true) then
          throw AnimatedWebpException(s"${dataAsset.path} is an animated WebP")
        (webp.getInt(WebpDirectory.TAG_IMAGE_WIDTH), webp.getInt(WebpDirectory.TAG_IMAGE_HEIGHT), None)
      case "image" =>
        val source = if dataAsset.asset.isRaw then ByteArrayInputStream(dataAsset.bytes) else dataAsset.path.toFile
        val input = ImageIO.createImageInputStream(source)
        try
          val readers = ImageIO.getImageReaders(input)
          if !readers.hasNext then throw ImageException(s"No image reader takes ${dataAsset.path}")
          val reader = readers.next()
          try
            reader.setInput(input)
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

  def videoDuration(dataAsset: AssetWithData): Long =
    dataAsset.asset.durationMs.getOrElse(app.service.video.probe(dataAsset.path).durationMs)

  def addPreview(dataAsset: AssetWithData): Unit =
    val asset = dataAsset.asset
    val previewData: Array[Byte] = genPreviewData(dataAsset)

    if previewData.nonEmpty then
      logger.trace(s"Preview of asset [${asset.persistedId}]: ${previewData.length} bytes")
      if asset.isRaw then app.service.fileStore.addImage(asset.persistedId, AssetImage.Camera(asset.fileKey), dataAsset.bytes)
      app.service.fileStore.addImage(asset.persistedId, AssetImage.Preview(asset.fileKey), previewData)
    else logger.trace(s"No preview for asset [${asset.persistedId}] of media type [${asset.assetType.mediaType}]")

  def uprightSize(asset: Asset): (Int, Int) = readShown(asset)(uprightSize(asset, _))

  def uprightSize(dataAsset: AssetWithData): (Int, Int) =
    uprightSize(dataAsset.asset, ByteArrayInputStream(dataAsset.bytes))

  private def uprightSize(asset: Asset, original: InputStream): (Int, Int) =
    val orientation =
      try ImageUtil.exifOrientation(original)
      catch
        case ex @ (_: ImageProcessingException | _: IOException) =>
          logger.warn(s"Cannot read the metadata of the original of $asset, taking it as upright: ${ex.getMessage}")
          1
    if orientation >= 5 && orientation <= 8 then (asset.height, asset.width) else (asset.width, asset.height)

  def openOriginal(asset: Asset): OpenOriginal =
    val assetId = asset.persistedId
    if asset.isExternal then
      app.service.externalFolder
        .openOriginal(assetId)
        .getOrElse(throw NotFoundException(s"External asset [$assetId] has no original to read"))
    else app.service.fileStore.openOriginal(asset)

  def fileOf(asset: Asset, fileKey: String): OriginalFile =
    if fileKey == asset.fileKey then asset
    else
      versionsOf(asset.persistedId)
        .find(_.fileKey == fileKey)
        .getOrElse(throw NotFoundException(s"No version of asset [${asset.persistedId}] has the file key asked for"))

  def fileWithContent(asset: Asset, checksum: String): Option[OriginalFile] =
    if checksum == asset.checksum then Some(asset) else versionsOf(asset.persistedId).find(_.checksum == checksum)

  private[service] def versionsOf(assetId: String): List[AssetVersion] =
    val ofAsset = new Query(Map(FieldConst.AssetVersion.ASSET_ID -> assetId))
    txManager.asReadOnly(app.DAO.assetVersion.query(ofAsset)).records

  def isOriginalUnavailable(asset: Asset): Boolean =
    asset.isExternal && !app.service.externalFolder.hasOriginal(asset.persistedId)

  def requireOriginal(asset: Asset): OpenOriginal =
    try openOriginal(asset)
    catch case _: NotFoundException => throw withoutOriginal(asset)

  private def withoutOriginal(asset: Asset): IllegalOperationException =
    IllegalOperationException(if asset.isExternal then C.Msg.Err.ORIGINAL_UNAVAILABLE else C.Msg.Err.ORIGINAL_MISSING)

  private def cameraPictureOf(asset: Asset): (MimedPreviewData, String) =
    try getKeyedImage(asset.persistedId, AssetImage.Camera(_))
    catch case _: NotFoundException => throw withoutOriginal(asset)

  @throws[IllegalOperationException]
  @throws[StorageException]
  def readOriginal[A](asset: Asset)(read: InputStream => A): A =
    Using.resource(requireOriginal(asset))(open => Using.resource(open.stream(0, open.size))(read))

  def isOfItsOriginal(asset: Asset): Boolean =
    !asset.isExternal || app.service.externalFolder.contentOf(asset.persistedId).contains(asset.checksum)

  def readShown[A](asset: Asset)(read: InputStream => A): A =
    if asset.isRaw then read(ByteArrayInputStream(cameraPictureOf(asset)._1.data)) else readOriginal(asset)(read)

  def bytesToEdit(asset: Asset): Option[Array[Byte]] =
    if asset.isRaw then
      val (picture, fileKey) = cameraPictureOf(asset)
      Option.when(fileKey == asset.fileKey)(picture.data)
    else
      val original = readOriginal(asset)(_.readAllBytes())
      // Checked after the read, as another program can rewrite an External asset's file during it
      Option.when(isOfItsOriginal(asset))(original)

  def getPreview(assetId: String): MimedPreviewData = getKeyedImage(assetId, AssetImage.Preview(_))._1

  def getKeyedImage(assetId: String, imageOf: String => AssetImage): (MimedPreviewData, String) =
    ofCurrentImages(assetId)(current => (app.service.fileStore.getImage(assetId, imageOf(current.fileKey)), current.fileKey))

  private[service] def ofCurrentImages[A](assetId: String)(read: CurrentImages => A): A =
    def current: CurrentImages =
      txManager
        .asReadOnly(dao.getCurrentImages(assetId))
        .getOrElse(throw NotFoundException.ofRow(NotFoundException.Row.Asset, s"Asset [$assetId] not found"))
    val first = current
    beforeImageRead(assetId)
    try read(first)
    catch
      case missed: NotFoundException =>
        val latest = current
        if latest == first then throw missed
        logger.debug(s"An image of asset [$assetId] was replaced as it was read: reading the current one")
        read(latest)

  def discardImages(assetId: String, images: List[AssetImage]): Unit =
    try
      val current = txManager.withTransaction {
        // A commit whose answer was lost can still be under way: without the wait for it, images it makes current are deleted
        dao.lockUnpurged(assetId): Unit
        dao.getCurrentImages(assetId)
      }
      deleteImages(assetId, images.filterNot(image => current.exists(_.has(image))))
    catch case NonFatal(e) => logger.error(s"Images of asset [$assetId] that are not used may be left in the store", e)

  def deleteImages(assetId: String, images: List[AssetImage]): Unit =
    if !app.service.purgePipeline.holdsFilesOf(RequestContext.getRepository) then
      FileStoreService.deleteOrLog(FileStoreService.deleteEach(images)(app.service.fileStore.deleteImage(assetId, _)))

  def isRecoverable(id: String): Boolean =
    txManager.asReadOnly {
      dao.standingOf(Set(id)).get(id).exists(_.isInstanceOf[Standing.Recoverable])
    }

  def requireNotMarkedForPurging(id: String): Unit =
    if txManager.asReadOnly(dao.isMarkedForPurging(id)) then
      throw NotFoundException.ofRow(
        NotFoundException.Row.Asset,
        s"Asset [$id] not found: it is marked for purging"
      )

  def requireAssets(assetIds: Set[String]): Unit =
    val unknown = assetIds -- txManager.asReadOnly(dao.getByIds(assetIds)).map(_.persistedId)
    if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)

  def detailOf(assetId: String): DetailPanelData =
    txManager.asReadOnly {
      val asset: Asset = dao.getById(assetId)
      val folders = app.service.folder
      val folderPath =
        if asset.folderId.isEmpty || folders.isRootFolder(asset.folderId) then Nil
        else folders.getAncestors(asset.folderId) :+ folders.getById(asset.folderId)
      val locations = app.service.location
      val stack = app.service.stack.membersOf(asset)
      val stackOthersByLocation =
        if !app.settings.library.has(Feature.Locations) then Map.empty
        else
          val othersIds = stack.toList.flatMap(_.assets).map(_.persistedId).toSet - assetId
          locations.getLocationsOfAssets(othersIds).values.groupMapReduce(_.persistedId)(_ => 1)(_ + _)

      DetailPanelData(
        asset = asset,
        faces = app.service.person.getAssetFacesForDetail(assetId),
        folderPath = folderPath,
        albums = app.service.album.getAlbumsOfAsset(assetId),
        location = locations.getLocationOfAsset(assetId),
        fields = app.service.customFieldValue.getFieldsOf(assetId),
        curationSet = app.service.curation.framesOf(asset),
        stack = stack,
        stackOthersByLocation = stackOthersByLocation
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

  def lockRecoverable(assetId: String): Option[Asset] =
    txManager.withTransaction {
      Option.when(dao.lockRecoverable(assetId))(dao.getIncludingRecoverable(assetId))
    }

  def lockRecoverableAmong(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      dao.lockRecoverableAmong(assetIds)
    }

  def shareLockLive(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      dao.shareLockLive(assetIds)
    }

  def lockInAnyState(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      dao.lockInAnyState(assetIds)
    }

  def shareLockRemaining(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      dao.shareLockRemaining(assetIds)
    }

  def anySorted(assetIds: Set[String]): Boolean =
    txManager.asReadOnly {
      dao.anySorted(assetIds)
    }

  def getAssetsToRecycle(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      withAllHidden(dao.getAssetsToRecycle(assetIds))
    }

  def getAssetsToMove(assetIds: Set[String], isRecycled: Option[Boolean]): List[Asset] =
    txManager.withTransaction {
      withAllHidden(dao.getAssetsToMove(assetIds, isRecycled))
    }

  def lockLiveStacks(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      withAllHidden(dao.lockLiveStacks(assetIds))
    }

  // PostgreSQL locks only rows that matched when the statement began, so it misses an asset stacked while it waited for a lock
  @tailrec
  private def withAllHidden(lock: => List[Asset]): List[Asset] =
    val (held, missed) = txManager.undoingIf {
      val held = lock
      (held, dao.getHiddenMeanwhile(held.filterNot(_.isRecycled).map(_.persistedId).toSet))
    }(_._2.nonEmpty)
    if missed.isEmpty then held
    else
      logger.debug(s"Assets were stacked while their Stacks were locked (${Util.inBrief(missed)}); locking again")
      withAllHidden(lock)

  def withStacks(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getIdsWithStacks(assetIds)
    }

  def getExternalIds(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getExternalIds(assetIds)
    }

  def getAssetsToSort(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      withAllHidden(dao.getAssetsToSort(assetIds))
    }

  def getTriaged(): List[Asset] =
    txManager.withTransaction {
      dao.getTriaged()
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

  def getOriginals: mutable.Map[String, List[AssetDao.Original]] =
    txManager.asReadOnly {
      dao.getOriginals
    }

  def getPurgePending(among: Option[Set[String]] = None): List[Asset] =
    txManager.asReadOnly {
      dao.getPurgePending(among)
    }
