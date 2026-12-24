package altitude.core.service

import java.util.concurrent.ConcurrentHashMap
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Flow
import org.opencv.core.Mat
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.TimeoutException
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
import altitude.core.pipeline.PipelineUtils.withContext
import altitude.core.pipeline.QueuedPipeline
import altitude.core.transactions.TransactionManager
import altitude.core.util.EditRenderer
import altitude.core.util.ImageUtil

object EditRenderService:

  /** How long after the last save of an Edit its render is offered to the queue */
  val DEBOUNCE: FiniteDuration = C.Edit.RENDER_DEBOUNCE_MS.millis

  /**
   * Retries of a failed render, the delay doubling from twice the debounce. After the last, the next startup tries again, or the
   * end of an outage of the Library's Object store.
   */
  val MAX_RETRIES = 5

  enum Outcome:
    /** The edited images are stored under revision `rev` */
    case Rendered(editVersion: Int, rev: Int)

    /** The Edit is the identity: the asset shows its original again and has no edited images */
    case Original(editVersion: Int)

    /** The Edit was saved again while the render ran, or the original replaced: its images go, and the asset is queued again */
    case Discarded

    /**
     * Nothing is stored, and the asset shows what it did. Either the Library is not Reachable, and its pending Edits are queued
     * once it is ([[EditRenderService.requeuePendingRenders]]). Or the original of the External asset is away, as on a drive that
     * is, or was rewritten and the asset is not of what it has now yet: the Edit is rendered once a scan finds the original as
     * the asset was made from it ([[EditRenderService.enqueueWaiting]]), or the asset is refreshed
     * (`LibraryService.completeRefresh`).
     */
    case Waiting

    case UpToDate

    /** The asset or its Edit is gone (purged, or being purged) */
    case Gone

    /**
     * The original cannot be decoded, or is missing where the Library keeps it. The Edit is recorded rendered with no edited
     * images, so the asset shows its original and the next startup does not retry it; a later save is rendered anew.
     */
    case Unrenderable(editVersion: Int)

  private[service] enum Made:
    /** The edited Preview and the Display image, as WebP bytes */
    case Images(preview: Array[Byte], display: Array[Byte])

    /** Nothing: the Edit is the identity */
    case Original

    /** Nothing: the Edit cannot be rendered, why, and the failure that says so, where one does */
    case Failed(why: String, cause: Option[Throwable] = None)

    /** Nothing yet: the original of the External asset is away, or is not the one that the asset was made from */
    case AwaitsOriginal

/**
 * Renders an asset's Edit into its edited Preview and Display image on the `edit-render` queue. [[enqueue]] is debounced, so a
 * run of saves is rendered once, at the edit version it ends on. A render works outside any transaction, and its images are shown
 * only if the Edit is still at the edit version it read; otherwise the asset is queued again. One render of an asset runs at a
 * time. Each render stores its edited images under a revision (`asset.edit_rev`) never reused for the asset, so their names in
 * the store and a content URL naming it are new for each render. What was pending at shutdown is queued again at startup
 * ([[requeuePendingRenders]]).
 */
