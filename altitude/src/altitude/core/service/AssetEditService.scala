package altitude.core.service

import java.util.concurrent.Semaphore
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.annotation.tailrec

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.BusyException
import altitude.core.EditConflictException
import altitude.core.IllegalOperationException
import altitude.core.ImageException
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.StorageException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetEditDao
import altitude.core.models.Asset
import altitude.core.models.AssetEdit
import altitude.core.models.AssetImage
import altitude.core.models.EditRecipe
import altitude.core.models.EditState
import altitude.core.models.MimedPreviewData
import altitude.core.models.User
import altitude.core.transactions.TransactionManager
import altitude.core.util.EditRenderer

/**
 * One Edit per asset, replaced by each save; the original is never written. A save names the edit version it was built on
 * (`base`) and conflicts if that has moved, so a client's Undo is simply another save.
 */
object AssetEditService:

  /** The answer to a request for an edited image at a revision */
  enum EditedImage:
    /** The image stored now, under the asset's revision */
    case Current(image: MimedPreviewData)

    /** An earlier revision: the asset's edited images are under `rev` now */
    case Moved(rev: Int)

  def whyNotEditable(asset: Asset): Option[String] =
    if !asset.isStillImage then Some(C.Msg.Err.EDIT_NOT_STILL)
    else if asset.isRecycled then Some(C.Msg.Err.EDIT_RECYCLED)
    else None

