package altitude.core.service

import org.opencv.core.Mat

import scala.util.control.NonFatal

import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.dao.AssetDao
import altitude.core.dao.NearDuplicateDao
import altitude.core.models.Asset
import altitude.core.models.Feature
import altitude.core.models.Picture
import altitude.core.models.Repository
import altitude.core.models.TaskClass
import altitude.core.models.TaskPhase
import altitude.core.models.TaskScope
import altitude.core.service.filestore.FileStores
import altitude.core.transactions.TransactionManager
import altitude.core.util.ImageUtil
import altitude.core.util.NearDuplicateRule
import altitude.core.util.PixelComparison

object NearDuplicateCheckService:
  val MAX_PAIRS: Int = 100

  private val MAX_STORED_SCORE: Double = 20

  private enum Outcome:
    case Checked

    case PassedOver

    case Left

class NearDuplicateCheckService(
    txManager: TransactionManager,
    settings: SettingsService,
    assetDao: AssetDao,
    nearDuplicateDao: NearDuplicateDao,
    repositoryService: RepositoryService,
    assetService: AssetService,
    fileStores: FileStores,
    progress: ProgressService,
    isImportEnabled: () => Boolean)
  extends BackgroundCheck("duplicate check", repositoryService, settings, fileStores):
  import NearDuplicateCheckService.*

  def startFor(asset: Asset): Unit =
    val isComparable = asset.perceptualHash.isDefined && asset.sceneEmbeddings.dinov2.isDefined
    if isComparable && isOn then start(RequestContext.getRepository.persistedId)

  override protected def isOn: Boolean = isImportEnabled() && settings.library.has(Feature.Triage)

  override protected def checkWaiting(library: Repository): Unit =
    val waiting = if goesOn(library) then txManager.asReadOnly(nearDuplicateDao.getWaiting) else Nil
    if waiting.nonEmpty then
      logger.info(s"Looking for duplicates of ${waiting.size} assets. Repo: ${library.name}")
      val scope = TaskScope.Library(library.persistedId)
      progress.track(TaskOf(TaskClass.NearDuplicate, TaskPhase.FindingNearDuplicates, scope, label = None)) {
        task =>
          task.expect(waiting.size)
          val candidates = txManager.asReadOnly(nearDuplicateDao.getCandidates)
          val counts = waiting
            .map {
              assetId =>
                if goesOn(library) then
                  val outcome = check(library, assetId, candidates)
                  task.advance()
                  outcome
                else Outcome.Left
            }
            .groupMapReduce(identity)(_ => 1)(_ + _)
            .withDefaultValue(0)
          val summary =
            s"Looked for duplicates of ${counts(Outcome.Checked)} assets, passed over ${counts(Outcome.PassedOver)} and left " +
              s"${counts(Outcome.Left)} for a later check. Repo: ${library.name}"
          if counts(Outcome.Left) > 0 && goesOn(library) then logger.warn(summary) else logger.info(summary)
      }

  private def check(library: Repository, assetId: String, candidates: List[Picture]): Outcome =
    try
      val asset: Asset = assetService.getById(assetId)
      val copies = compared(library, asset, similarTo(asset, candidates))
      if !goesOn(library) then Outcome.Left
      else
        beforeStore(assetId)
        if store(asset, copies) then Outcome.Checked else Outcome.PassedOver
    catch
      case _: NotFoundException => Outcome.PassedOver
      // NonFatal is not enough: an `Error` would end the thread, and the Library would count as being checked for good
      case e: Throwable =>
        if NonFatal(e) then logger.debug(s"The duplicates of asset [$assetId] are looked for by a later check: $e")
        else logger.error(s"The duplicate check of asset [$assetId] failed", e)
        Outcome.Left

  private def similarTo(asset: Asset, candidates: List[Picture]): List[String] =
    if asset.isExternal || !asset.isStillImage then Nil
    else
      txManager.asReadOnly {
        val assetId = asset.persistedId
        val (width, height) = asset.uprightSize
        val picture = Picture.of(asset).copy(width = width, height = height)
        val dismissed = nearDuplicateDao.getDismissed(assetId)
        val embedding = nearDuplicateDao.getEmbeddings(Set(assetId)).get(assetId)
        candidates.iterator
          .filter(other => other.assetId != assetId && NearDuplicateRule.isCandidate(picture, other))
          .map(_.assetId)
          .filterNot(dismissed)
          .grouped(MAX_PAIRS)
          .flatMap {
            otherIds =>
              val embeddings = nearDuplicateDao.getEmbeddings(otherIds.toSet)
              otherIds.filter(otherId => NearDuplicateRule.isSimilar(embedding, embeddings.get(otherId)))
          }
          .take(MAX_PAIRS)
          .toList
      }

  private def compared(library: Repository, asset: Asset, otherIds: List[String]): List[(Asset, Double)] =
    if otherIds.isEmpty then Nil
    else
      withPicture(asset) {
        picture => otherIds.takeWhile(_ => goesOn(library)).flatMap(otherId => scored(library, asset, picture, otherId))
      }

  private def scored(library: Repository, asset: Asset, picture: Mat, otherId: String): Option[(Asset, Double)] =
    try
      val other: Asset = assetService.getById(otherId)
      withPicture(other) {
        otherPicture =>
          val (first, second) = if asset.persistedId < otherId then (picture, otherPicture) else (otherPicture, picture)
          PixelComparison.score(first, second).filter(_ <= MAX_STORED_SCORE).map((other, _))
      }
    catch
      case _: NotFoundException => None
      case failure: ObjectStoreException if !failure.reason.needsAdmin => throw failure
      case NonFatal(e) =>
        fileStores.requireStillReachable(library)
        logger.warn(s"Asset [${asset.persistedId}] cannot be compared with asset [$otherId]", e)
        None

  private def withPicture[A](asset: Asset)(work: Mat => A): A =
    val image = ImageUtil.matFromBytes(assetService.readShown(asset)(_.readAllBytes()))
    try work(image)
    finally image.release()

  private def store(asset: Asset, copies: List[(Asset, Double)]): Boolean =
    txManager.withTransaction {
      val checksums =
        assetDao
          .lockCompleted((asset :: copies.map(_._1)).map(_.persistedId).toSet)
          .map(stored => stored.persistedId -> stored.checksum)
          .toMap
      def isAsRead(read: Asset): Boolean = checksums.get(read.persistedId).contains(read.checksum)

      val isCurrent = isAsRead(asset)
      if isCurrent then
        val scores = copies.collect { case (other, score) if isAsRead(other) => other.persistedId -> score }.toMap
        nearDuplicateDao.replacePairs(asset.persistedId, scores)
        nearDuplicateDao.clearWaiting(asset.persistedId): Unit
      isCurrent
    }
