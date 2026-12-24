package altitude.core.service

import java.util.concurrent.ConcurrentHashMap
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.TimeoutException
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.AltitudeActorSystem
import altitude.core.FileChangedException
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.dao.AssetDao
import altitude.core.models.Asset
import altitude.core.models.AssetWithData
import altitude.core.models.Face
import altitude.core.models.Feature
import altitude.core.models.Repository
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.PipelineTypes.PipelineContext
import altitude.core.pipeline.PipelineUtils.withContext
import altitude.core.transactions.TransactionManager

object FaceScanService:
  private enum Outcome:
    /** Its Faces are those in its file as it is now, or none can be found in it */
    case Scanned

    /** It was recycled, purged or refreshed meanwhile */
    case PassedOver

    /** Its original, the store or the database failed, or the scan had to stop: a later scan looks at it again */
    case Left

/**
 * Finds the faces of the assets in which nobody has looked for them (`asset.is_face_scanned`), as they were imported, or their
 * files rewritten, while their Library had People off. One scan of a Library runs at a time. It is started whenever there may be
 * something to find: as People is turned on, at the start and daily, as the Library's files can be reached again, and as an
 * import completes that began while People was off. It stops as People is turned off, and the next one goes on from there.
 *
 * It shares the import's threads, whose face detectors it uses, and like an import detects several assets at once and matches
 * their faces to people one asset at a time.
 */
