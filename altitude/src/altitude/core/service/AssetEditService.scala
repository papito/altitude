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
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetEditDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Asset
import altitude.core.models.AssetEdit
import altitude.core.models.EditRecipe
import altitude.core.models.EditState
import altitude.core.models.MimedPreviewData
import altitude.core.models.User
import altitude.core.transactions.TransactionManager
import altitude.core.util.EditRenderer
import altitude.core.util.Util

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
  private[core] val autoStraightenSlots = Semaphore(app.editRenderParallelism)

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

  /** Those of the assets that are Kept originals whose edited assets are not marked for purging, in one statement */
  def keptOriginals(assetIds: Set[String]): Set[String] =
    txManager.asReadOnly(dao.editedAssetsOf(assetIds).keySet)

  /**
   * Saves `recipe` on top of version `base`. A recipe equal to the current Edit writes nothing; Revert to original saves the
   * identity. A save that leaves a managed image edited puts a Kept original of it in the Trash, unless its Edit has one that is
   * not marked for purging or the store cannot make its files. Where the original of an External asset is read as another one
   * meanwhile (`LibraryService.completeRefresh`), or the owner of an asset whose original it keeps changes, the save starts over.
   *
   * @throws IllegalOperationException
   *   for an asset that is not a still image, is in the trash, or whose original is missing
   * @throws EditConflictException
   *   when the version is not `base`, carrying the current state
   */
  def save(assetId: String, base: Int, recipe: EditRecipe, account: User): EditState =
    // Normalized as a client's is, so the Edit compared, stored and answered is the same one
    saveNormalized(assetId, base, EditRecipe.parse(recipe.toJson), account)

  /**
   * Reads the upright size and makes the Kept original's files before the transaction, as both read the original. Under the locks
   * it decides again, and starts over where what it decided on has changed. A rollback deletes the files; once its transaction is
   * over, the save deletes them where no row names them, also where the transaction never began.
   */
  @tailrec private def saveNormalized(assetId: String, base: Int, normalized: EditRecipe, account: User): EditState =
    val (read, upright) = uprightSizeOf(assetId)
    val wasDue = txManager.asReadOnly(isKeptOriginalDue(read, normalized, dao.get(assetId)))
    val keptId = if wasDue then keepFiles(assetId) else None
    var unclaimed = keptId

    val saved =
      try
        txManager.withTransaction {
          keptId.foreach(id => txManager.afterRollback(app.service.fileStore.purgeAssetById(id)))
          lockAccounts(account, keptId.map(_ => read.ownerUserId))
          val (asset, edit) = lockAt(assetId, base, upright)
          lazy val isDue = isKeptOriginalDue(asset, normalized, edit)

          if asset.checksum != read.checksum || keptId.isDefined && asset.ownerUserId != read.ownerUserId then
            Left("its original or its owner changed since it was read")
          else if normalized == edit.fold(EditRecipe.Identity)(_.recipe) then
            logger.debug(s"Edit of asset [$assetId]: the save is the Edit at version [$base], nothing to save")
            Right(stateOf(asset, edit, upright = Some(upright)))
          else if isDue && !wasDue then Left("a Kept original is due, which it was not as the asset was read")
          else
            val kept = keptId.filter(_ => isDue)
            kept.foreach {
              id =>
                app.service.library.keepOriginal(assetId, id)
                unclaimed = None
            }
            val locked = dao.getForUpdate(assetId)
            // A purge's delete of the Kept original clears the link without the asset's lock; one just added replaces it anyway
            if kept.isEmpty && locked.flatMap(_.keptOriginalId) != edit.flatMap(_.keptOriginalId) then
              Left("its Kept original was purged meanwhile")
            else Right(write(asset, locked, base + 1, normalized, upright, kept, account))
        }
      finally unclaimed.foreach(app.service.fileStore.purgeAssetById)
    saved match
      case Right(state) => state
      case Left(why) =>
        logger.debug(s"Edit of asset [$assetId]: $why; the save starts over")
        saveNormalized(assetId, base, normalized, account)

  private def write(
      asset: Asset,
      edit: Option[AssetEdit],
      editVersion: Int,
      recipe: EditRecipe,
      upright: (Int, Int),
      kept: Option[String],
      account: User): EditState =
    val assetId = asset.persistedId
    val (width, height) = recipe.editedSize(upright._1, upright._2)
    val isEdited = !recipe.isIdentity
    edit match
      case Some(_) => dao.save(assetId, editVersion, recipe, isEdited, width, height, account.persistedId, kept)
      // No Edit row to lock yet: the asset lock every save takes before the Edit holds off a concurrent first save, which then
      // finds a later version and conflicts
      case None =>
        val first =
          AssetEdit(assetId, recipe, editVersion, isEdited = isEdited, width = width, height = height, keptOriginalId = kept)
        dao.insert(first, account.persistedId)
    txManager.afterCommit {
      logger.info(s"Edit of asset [$assetId]: edit version [$editVersion] saved by account [${account.persistedId}]")
      app.service.editRender.enqueue(assetId)
    }
    stateOf(asset, dao.get(assetId), upright = Some(upright))

  /**
   * Share-locks the saver, whom the Edit names, and the asset's `owner` where a Kept original's row is to name it, in ID order
   * before the asset, as an account write locks the account before its assets.
   */
  private def lockAccounts(saver: User, owner: Option[String]): Unit =
    (saver.persistedId :: owner.toList).distinct.sorted.foreach {
      id => if id == saver.persistedId then app.service.user.lockActor(id): Unit else app.service.user.shareLock(id)
    }

  private def isKeptOriginalDue(asset: Asset, recipe: EditRecipe, edit: Option[AssetEdit]): Boolean =
    !recipe.isIdentity && recipe != edit.fold(EditRecipe.Identity)(_.recipe) && !asset.isExternal &&
      !edit.flatMap(_.keptOriginalId).exists {
        keptId => assetDao.standingOf(Set(keptId)).get(keptId).contains(AssetDao.Standing.Live)
      }

  /**
   * A new ID holding the files of the asset's Kept original. None where the store cannot make them: the save goes on without
   * one, as the original is never written, and the next save tries again.
   */
  private def keepFiles(assetId: String): Option[String] =
    val keptId = BaseDao.genId
    try
      app.service.fileStore.keepOriginal(assetId, keptId)
      Some(keptId)
    catch
      case ex: Exception =>
        app.service.fileStore.purgeAssetById(keptId)
        logger.warn(s"Edit of asset [$assetId]: no Kept original, as the store cannot make its files: ${ex.getMessage}")
        None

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

  /**
   * Reverts the Edits of the assets whose Kept originals are restored (`AssetEditDao.revert`), in the caller's transaction, after
   * its locks of the assets, the stats and people (**Lock order**). The sizes come from the rows as locked, as no original is
   * read in a transaction. Once committed, the render drops the edited images of each Edit reverted.
   */
  private[service] def restoreOriginals(assets: List[Asset]): Unit =
    val byId = assets.map(asset => asset.persistedId -> asset).toMap
    val edits = dao.getForUpdate(byId.keySet)
    dao.revert(edits.map {
      edit =>
        val asset = byId(edit.assetId)
        edit.assetId -> uprightSizeBy(asset, edit).getOrElse((asset.width, asset.height))
    }.toMap)
    val reverted = edits.filter(_.isEdited).map(_.assetId)
    if reverted.nonEmpty then
      txManager.afterCommit {
        logger.info(s"Edits reverted to their originals, as their Kept originals were restored: ${Util.inBrief(reverted)}")
        reverted.foreach(app.service.editRender.enqueue(_))
      }

  /**
   * Only the current revision's edited image is stored, so an earlier `rev` (a page built before the latest render) is `Moved`
   * rather than answered with bytes it did not name.
   *
   * @throws NotFoundException
   *   for revision 0, one above the asset's (it may name other bytes later), or an asset with no edited images
   */
  def editedImage(assetId: String, rev: Int, kind: String): AssetEditService.EditedImage =
    val current = txManager.asReadOnly(assetDao.getById(assetId).editRev)
    if rev < 1 || rev > current then
      throw NotFoundException(s"Asset [$assetId] has no edited $kind at revision [$rev]; its revision is [$current]")
    if rev < current then
      logger.debug(s"Edited $kind of asset [$assetId] asked for at revision [$rev], moved to [$current]")
      AssetEditService.EditedImage.Moved(current)
    else AssetEditService.EditedImage.Current(app.service.fileStore.getEditedImage(assetId, kind))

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

  /** None for no still image or a missing original: a state's answer can do without it */
  private def uprightSizeIfKnown(asset: Asset): Option[(Int, Int)] =
    if !asset.isStillImage then None
    else
      try Some(app.service.asset.uprightSize(asset))
      catch
        case ex: IllegalOperationException =>
          logger.debug(s"No upright size for asset [${asset.persistedId}]: ${ex.getMessage}")
          None

  /** The upright size of an original that is not read: the stored one, or that turned, whichever the Edit's own is of */
  private def uprightSizeBy(asset: Asset, edit: AssetEdit): Option[(Int, Int)] =
    List((asset.width, asset.height), (asset.height, asset.width)).find(edit.recipe.editedSize(_, _) == (edit.width, edit.height))

  /**
   * Locks the asset, then reads it, so its revision matches the Edit's rendered version. The Edit, locked after the stats
   * (**Lock order**), is read unlocked: under the asset's lock nothing the save decides on but its link to a Kept original can
   * change.
   */
  private def lockAt(assetId: String, base: Int, upright: (Int, Int)): (Asset, Option[AssetEdit]) =
    assetDao.lockUnpurged(assetId): Unit
    val asset = assetDao.getById(assetId)
    val edit = dao.get(assetId)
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
