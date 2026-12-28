package altitude.core.service

import java.util.concurrent.ConcurrentHashMap
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.ActorSystem
import org.opencv.core.Mat
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.AltitudeActorSystem
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.RequestContext
import altitude.core.StorageException
import altitude.core.dao.AssetDao
import altitude.core.dao.AssetEditDao
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.EditRecipe
import altitude.core.models.Repository
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.RenderQueue
import altitude.core.transactions.TransactionManager
import altitude.core.util.EditRenderer
import altitude.core.util.ImageUtil

object EditRenderService:

  val DEBOUNCE: FiniteDuration = C.Edit.RENDER_DEBOUNCE_MS.millis

  val MAX_RETRIES = 5

  enum Outcome:
    case Rendered(editVersion: Int, rev: Int)

    case Original(editVersion: Int)

    case Discarded

    case Waiting

    case UpToDate

    case Gone

    case Unrenderable(editVersion: Int)

  private[service] enum Made:
    case Images(preview: Array[Byte], display: Array[Byte])

    case Original

    case Failed(why: String, cause: Option[Throwable] = None)

    case AwaitsOriginal

class EditRenderService(app: Altitude):
  import EditRenderService.Made
  import EditRenderService.Outcome

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: AssetEditDao = app.DAO.assetEdit
  private val assetDao: AssetDao = app.DAO.asset
  private val txManager: TransactionManager = app.txManager

  private given system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  final private class Scheduled(val context: PipelineContext):
    @volatile var timer: Option[Cancellable] = None

  @volatile var debounce: FiniteDuration = EditRenderService.DEBOUNCE

  @volatile private[core] var beforeQueuedRender: String => Unit = _ => ()

  @volatile private var stopping = false

  private val scheduled = ConcurrentHashMap[String, Scheduled]()

  private val rendering = ConcurrentHashMap.newKeySet[String]()

  private val failures = ConcurrentHashMap[String, Int]()

  private val waiting = ConcurrentHashMap[String, String]()

  private val queue = RenderQueue(app.renderPool, "edit-render", assetId => s"the Edit of asset [$assetId]", renderOrLog)

  def enqueue(assetId: String, delay: FiniteDuration = debounce): Unit =
    if stopping then
      logger.debug(s"Render of the Edit of asset [$assetId] not queued: the server is stopping")
      return
    val next = Scheduled(
      PipelineContext(RequestContext.getRepository, RequestContext.account.value, RequestContext.permissions.value))
    scheduled.compute(
      assetId,
      (_, previous) =>
        Option(previous).flatMap(_.timer).foreach(_.cancel())
        next.timer = Some(system.scheduler.scheduleOnce(delay, () => fire(assetId, next))(using system.executionContext))
        next
    ): Unit
    logger.debug(s"Render of the Edit of asset [$assetId] queued in $delay")

  def enqueueWaiting(externalFolderId: String): Unit =
    val assetIds = waiting.asScala.collect { case (assetId, `externalFolderId`) => assetId }.toSet
    if assetIds.nonEmpty then
      txManager.asReadOnly(app.DAO.externalFile.asTheyWere(assetIds)).foreach {
        assetId =>
          waiting.remove(assetId)
          enqueue(assetId)
      }

  def enqueueUnrendered(assetIds: Set[String]): Unit =
    assetIds.foreach(assetId => waiting.remove(assetId): Unit)
    txManager.asReadOnly(dao.pendingRendersOf(assetIds)).foreach(enqueue(_))

  def forget(assetId: String): Unit =
    failures.remove(assetId)
    waiting.remove(assetId): Unit

  private def fire(assetId: String, mine: Scheduled): Unit =
    if scheduled.remove(assetId, mine) && !stopping then offer(assetId, mine.context): Unit

  private def offer(assetId: String, context: PipelineContext): Future[Unit] =
    given ExecutionContext = system.executionContext
    queue
      .offer((assetId, context))
      .recover { case NonFatal(_) => logger.warn(s"The Edit of asset [$assetId] is not rendered until the next start") }

  def requeuePendingRenders(): Unit = app.service.repository.forEachRepository(queuePendingRenders)

  def requeuePendingRenders(repositoryId: String): Unit = app.service.repository.inRepository(repositoryId)(queuePendingRenders)

  private def queuePendingRenders(repository: Repository): Unit =
    val pending = txManager.asReadOnly(dao.pendingRenders())
    if pending.nonEmpty then
      logger.info(s"Queueing ${pending.size} Edits to render. Repo: ${repository.name}")
      val context = PipelineContext(repository, account = None)
      queue.offerAll(
        pending.map((_, context)),
        left = s"their Edits are not rendered until the next start. Repo: ${repository.name}"): Unit

  def shutdown(): Unit =
    stopping = true
    scheduled.values.forEach(_.timer.foreach(_.cancel()))
    scheduled.clear()
    queue.stop()

  private def renderOrLog(assetId: String): Unit =
    if !rendering.add(assetId) then
      logger.debug(s"The Edit of asset [$assetId] is being rendered already: queued again")
      enqueue(assetId)
      return
    try
      beforeQueuedRender(assetId)
      render(assetId): Unit
      failures.remove(assetId): Unit
    catch
      case NonFatal(ex) =>
        val tries = failures.merge(assetId, 1, _ + _)
        if tries <= EditRenderService.MAX_RETRIES then
          val delay = debounce * (1L << tries)
          logger.error(s"The Edit of asset [$assetId] could not be rendered (failure $tries); it is tried again in $delay", ex)
          enqueue(assetId, delay)
        else
          failures.remove(assetId): Unit
          logger.error(
            s"The Edit of asset [$assetId] could not be rendered $tries times; it is tried again at the next start",
            ex)
    finally rendering.remove(assetId): Unit

  def render(assetId: String, beforeWrite: () => Unit = () => (), beforeDelete: () => Unit = () => ()): Outcome =
    val started = System.nanoTime()
    val read = txManager.asReadOnly {
      dao
        .get(assetId)
        .map(
          edit =>
            Option.unless(edit.renderedVersion.contains(edit.editVersion))(
              (edit.editVersion, edit.recipe, assetDao.getIncludingRecoverable(assetId))))
    }

    read match
      case None =>
        logger.debug(s"Asset [$assetId] is gone: its Edit is not rendered")
        Outcome.Gone
      case Some(None) =>
        logger.debug(s"The Edit of asset [$assetId] is rendered at its edit version already")
        Outcome.UpToDate
      case Some(Some(_)) if !app.service.fileStores.isReachable(RequestContext.getRepository) =>
        logger.debug(s"The Edit of asset [$assetId] waits until the files of its Library can be reached")
        Outcome.Waiting
      case Some(Some((editVersion, recipe, asset))) =>
        val made =
          if recipe.isIdentity then Made.Original
          else if !asset.isStillImage then Made.Failed("its original is no still image any more")
          else
            originalFor(asset).fold(
              identity,
              original =>
                try
                  val (preview, display) = editedImagesOf(original, recipe)
                  Made.Images(preview, display)
                catch case NonFatal(ex) => Made.Failed("its original cannot be rendered", Some(ex))
            )
        def recorded(made: Outcome): Outcome =
          beforeWrite()
          record(asset, editVersion, made, beforeDelete)

        val outcome = made match
          case images: Made.Images => storeImages(assetId, editVersion, images)(recorded)
          case Made.Original => recorded(Outcome.Original(editVersion))
          case Made.Failed(_, _) => recorded(Outcome.Unrenderable(editVersion))
          case Made.AwaitsOriginal =>
            asset.externalFolderId.foreach(waiting.put(assetId, _))
            Outcome.Waiting
        val ms = (System.nanoTime() - started) / 1000000
        outcome match
          case Outcome.Rendered(rendered, rev) =>
            logger.info(s"Edit of asset [$assetId]: edit version [$rendered] rendered as revision [$rev] in $ms ms")
          case Outcome.Original(rendered) =>
            logger.info(
              s"Edit of asset [$assetId]: edit version [$rendered] is the original, its edited images dropped in $ms ms")
          case Outcome.Unrenderable(rendered) =>
            val (why, cause) = made match
              case Made.Failed(why, cause) => (why, cause)
              case _ => ("", None)
            logger.warn(
              s"Edit of asset [$assetId]: edit version [$rendered] cannot be rendered, $why; the asset shows its original",
              cause.orNull)
          case Outcome.Discarded =>
            logger.debug(s"Edit of asset [$assetId]: edit version [$editVersion] is out of date once rendered, queued again")
            enqueue(assetId)
          case other => logger.debug(s"Edit of asset [$assetId]: $other")
        outcome

  private def originalFor(asset: Asset): Either[Made, Array[Byte]] =
    try app.service.asset.bytesToEdit(asset).toRight(Made.AwaitsOriginal)
    catch
      case _: StorageException if asset.isExternal && !asset.isRaw => Left(Made.AwaitsOriginal)
      case _: IllegalOperationException if asset.isExternal || asset.isRaw => Left(Made.AwaitsOriginal)
      case _: IllegalOperationException => Left(Made.Failed("its original is missing"))

  private def editedImagesOf(original: Array[Byte], recipe: EditRecipe): (Array[Byte], Array[Byte]) =
    val image: Mat = EditRenderer.render(original, recipe, Some(C.Edit.DISPLAY_LONG_EDGE))
    try
      (
        ImageUtil.makeImageThumbnail(image, 1, C.AssetView.PREVIEW_BOX_PIXELS),
        ImageUtil.encodeWebp(image, C.Edit.DISPLAY_WEBP_QUALITY))
    finally image.release()

  private def storeImages(assetId: String, editVersion: Int, images: Made.Images)(record: Outcome => Outcome): Outcome =
    txManager.withTransaction(dao.takeRev(assetId)) match
      case None => Outcome.Gone
      case Some(rev) =>
        val rendered = Outcome.Rendered(editVersion, rev)
        var isShown = false
        try
          app.service.fileStore.addImage(assetId, AssetImage.Edited(C.DataStore.PREVIEW, rev), images.preview)
          app.service.fileStore.addImage(assetId, AssetImage.Edited(C.DataStore.DISPLAY, rev), images.display)
          val outcome = record(rendered)
          isShown = outcome == rendered
          outcome
        finally if !isShown then app.service.asset.discardImages(assetId, AssetImage.editedAt(rev))

  private def record(asset: Asset, editVersion: Int, made: Outcome, beforeDelete: () => Unit): Outcome =
    val assetId = asset.persistedId
    txManager.withTransaction {
      val edit = if assetDao.lockUnpurged(assetId) then dao.getForUpdate(assetId) else None
      edit match
        case None => Outcome.Gone
        case Some(edit) if edit.renderedVersion.contains(edit.editVersion) => Outcome.UpToDate
        case Some(edit) =>
          val current = assetDao.getById(assetId)
          if edit.editVersion != editVersion || current.checksum != asset.checksum then Outcome.Discarded
          else
            val rev = made match
              case Outcome.Rendered(_, rev) => rev
              case _ => 0
            dao.setRendered(assetId, editVersion)
            assetDao.updateById(assetId, Map(FieldConst.Asset.EDIT_REV -> rev))
            if current.editRev > 0 then
              txManager.afterCommit {
                beforeDelete()
                app.service.asset.deleteImages(assetId, AssetImage.editedAt(current.editRev))
                logger.debug(s"Edit of asset [$assetId]: its edited images of revision [${current.editRev}] were replaced")
              }
            made
    }
