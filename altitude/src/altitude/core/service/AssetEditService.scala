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
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValues
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.MimedPreviewData
import altitude.core.models.User
import altitude.core.transactions.TransactionManager
import altitude.core.util.EditRenderer

object AssetEditService:

  enum EditedImage:
    case Current(image: MimedPreviewData)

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
  private def history: LibraryHistoryService = app.service.libraryHistory

  private[core] val autoStraightenSlots = Semaphore(app.renderParallelism)

  def get(assetId: String): EditState =
    val upright = uprightSizeIfKnown(app.service.asset.getById(assetId))
    txManager.asReadOnly {
      stateOf(assetDao.getById(assetId), dao.get(assetId), upright = upright)
    }

  def status(assetId: String): EditState =
    txManager.asReadOnly {
      stateOf(assetDao.getById(assetId), dao.get(assetId))
    }

  def editOf(asset: Asset, isOriginalUnavailable: Boolean = false): Option[EditState] =
    val (current, edit) = txManager.asReadOnly((assetDao.getById(asset.persistedId), dao.get(asset.persistedId)))
    edit.map {
      edit =>
        val upright = if isOriginalUnavailable then uprightSizeBy(current, edit) else uprightSizeIfKnown(current)
        stateOf(current, Some(edit), upright = upright)
    }

  def save(assetId: String, base: Int, recipe: EditRecipe, account: User): EditState =
    saveNormalized(assetId, base, EditRecipe.parse(recipe.toJson), account)

  @tailrec private def saveNormalized(assetId: String, base: Int, normalized: EditRecipe, account: User): EditState =
    val (read, upright) = uprightSizeOf(assetId)

    val saved =
      history.recording[Option[(EditState, EditRecipe)]](_.flatMap((_, former) => entryOf(assetId, former, normalized))) {
        app.service.user.lockActor(account.persistedId): Unit
        val (asset, edit) = lockAt(assetId, base, upright)
        val former = edit.fold(EditRecipe.Identity)(_.recipe)

        if asset.checksum != read.checksum then None
        else if normalized == former then
          logger.debug(s"Edit of asset [$assetId]: the save is the Edit at version [$base], nothing to save")
          Some(stateOf(asset, edit, upright = Some(upright)) -> former)
        else
          val editVersion = base + 1
          val (width, height) = normalized.editedSize(upright._1, upright._2)
          val isEdited = !normalized.isIdentity
          edit match
            case Some(_) => dao.save(assetId, editVersion, normalized, isEdited, width, height, account.persistedId)
            case None =>
              dao.insert(
                AssetEdit(assetId, normalized, editVersion, isEdited = isEdited, width = width, height = height),
                account.persistedId)
          txManager.afterCommit {
            logger.info(s"Edit of asset [$assetId]: edit version [$editVersion] saved by account [${account.persistedId}]")
            app.service.editRender.enqueue(assetId)
          }
          Some(stateOf(asset, dao.get(assetId), upright = Some(upright)) -> former)
      }
    saved match
      case Some((state, _)) => state
      case None => saveNormalized(assetId, base, normalized, account)

  private def entryOf(assetId: String, former: EditRecipe, saved: EditRecipe): Option[LibraryHistoryEntry] =
    Option.unless(saved.looksLike(former)) {
      val action = if saved.isIdentity then HistoryAction.EditReverted else HistoryAction.EditSaved
      history.entryFor(action, Set(assetId), changes = controlsChanged(former, saved))
    }

  private def controlsChanged(former: EditRecipe, saved: EditRecipe): List[HistoryChange] =
    def valueOf(json: ujson.Value): HistoryValues = json match
      case ujson.Null => HistoryValues()
      case ujson.Str(text) => HistoryValues.of(text)
      case value => HistoryValues.of(value.render())

    val (before, after) = (former.toJson, saved.toJson)
    for
      (control, value) <- after.value.toList
      if control != "cropFitted" && value != before(control)
    yield HistoryChange(HistoryProperty.EditControl, Some(control), valueOf(before(control)), valueOf(value))

  private[service] def originalReplaced(assetId: String, upright: Option[(Int, Int)]): Unit =
    dao.getForUpdate(assetId).foreach {
      edit =>
        dao.setToRender(assetId, upright.map((width, height) => edit.recipe.editedSize(width, height))): Unit
        txManager.afterCommit(app.service.editRender.enqueue(assetId))
    }

  private[service] def renderAllAgain(repositoryId: String): Unit =
    app.service.repository.inRepository(repositoryId)(_ => txManager.withTransaction(dao.setAllToRender()): Unit)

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

  def autoStraighten(assetId: String, recipe: EditRecipe): Option[Double] =
    val asset = app.service.asset.getById(assetId)
    AssetEditService.whyNotEditable(asset).foreach(why => throw IllegalOperationException(why))
    if !autoStraightenSlots.tryAcquire() then
      logger.info(s"Auto-straighten of asset [$assetId] refused: every slot is taken")
      throw BusyException(C.Msg.Err.AUTO_STRAIGHTEN_BUSY)
    try
      val angle = EditRenderer.autoStraightenAngle(app.service.asset.readShown(asset)(_.readAllBytes()), recipe)
      logger.debug(s"Edit of asset [$assetId]: auto-straighten answers [$angle]")
      angle
    catch
      case ex: ImageException =>
        logger.warn(s"Auto-straighten of asset [$assetId]: its original cannot be decoded: ${ex.getMessage}")
        throw IllegalOperationException(C.Msg.Err.ORIGINAL_UNREADABLE)
    finally autoStraightenSlots.release()

  private def uprightSizeOf(assetId: String): (Asset, (Int, Int)) =
    val asset = app.service.asset.getById(assetId)
    AssetEditService.whyNotEditable(asset).foreach(why => throw IllegalOperationException(why))
    (asset, app.service.asset.uprightSize(asset))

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

  private def uprightSizeBy(asset: Asset, edit: AssetEdit): Option[(Int, Int)] =
    List((asset.width, asset.height), (asset.height, asset.width)).find(edit.recipe.editedSize(_, _) == (edit.width, edit.height))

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