class FaceScanService(app: Altitude):
  import FaceScanService.Outcome

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val txManager: TransactionManager = app.txManager
  private val assetDao: AssetDao = app.DAO.asset

  private given system: ActorSystem[AltitudeActorSystem.Command] = app.actorSystem
  private given dispatcher: ExecutionContext = app.importDispatcher

  @volatile private var stopping = false

  // By Library: the scans under way, each with whether it was asked for again since it read what there is to scan
  private val underWay = ConcurrentHashMap[String, java.lang.Boolean]()

  /** Test hook run once an asset's faces were found, before they are stored, with the asset's ID */
  @volatile private[core] var beforeStore: String => Unit = _ => ()

  private[core] def isIdle: Boolean = underWay.isEmpty

  /** [[start]] for every Library, logging a failure, as the start and the daily tasks go on whatever it is */
  def startAll(): Unit =
    try app.service.repository.getAll.foreach(library => start(library.persistedId))
    catch case NonFatal(e) => logger.error("The faces that were missed are not looked for: the Libraries cannot be read", e)

  /** Scans the Library in the background, or has the scan under way look once more at its end. Nothing with People off. */
  def start(repositoryId: String): Unit =
    if !stopping && Option(underWay.put(repositoryId, true)).isEmpty then
      Thread.ofVirtual().name(s"face-scan-$repositoryId").start(() => scanAsAsked(repositoryId)): Unit

  /** [[start]] for an asset whose file was read while People was off, where it is on by the time the asset is in the Library */
  def startFor(asset: Asset): Unit =
    if asset.isFaceScanned.contains(false) && isOn then start(RequestContext.getRepository.persistedId)

  /** Starts no scan any more, and waits up to the shutdown timeout for the assets under way */
  def shutdown(): Unit =
    stopping = true
    val timeout = app.settings.server.pipelineShutdownTimeout.seconds
    val deadline = timeout.fromNow
    while !isIdle && deadline.hasTimeLeft() do Thread.sleep(50)
    if !isIdle then
      logger.warn(s"Face scans still under way after $timeout are left as they are: ${underWay.keySet.asScala.mkString(", ")}")

  private def isOn: Boolean = app.settings.library.has(Feature.People)

  private def scanAsAsked(repositoryId: String): Unit =
    while
      underWay.put(repositoryId, false)
      try app.service.library.inRepository(repositoryId)(scan)
      catch case NonFatal(e) => logger.error(s"The face scan of Library [$repositoryId] failed", e)
      !underWay.remove(repositoryId, false)
    do ()

  private def goesOn(library: Repository): Boolean = !stopping && isOn && app.service.fileStores.isReachable(library)

  private def scan(library: Repository): Unit =
    val assetIds = if goesOn(library) then app.service.asset.getNotFaceScanned else Nil
    if assetIds.nonEmpty then
      logger.info(s"Looking for faces in ${assetIds.size} assets. Repo: ${library.name}")
      val scope = TaskScope.Library(library.persistedId)
      app.service.progress.track(TaskOf(TaskClass.People, TaskPhase.FindingFaces, scope, label = None)) {
        task =>
          task.expect(assetIds.size)
          val context = PipelineContext(library, account = None)
          def inLibrary[A](work: => A): Future[A] = Future(withContext(context)(work))

          val scanned = Source(assetIds)
            .mapAsync(app.importParallelism)(id => inLibrary(found(library, id)))
            .mapAsync(1) {
              case Right(dataAsset) => inLibrary(stored(library, dataAsset))
              case Left(outcome) => Future.successful(outcome)
            }
            .map {
              outcome =>
                if outcome != Outcome.Left then task.advance()
                outcome
            }
            .runWith(Sink.seq)
          val counts = Await.result(scanned, Duration.Inf).groupMapReduce(identity)(_ => 1)(_ + _).withDefaultValue(0)
          logger.info(
            s"Looked for faces in ${counts(Outcome.Scanned)} assets, passed over ${counts(Outcome.PassedOver)} and left " +
              s"${counts(Outcome.Left)} for a later scan. Repo: ${library.name}")
      }

  private def found(library: Repository, assetId: String): Either[Outcome, AssetWithData] =
    if !goesOn(library) then Left(Outcome.Left)
    else
      try
        val asset: Asset = app.service.asset.getById(assetId)
        try Right(findFaces(asset))
        catch case NonFatal(e) => Left(givenUp(asset, e))
      catch
        case _: NotFoundException => Left(Outcome.PassedOver)
        case NonFatal(e) => Left(left(assetId, e))

  /** The asset with the faces in its original as that is now, and the Image quality that it has with them */
  private[core] def findFaces(asset: Asset): AssetWithData =
    val staged = app.service.asset.readOriginal(asset)(app.service.staging.stage)
    try
      // Asked once it has been read. One that was rewritten has its Faces found by the refresh to come
      if !app.service.asset.isOfItsOriginal(asset) then throw FileChangedException()
      val dataAsset = AssetWithData(asset, staged)
      app.service.asset.measureFaces(dataAsset.copy(detectedFaces = Some(app.service.faceRecognition.detect(dataAsset))))
    finally app.service.staging.discard(staged)

  private def stored(library: Repository, dataAsset: AssetWithData): Outcome =
    val asset = dataAsset.asset
    if !goesOn(library) then Outcome.Left
    else
      try
        beforeStore(asset.persistedId)
        val isStored = app.service.faceRecognition.withImages(asset.persistedId, dataAsset.detectedFaces.get)(store(asset, _))
        if isStored then Outcome.Scanned else Outcome.PassedOver
      catch
        case NonFatal(e) =>
          app.service.faceRecognition.discardDetected(dataAsset)
          givenUp(asset, e)

  /** Has the asset's Faces be these and marks it, unless it is not as it was read any more; whether it did */
  private[core] def store(asset: Asset, faces: List[Face]): Boolean =
    marking(asset)(app.service.faceRecognition.replaceFaces(asset, faces))

  /**
   * Marks the asset and does `write`, in one transaction which locks the asset before the people of its Faces (**Lock order**).
   * Neither where it was recycled, purged, rewritten or marked since it was read.
   */
  private def marking(asset: Asset)(write: => Unit): Boolean =
    txManager.withTransactionRetryingDeadlocks(
      s"The face scan of asset [${asset.persistedId}]",
      LibraryService.COMPLETION_ATTEMPTS) {
      val isAsRead = assetDao
        .lockCompleted(Set(asset.persistedId))
        .exists(stored => !stored.isRecycled && stored.checksum == asset.checksum)
      val isMarked = isAsRead && assetDao.setFaceScanned(asset) == 1
      if isMarked then write
      isMarked
    }

  /** What fails on the content of the file would fail on every scan, so the asset is marked and keeps the Faces it has, if any */
  private def givenUp(asset: Asset, failure: Throwable): Outcome =
    DropCause.of(failure).kind match
      case DropCause.Kind.Undecodable | DropCause.Kind.Duplicate =>
        logger.warn(s"No faces can be found in $asset, which is not scanned again: ${failure.getMessage}")
        try if marking(asset)(()) then Outcome.Scanned else Outcome.PassedOver
        catch case NonFatal(e) => left(asset.persistedId, e)
      case _ => left(asset.persistedId, failure)

  private def left(assetId: String, failure: Throwable): Outcome =
    logger.warn(s"The faces of asset [$assetId] are looked for by a later scan: $failure")
    Outcome.Left
