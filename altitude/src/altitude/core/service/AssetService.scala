package altitude.core.service

import com.drew.imaging.ImageProcessingException
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.sql.SQLException
import javax.imageio.ImageIO

import scala.annotation.tailrec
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
import altitude.core.RequestContext
import altitude.core.SceneEmbedderClosedException
import altitude.core.StorageException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetDao.Standing
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.AssetWithData
import altitude.core.models.CurrentImages
import altitude.core.models.DetailPanelData
import altitude.core.models.DetectedFaces
import altitude.core.models.MimedPreviewData
import altitude.core.models.PerceptualHash
import altitude.core.models.Picture
import altitude.core.models.SceneModel
import altitude.core.models.StackPrimary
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

  /** Test hook run with the asset's ID once it is known which versions of its images are current, before one is read */
  @volatile private[core] var beforeImageRead: String => Unit = _ => ()

  def getByChecksum(checksum: String): Option[Asset] =
    txManager.asReadOnly {
      val q = new Query(params = Map(FieldConst.Asset.CHECKSUM -> checksum))
      val existing = query(q)
      if existing.nonEmpty then Some(existing.records.head) else None
    }

  /** Into the folder and out of the trash, without a recycle stamp (`AssetDao.moveTo`); how many rows changed */
  def moveTo(assetIds: Set[String], folderId: String, leavingStack: Set[String]): Int =
    txManager.withTransaction {
      dao.moveTo(assetIds, folderId, leavingStack)
    }

  /**
   * Puts the live assets of `back` where their models have them, for an Undo (`AssetDao.putBack`). Each is hidden by the primary
   * it names only if that primary is beside it there. Where one of them hides assets that stay behind, the next of those becomes
   * the primary. `staying` has the locked live assets that do not go back. Each row is written once.
   */
  def putBack(back: List[Asset], staying: List[Asset]): Unit =
    txManager.withTransaction {
      dao.putBack(StackRule.unstacked(back, StackRule.returning(back, staying, Place.of))): Unit
      dao.setStackPrimaries(StackRule.settle(back, staying, asset => Some(Place.of(asset))).pointers): Unit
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
   * the folder `folderId` if one is given, as where that file was moved to, and out of its Stack if it leaves that: the row is
   * written once, with all of it
   */
  private[service] def renamed(
      assetId: String,
      newFilename: String,
      folderId: Option[String] = None,
      leavesStack: Boolean = false): Asset =
    txManager.withTransaction {
      val asset: Asset = getById(assetId)
      logger.debug(s"Renaming asset [$assetId] from [${asset.fileName}] to [$newFilename]")

      // The DAO writes the name's sort key with it
      updateById(
        assetId,
        Map(FieldConst.Asset.FILENAME -> newFilename) ++ folderId.map(FieldConst.Asset.FOLDER_ID -> _) ++
          Option.when(leavesStack)(FieldConst.Asset.STACK_PRIMARY_ID -> None)
      )
      val renamed = asset.copy(fileName = newFilename, folderId = folderId.getOrElse(asset.folderId))

      // The Search document holds the words of the file name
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

  /** Those whose import is unfinished, but for the discarded ones, which are marked for purging */
  def getDanglingAssets: List[Asset] =
    txManager.asReadOnly {
      val unfinished = Map(FieldConst.Asset.IS_PIPELINE_PROCESSED -> false, FieldConst.Asset.IS_PURGED -> false)
      val danglingAssets = dao.queryAll(new Query(unfinished))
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

  def getNotFaceScanned: List[String] = txManager.asReadOnly(dao.getNotFaceScanned)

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
   * Gives the detected faces of a still image their sharpness, and the asset the Image quality that it has with them, as
   * [[measureImage]] would have, where it measured the image before anyone looked for faces
   */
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
   * an `IOException`, and a stored Preview that cannot be read is a `StorageException`.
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

  /**
   * Makes the Preview of the file and stores it, that of an External folder's file as the Preview of the content it has. It is
   * the asset's once the import or the refresh completes.
   */
  def addPreview(dataAsset: AssetWithData): Unit =
    val asset = dataAsset.asset
    val previewData: Array[Byte] = genPreviewData(dataAsset)

    if previewData.nonEmpty then
      logger.trace(s"Preview of asset [${asset.persistedId}]: ${previewData.length} bytes")
      // An asset being imported is not marked as an External one yet, so the file says it
      val contentKey = dataAsset.external.map(_ => Asset.contentKeyOf(asset.checksum))
      app.service.fileStore.addImage(asset.persistedId, AssetImage.Preview(contentKey), previewData)
    else logger.trace(s"No preview for asset [${asset.persistedId}] of media type [${asset.assetType.mediaType}]")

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
   * The asset's original, open to read, for the caller to close: the store's, or for an External asset the file in its External
   * folder's directory. The one place that says where an original is. A `NotFoundException` when there is none, as when the
   * server may not read an External asset's, and a `StorageException` when the store has one and cannot read it.
   */
  def openOriginal(asset: Asset): OpenOriginal =
    val assetId = asset.persistedId
    if asset.isExternal then
      app.service.externalFolder
        .openOriginal(assetId)
        .getOrElse(throw NotFoundException(s"External asset [$assetId] has no original to read"))
    else app.service.fileStore.openOriginal(assetId)

  /**
   * Whether the asset is an External one whose original cannot be read now, as while its drive is away
   * (`ExternalFolderService.hasOriginal`). One the Library keeps is there.
   */
  def isOriginalUnavailable(asset: Asset): Boolean =
    asset.isExternal && !app.service.externalFolder.hasOriginal(asset.persistedId)

  /**
   * [[openOriginal]], where having none is an `IllegalOperationException`: `ORIGINAL_MISSING`, or for an External asset, whose
   * may be back later, `ORIGINAL_UNAVAILABLE`
   */
  def requireOriginal(asset: Asset): OpenOriginal =
    try openOriginal(asset)
    catch
      case _: NotFoundException =>
        throw IllegalOperationException(if asset.isExternal then C.Msg.Err.ORIGINAL_UNAVAILABLE else C.Msg.Err.ORIGINAL_MISSING)

  /**
   * What `read` makes of the asset's original ([[requireOriginal]]). One that is there and cannot be read is a
   * `StorageException`.
   */
  @throws[IllegalOperationException]
  @throws[StorageException]
  def readOriginal[A](asset: Asset)(read: InputStream => A): A =
    Using.resource(requireOriginal(asset))(open => Using.resource(open.stream(0, open.size))(read))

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

  /** The asset's unedited Preview as it is now, of a Recoverable asset too */
  def getPreview(assetId: String): MimedPreviewData = getKeyedPreview(assetId)._1

  /** [[getPreview]] with the key of the content that it was made of (`Asset.contentKey`) */
  def getKeyedPreview(assetId: String): (MimedPreviewData, Option[String]) =
    ofCurrentImages(assetId) {
      current => (app.service.fileStore.getImage(assetId, AssetImage.Preview(current.contentKey)), current.contentKey)
    }

  /**
   * What `read` makes of the versions of the asset's images that are current. Each may be replaced and its file deleted before
   * `read` opens it. So where that finds none, it is asked once more, of the versions that are current by then.
   */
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

  /**
   * Deletes versions of the asset's images that were written for a transaction which did not commit, as far as its writer knows.
   * One that is current all the same stays, as where only the answer to the commit was lost. A failure is logged and leaves the
   * files, which a purge of the asset takes.
   */
  def discardImages(assetId: String, images: List[AssetImage]): Unit =
    try
      val current = txManager.withTransaction {
        // For the wait: a commit that is still under way has ended before the row is read
        dao.lockUnpurged(assetId): Unit
        dao.getCurrentImages(assetId)
      }
      deleteImages(assetId, images.filterNot(image => current.exists(_.has(image))))
    catch case NonFatal(e) => logger.error(s"Images of asset [$assetId] that are not used may be left in the store", e)

  /**
   * Deletes versions of the asset's images that are not current. One that cannot be deleted is logged and left, for a purge. So
   * are all of them during a backup, whose copy of the database may name them. They do not wait for its end, as a Preview may be
   * current again by then.
   */
  def deleteImages(assetId: String, images: List[AssetImage]): Unit =
    if !app.service.purgePipeline.holdsFilesOf(RequestContext.getRepository) then
      FileStoreService.deleteOrLog(FileStoreService.deleteEach(images)(app.service.fileStore.deleteImage(assetId, _)))

  def isRecoverable(id: String): Boolean =
    txManager.asReadOnly {
      dao.standingOf(Set(id)).get(id).exists(_.isInstanceOf[Standing.Recoverable])
    }

  /**
   * Refuses the ID of an asset marked for purging, a Recoverable asset among them, as an ID of no asset is refused: what is
   * stored of one is served to nobody. For a read that reads no asset; one by its ID finds none already ([[getById]]).
   */
  def requireNotMarkedForPurging(id: String): Unit =
    if txManager.asReadOnly(dao.isMarkedForPurging(id)) then
      throw NotFoundException.ofRow(
        NotFoundException.Row.Asset,
        s"Asset [$id] not found: it is marked for purging"
      )

  /** Fails with NotFoundException when an ID is no asset of the context repository, a Recoverable asset's included */
  def requireAssets(assetIds: Set[String]): Unit =
    val unknown = assetIds -- txManager.asReadOnly(dao.getByIds(assetIds)).map(_.persistedId)
    if unknown.nonEmpty then throw NotFoundException.selectedAssets(unknown)

  // The `getAssetsTo*` reads below lock the rows a library operation may change for the caller's transaction, so each is a write

  /** What the Detail panel shows of an asset, in the trash or not, read in one snapshot */
  def detailOf(assetId: String): DetailPanelData =
    txManager.asReadOnly {
      val asset: Asset = dao.getById(assetId)
      val folders = app.service.folder
      val folderPath =
        if asset.folderId.isEmpty || folders.isRootFolder(asset.folderId) then Nil
        else folders.getAncestors(asset.folderId) :+ folders.getById(asset.folderId)

      val stack = app.service.stack.stackOf(asset)

      DetailPanelData(
        asset = asset,
        faces = app.service.person.getAssetFacesForDetail(assetId),
        folderPath = folderPath,
        albums = app.service.album.getAlbumsOfAsset(assetId),
        locations = app.service.location.getLocationsOfAsset(assetId),
        fields = app.service.customFieldValue.getFieldsOf(assetId),
        curationSetSize = app.service.curation.setSizeOf(asset),
        stack = stack,
        stackPrimary = stack.flatMap(_ => asset.stackPrimaryId).map {
          primaryId =>
            val primary: Asset = dao.getById(primaryId)
            val (width, height) = app.service.assetEdit.previewSize(primary)
            StackPrimary(primary, width, height)
        }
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

  def shareLockRemaining(assetIds: Set[String]): Unit =
    txManager.withTransaction {
      dao.shareLockRemaining(assetIds)
    }

  /** Whether any of the assets is sorted (`AssetDao.anySorted`) */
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

  /** The live assets among the IDs with those they hide, External ones too, locked in one pass */
  def lockLiveStacks(assetIds: Set[String]): List[Asset] =
    txManager.withTransaction {
      withAllHidden(dao.lockLiveStacks(assetIds))
    }

  /**
   * The assets that `lock` locks, the ones they hide among them, whatever came to be hidden while it waited for the locks. A
   * recycle takes no turn, so another writer can stack an asset under one of these meanwhile, or hand their Stack on, and a lock
   * finds no row that was no match as its statement began. The locks are then given back and taken again over the Stacks as they
   * are, in ID order. Whoever would hide another asset under one of these afterwards waits for its row.
   */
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

  /** The assets among the IDs with the live ones they hide: what an operation on them takes. No row is locked. */
  def withStacks(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getIdsWithStacks(assetIds)
    }

  /** The External assets among these, which a move or a recycle leaves as they are */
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

  /**
   * The assets among the IDs that are in the Trash now, without those marked for purging: what a purge of them would take
   * (`PurgeService.purgeSelectedAssets`) and a restore would read (`LibraryService.restoreRecycledAssets`), which the
   * confirmation of either is of
   */
  def getIdsInTrash(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getIdsInTrash(assetIds)
    }

  def getIdsInFolders(folderIds: Set[String]): Set[String] =
    txManager.asReadOnly {
      dao.getIdsInFolders(folderIds)
    }

  /** The originals that the file store must have ([[AssetDao.getOriginals]]) */
  def getOriginals: mutable.Map[String, AssetDao.Original] =
    txManager.asReadOnly {
      dao.getOriginals
    }

  def getPurgePending(among: Option[Set[String]] = None): List[Asset] =
    txManager.asReadOnly {
      dao.getPurgePending(among)
    }