class AssetEditService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  protected val dao: AssetEditDao = app.DAO.assetEdit
  private val assetDao: AssetDao = app.DAO.asset
  protected val txManager: TransactionManager = app.txManager

  /** As many as renders but apart from them, so an auto-straighten never waits behind the render queue; tests take them all */
  private[core] val autoStraightenSlots = Semaphore(app.renderParallelism)

  /** The asset's Edit with its upright original's size; version 0 and the identity for an asset never edited */
  def get(assetId: String): EditState =
    val upright = uprightSizeIfKnown(app.service.asset.getById(assetId))
    txManager.asReadOnly {
      stateOf(assetDao.getById(assetId), dao.get(assetId), upright = upright)
    }

  /** [[get]] without the upright size: what a client polls until its version is rendered */
  def status(assetId: String): EditState =
    txManager.asReadOnly {
      stateOf(assetDao.getById(assetId), dao.get(assetId))
    }

  /**
   * The Edit for the asset's detail, None if never edited. The asset is re-read with the Edit in one snapshot: a render
   * committing since `asset` was read would otherwise pair the new rendered version with the old revision. With the original
   * known to be unavailable (`AssetService.isOriginalUnavailable`) it is not looked for, and the Edit says its upright size.
   */
  def editOf(asset: Asset, isOriginalUnavailable: Boolean = false): Option[EditState] =
    val (current, edit) = txManager.asReadOnly((assetDao.getById(asset.persistedId), dao.get(asset.persistedId)))
    edit.map {
      edit =>
        val upright = if isOriginalUnavailable then uprightSizeBy(current, edit) else uprightSizeIfKnown(current)
        stateOf(current, Some(edit), upright = upright)
    }

  /** The size of the picture in the asset's Preview. Once an Edit is rendered, that of a later one counts from its save on */
  def previewSize(asset: Asset): (Int, Int) =
    val edit = if asset.editRev > 0 then txManager.asReadOnly(dao.get(asset.persistedId)) else None
    edit.fold(asset.uprightSize)(edit => (edit.width, edit.height))

  /**
   * Saves `recipe` on top of version `base`. A recipe equal to the current Edit writes nothing; Revert to original saves the
   * identity. Where the original of an External asset is read as another one meanwhile (`ExternalAssetService.completeRefresh`),
   * the save starts over with the size of that.
   *
   * @throws IllegalOperationException
   *   for an asset that is not a still image, is in the trash, or whose original is missing
   * @throws EditConflictException
   *   when the version is not `base`, carrying the current state
   */
  def save(assetId: String, base: Int, recipe: EditRecipe, account: User): EditState =
    // Normalized as a client's is, so the Edit compared, stored and answered is the same one
    saveNormalized(assetId, base, EditRecipe.parse(recipe.toJson), account)

  @tailrec private def saveNormalized(assetId: String, base: Int, normalized: EditRecipe, account: User): EditState =
    val (read, upright) = uprightSizeOf(assetId)

    val saved = txManager.withTransaction {
      // The saver first, whom the Edit's row references, as an import locks its importer: an account write, which locks the
      // account and then rewrites its assets, waits for this save or is waited for
      app.service.user.lockActor(account.persistedId): Unit
      val (asset, edit) = lockAt(assetId, base, upright)

      if asset.checksum != read.checksum then None
      else if normalized == edit.fold(EditRecipe.Identity)(_.recipe) then
        logger.debug(s"Edit of asset [$assetId]: the save is the Edit at version [$base], nothing to save")
        Some(stateOf(asset, edit, upright = Some(upright)))
      else
        val editVersion = base + 1
        val (width, height) = normalized.editedSize(upright._1, upright._2)
        val isEdited = !normalized.isIdentity
        edit match
          case Some(_) => dao.save(assetId, editVersion, normalized, isEdited, width, height, account.persistedId)
          // No Edit row to lock yet: the asset lock every save takes before the Edit holds off a concurrent first save, which
          // then finds a later version and conflicts
          case None =>
            dao.insert(
              AssetEdit(assetId, normalized, editVersion, isEdited = isEdited, width = width, height = height),
              account.persistedId)
        txManager.afterCommit {
          logger.info(s"Edit of asset [$assetId]: edit version [$editVersion] saved by account [${account.persistedId}]")
          app.service.editRender.enqueue(assetId)
        }
        Some(stateOf(asset, dao.get(assetId), upright = Some(upright)))
    }
    saved match
      case Some(state) => state
      case None => saveNormalized(assetId, base, normalized, account)

  /**
   * Has the asset's Edit, if it has one, be of the original that the asset has now, in the caller's transaction, which holds the
   * asset's lock: the Edit stays, with the size it gives that original (`upright`, none for one that no Edit can change), and its
   * edited images are rendered again once the transaction has committed.
   */
  private[service] def originalReplaced(assetId: String, upright: Option[(Int, Int)]): Unit =
    dao.getForUpdate(assetId).foreach {
      edit =>
        dao.setToRender(assetId, upright.map((width, height) => edit.recipe.editedSize(width, height))): Unit
        txManager.afterCommit(app.service.editRender.enqueue(assetId))
    }

  /** Marks every Edit of the Library to be rendered again, once its files can be reached (`requeuePendingRenders`) */
  private[service] def renderAllAgain(repositoryId: String): Unit =
    app.service.repository.inRepository(repositoryId)(_ => txManager.withTransaction(dao.setAllToRender()): Unit)

  /**
   * Only the current revision's edited image is kept, so an earlier `rev` (a page built before the latest render) is `Moved`.
   *
   * @throws NotFoundException
   *   for revision 0, one above the asset's (a later render may take it), or an asset with no edited images
   */
  def editedImage(assetId: String, rev: Int, kind: String): AssetEditService.EditedImage =
    app.service.asset.requireNotMarkedForPurging(assetId)
    app.service.asset.ofCurrentImages(assetId) {
      images =>
        val current = images.editRev
        if rev < 1 || rev > current then
          throw NotFoundException(s"Asset [$assetId] has no edited $kind at revision [$rev]; its revision is [$current]")
        if rev < current then
          logger.debug(s"Edited $kind of asset [$assetId] asked for at revision [$rev], moved to [$current]")
          AssetEditService.EditedImage.Moved(current)
        else AssetEditService.EditedImage.Current(app.service.fileStore.getImage(assetId, AssetImage.Edited(kind, rev)))
    }

  /**
   * The Straighten that levels the original's lines as `recipe` turns and mirrors it, if they agree on one. Nothing is stored.
   * Runs on the request's thread in one of [[autoStraightenSlots]]; with none free it is refused rather than queued.
   *
   * @throws IllegalOperationException
   *   for an asset that is not a still image, is in the trash, or whose original is missing or no image reader decodes
   * @throws BusyException
   *   when every slot is taken
   */
  def autoStraighten(assetId: String, recipe: EditRecipe): Option[Double] =
    val asset = app.service.asset.getById(assetId)
    AssetEditService.whyNotEditable(asset).foreach(why => throw IllegalOperationException(why))
    if !autoStraightenSlots.tryAcquire() then
      logger.info(s"Auto-straighten of asset [$assetId] refused: every slot is taken")
      throw BusyException(C.Msg.Err.AUTO_STRAIGHTEN_BUSY)
    try
      val angle = EditRenderer.autoStraightenAngle(app.service.asset.readOriginal(asset)(_.readAllBytes()), recipe)
      logger.debug(s"Edit of asset [$assetId]: auto-straighten answers [$angle]")
      angle
    catch
      case ex: ImageException =>
        logger.warn(s"Auto-straighten of asset [$assetId]: its original cannot be decoded: ${ex.getMessage}")
        throw IllegalOperationException(C.Msg.Err.ORIGINAL_UNREADABLE)
    finally autoStraightenSlots.release()

  /**
   * Read before a save's transaction opens, so reading the original's metadata holds no lock (on SQLite, the one write
   * connection). The save checks editability again under its lock.
   */
  private def uprightSizeOf(assetId: String): (Asset, (Int, Int)) =
    val asset = app.service.asset.getById(assetId)
    AssetEditService.whyNotEditable(asset).foreach(why => throw IllegalOperationException(why))
    (asset, app.service.asset.uprightSize(asset))

  /** None for no still image, or an original that is missing or cannot be read: a state's answer can do without it */
  private def uprightSizeIfKnown(asset: Asset): Option[(Int, Int)] =
    if !asset.isStillImage then None
    else
      try Some(app.service.asset.uprightSize(asset))
      catch
        case ex @ (_: IllegalOperationException | _: ObjectStoreException) =>
          logger.debug(s"No upright size for asset [${asset.persistedId}]: ${ex.getMessage}")
          None
        case ex: StorageException =>
          logger.warn(s"No upright size for asset [${asset.persistedId}]", ex)
          None

  /** The upright size of an original that is not there to be read: the stored one, or that turned, whichever the Edit's own is of */
  private def uprightSizeBy(asset: Asset, edit: AssetEdit): Option[(Int, Int)] =
    List((asset.width, asset.height), (asset.height, asset.width)).find(edit.recipe.editedSize(_, _) == (edit.width, edit.height))

  /**
   * Reads the asset after the lock so its revision matches the Edit's rendered version. The asset is locked before the Edit, the
   * order a render's write and an asset delete use, so none of them deadlock.
   */
  private def lockAt(assetId: String, base: Int, upright: (Int, Int)): (Asset, Option[AssetEdit]) =
    assetDao.lockUnpurged(assetId): Unit
    val edit = dao.getForUpdate(assetId)
    val asset = assetDao.getById(assetId)
    AssetEditService.whyNotEditable(asset).foreach(why => throw IllegalOperationException(why))
    if edit.fold(0)(_.editVersion) != base then
      logger.info(s"Edit of asset [$assetId]: a save built on version [$base] refused, the Edit has moved on since")
      throw EditConflictException(stateOf(asset, edit, upright = Some(upright)))
    (asset, edit)

  private def stateOf(asset: Asset, edit: Option[AssetEdit], upright: Option[(Int, Int)] = None): EditState =
    EditState(
      editVersion = edit.fold(0)(_.editVersion),
      recipe = edit.fold(EditRecipe.Identity)(_.recipe),
      renderedVersion = edit.flatMap(_.renderedVersion),
      rev = asset.editRev,
      edited = edit.exists(_.isEdited),
      width = edit.map(_.width),
      height = edit.map(_.height),
      upright = upright
    )