class EditRenderService(app: Altitude):
  import EditRenderService.Made
  import EditRenderService.Outcome

  private val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: AssetEditDao = app.DAO.assetEdit
  private val assetDao: AssetDao = app.DAO.asset
  private val txManager: TransactionManager = app.txManager

  private given system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem

  /** A render scheduled by [[enqueue]], offered once its delay is over unless a later call replaced it */
  final private class Scheduled(val context: PipelineContext):
    @volatile var timer: Option[Cancellable] = None

  /** The delay of [[enqueue]]; a test that renders an Edit itself lengthens it, so the queue never races it */
  @volatile var debounce: FiniteDuration = EditRenderService.DEBOUNCE

  /** Test hook run before each queued render, with the asset's ID; a test throws there to make the render fail */
  @volatile private[core] var beforeQueuedRender: String => Unit = _ => ()

  // Set by shutdown, after which no render is queued: the next startup queues what is left
  @volatile private var stopping = false

  // The renders under way, which shutdown waits for
  private val underWay = ConcurrentHashMap.newKeySet[Future[Unit]]()

  private val scheduled = ConcurrentHashMap[String, Scheduled]()

  // The assets being rendered by the queue: one render of an asset at a time, as only the latest one's images are kept
  private val rendering = ConcurrentHashMap.newKeySet[String]()

  // By asset: how many renders in a row have failed, which sets the retry delay
  private val failures = ConcurrentHashMap[String, Int]()

  // The assets whose last render waits for an original that is away, each with its External folder. In memory, as the startup
  // renders every Edit that is left
  private val waiting = ConcurrentHashMap[String, String]()

  private val queue = QueuedPipeline[(String, PipelineContext)](
    "edit-render",
    Flow[(String, PipelineContext)].mapAsyncUnordered(app.editRenderParallelism) {
      (assetId, context) =>
        val rendering = renderedOnDispatcher(assetId, context)
        underWay.add(rendering)
        rendering.onComplete(_ => underWay.remove(rendering))(using ExecutionContext.parasitic)
        rendering
    },
    describe = (assetId, _) => s"the Edit of asset [$assetId]",
    // What the queue holds is dropped at shutdown and found again at startup, so it need hold no more than render at once
    bufferSize = app.editRenderParallelism,
    shutdownTimeout = () => app.settings.server.pipelineShutdownTimeout.seconds,
    restartOnFailure = app.isPipelineRestartEnabled
  )

  /** Queues the asset's Edit, in the context repository, to render after `delay`; each call restarts a waiting render's delay */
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

  /**
   * Queues the Edits of the External folder's assets whose render waits for the original ([[Outcome.Waiting]]), where a scan has
   * found the originals there as the assets were made from them. Each scan that could look into the directory calls it: the
   * originals may be back with a drive, and then nothing of them has changed. The others go on waiting.
   */
  def enqueueWaiting(externalFolderId: String): Unit =
    val assetIds = waiting.asScala.collect { case (assetId, `externalFolderId`) => assetId }.toSet
    if assetIds.nonEmpty then
      txManager.asReadOnly(app.DAO.externalFile.asTheyWere(assetIds)).foreach {
        assetId =>
          waiting.remove(assetId)
          enqueue(assetId)
      }

  /**
   * Queues the Edits of Recoverable assets that have come back, with their files or with their External folder's Restore, where
   * their edit versions are not rendered: read in one statement, however many the assets are. A render of one while the asset was
   * hidden ended waiting for the original ([[Outcome.Waiting]]), which a later scan alone would queue again ([[enqueueWaiting]]),
   * or found no asset to write to ([[Outcome.Gone]]), which nothing but the next start would.
   */
  def enqueueUnrendered(assetIds: Set[String]): Unit =
    assetIds.foreach(assetId => waiting.remove(assetId): Unit)
    txManager.asReadOnly(dao.pendingRendersOf(assetIds)).foreach(enqueue(_))

  /** Forgets what is kept of the asset between its renders, as it is gone for good */
  def forget(assetId: String): Unit =
    failures.remove(assetId)
    waiting.remove(assetId): Unit

  // The delay is over: the render is offered unless a later call replaced it, whose own delay runs on
  private def fire(assetId: String, mine: Scheduled): Unit =
    if scheduled.remove(assetId, mine) && !stopping then offer(assetId, mine.context): Unit

  private def offer(assetId: String, context: PipelineContext): Future[Unit] =
    given ExecutionContext = system.executionContext
    queue
      .offer((assetId, context))
      .recover {
        // The queue logged why; the edit version stays unrendered, which the next startup queues again
        case NonFatal(_) => logger.warn(s"The Edit of asset [$assetId] is not rendered until the next start")
      }

  /**
   * Queues, in every repository, the Edits whose edit version is not rendered (the server stopped first, or the render failed),
   * one after another under the queue's backpressure, with no account since no request queued them. The first that the queue
   * refuses ends it, as the server is stopping then (`QueuedPipeline.offerAll`).
   */
  def requeuePendingRenders(): Unit = app.service.library.forEachRepository(queuePendingRenders)

  /**
   * [[requeuePendingRenders]] for one Library, as its files can be reached again. An Edit that is queued already is up to date
   * the second time.
   */
  def requeuePendingRenders(repositoryId: String): Unit = app.service.library.inRepository(repositoryId)(queuePendingRenders)

  private def queuePendingRenders(repository: Repository): Unit =
    val pending = txManager.asReadOnly(dao.pendingRenders())
    if pending.nonEmpty then
      logger.info(s"Queueing ${pending.size} Edits to render. Repo: ${repository.name}")
      val context = PipelineContext(repository, account = None)
      queue.offerAll(
        pending.map((_, context)),
        left = s"their Edits are not rendered until the next start. Repo: ${repository.name}"): Unit

  /** Takes no more renders, drops the queued ones and waits up to the shutdown timeout for those under way */
  def shutdown(): Unit =
    stopping = true
    scheduled.values.forEach(_.timer.foreach(_.cancel()))
    scheduled.clear()
    queue.stop()
    val timeout = app.settings.server.pipelineShutdownTimeout.seconds
    try Await.ready(Future.sequence(underWay.asScala.toList)(using implicitly, system.executionContext), timeout): Unit
    catch case _: TimeoutException => logger.warn(s"Renders of Edits still under way after $timeout are left as they are")

  /**
   * Runs the render on the render dispatcher, returning a future that completes whatever it throws. Under `Future.apply` a fatal
   * error (an `OutOfMemoryError` decoding a huge original) would leave the future pending, losing the queue's slot for good, and
   * Pekko's handler of an uncaught fatal error would stop the JVM. So any `Throwable` is logged and the edit version left for the
   * next startup; [[renderOrLog]] has already retried what is not fatal.
   */
  private def renderedOnDispatcher(assetId: String, context: PipelineContext): Future[Unit] =
    val rendered = Promise[Unit]()
    app.editRenderDispatcher.execute {
      () =>
        try withContext(context)(renderOrLog(assetId))
        catch
          case fatal: Throwable =>
            if fatal.isInstanceOf[InterruptedException] then Thread.currentThread.interrupt()
            logger.error(
              s"The Edit of asset [$assetId] could not be rendered: a fatal error; it is tried again at the next start",
              fatal)
        finally rendered.success(())
    }
    rendered.future

  /**
   * Renders the asset, or queues it again when a render of it is under way. A render that throws is retried with a doubling delay
   * up to [[EditRenderService.MAX_RETRIES]] times; until one succeeds the asset shows what it did.
   */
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

  /**
   * Renders the asset's Edit in three steps: reads the Edit in a read transaction; renders and stores the edited images outside
   * any transaction ([[storeImages]]); then has the asset show them ([[record]]) if the Edit is still at the edit version read.
   * An Edit saved again meanwhile discards the result, the stored images included, and queues the asset again.
   *
   * `beforeWrite` (between the store of the images and the write of the rows) and `beforeDelete` (between the commit and the
   * delete of the images shown until then) let a test save the Edit there.
   */
  def render(assetId: String, beforeWrite: () => Unit = () => (), beforeDelete: () => Unit = () => ()): Outcome =
    val started = System.nanoTime()
    // None once the asset is gone (its Edit goes with it); Some(None) when the Edit is rendered at its edit version already. A
    // Recoverable asset's Edit is read too: its original is gone, so its render waits for it as for any original that is away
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
      // Asked first, as a request would hold a thread that all Libraries share while this one is not checked. A render that an
      // outage cuts off fails, and its retry ends here.
      case Some(Some(_)) if !app.service.fileStores.isReachable(RequestContext.getRepository) =>
        logger.debug(s"The Edit of asset [$assetId] waits until the files of its Library can be reached")
        Outcome.Waiting
      case Some(Some((editVersion, recipe, asset))) =>
        val made =
          if recipe.isIdentity then Made.Original
          // An External asset's file can come to be a Video, which is not read into memory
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

  /**
   * The bytes of the original that the asset was made from, or what the render makes without them. A `StorageException` of an
   * original that the Library keeps is thrown on, for the render to be tried again: it says nothing of the original.
   */
  private def originalFor(asset: Asset): Either[Made, Array[Byte]] =
    try
      val original = app.service.asset.readOriginal(asset)(_.readAllBytes())
      // Asked once it has been read, so that a file which changed under the read is not taken for the asset's
      Either.cond(app.service.asset.isOfItsOriginal(asset), original, Made.AwaitsOriginal)
    catch
      // The file, the drive that has it, or the leave to read it may be back
      case _: IllegalOperationException | _: StorageException if asset.isExternal => Left(Made.AwaitsOriginal)
      case _: IllegalOperationException => Left(Made.Failed("its original is missing"))

  /** The edited Preview and the Display image of the Edit, as WebP bytes */
  private def editedImagesOf(original: Array[Byte], recipe: EditRecipe): (Array[Byte], Array[Byte]) =
    val image: Mat = EditRenderer.render(original, recipe, Some(C.Edit.DISPLAY_LONG_EDGE))
    try
      (
        ImageUtil.makeImageThumbnail(image, 1, C.AssetView.PREVIEW_BOX_PIXELS),
        ImageUtil.encodeWebp(image, C.Edit.DISPLAY_WEBP_QUALITY))
    finally image.release()

  /**
   * Stores the images under a revision taken for them alone, and then has the asset show them (`record`). Where that comes to
   * another outcome, or fails, they are deleted again. No other render writes under their names, not even a retry, so a write
   * that a store still carries out after it has failed cannot replace an image that is shown.
   */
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

  /**
   * Records what a render has made (`made`: its images are stored, or there are none to show) if the Edit is still at
   * `editVersion` and the asset still of the content it was read with, under the locks of the asset and its Edit (in that order,
   * as a purge's delete takes them). The commit has the asset show the images of the new revision, or with `edit_rev` 0 its
   * original. The images it showed are deleted after that: their revision is never used again, so none that is shown is hit.
   */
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
