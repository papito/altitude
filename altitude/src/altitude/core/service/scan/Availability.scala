package altitude.core.service.scan

import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.RequestContext
import altitude.core.dao.ScannedDirectoryDao
import altitude.core.models.Feature
import altitude.core.models.ScannedDirectory
import altitude.core.models.User
import altitude.core.util.Util

object Availability:

  /**
   * Why no directory of the context Library is scanned now, whichever it is, if anything. A scan under way asks before each file:
   * what it takes from there on would come to nothing, or into a Library that takes nothing.
   */
  def whyNoneIsScanned(app: Altitude): Option[String] =
    if !app.settings.library.has(Feature.Import) then Some(Const.ScannedDirectory.IMPORT_OFF)
    else
      val isReachable = app.service.fileStores.isReachable(RequestContext.getRepository)
      Option.unless(isReachable)(Const.ScannedDirectory.FILES_UNREACHABLE)

/**
 * Tracks scan availability and logs transitions. Status writes call `changed` in their transaction. A pause triggered by the
 * owner's eligibility calls it after the pause commits. For status writes, `flipped` runs only when availability changes.
 */
class Availability(
    app: Altitude,
    dao: ScannedDirectoryDao[? <: ScannedDirectory],
    owners: OwnerRules,
    named: String,
    changed: () => Unit = () => (),
    flipped: (String, Option[String]) => Unit = (_, _) => ()):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // Remember the last reason to avoid logging the same blocked scan every round.
  private val notScanned = ConcurrentHashMap[String, String]()

  /**
   * If pausing for an ineligible owner loses to a concurrent edit, skip this scan and let the next one read fresh state. No scan
   * waits for what holds back all those of the Library ([[Availability.whyNoneIsScanned]]): it would hold a thread, and one
   * starts once Import is on (`SettingsService.onFeatures`) or the files can be reached (`FileStores.onChange`).
   */
  def heldBack(directory: ScannedDirectory, name: String, owner: User, lost: Option[String] = None): Option[ScanResult] =
    val id = directory.persistedId

    def blocked(reason: String): Option[ScanResult] =
      if notScanned.put(id, reason) != reason then logger.info(s"$named [$id] \"$name\" is not scanned: $reason")
      Some(ScanResult.Blocked(reason))

    if directory.isPaused then blocked(directory.statusReason.getOrElse(Const.ScannedDirectory.PAUSED))
    else if !OwnerRules.mayOwn(owner) then
      owners.pauseFor(id, owner) match
        case Some(reason) =>
          changed()
          blocked(reason)
        case None =>
          logger.info(s"$named [$id] \"$name\" changed since its scan read it, which is not started: the next one reads it again")
          Some(ScanResult.NotStarted)
    else
      lost.orElse(Availability.whyNoneIsScanned(app)).map(blocked).getOrElse {
        if notScanned.remove(id) != null then logger.info(s"$named [$id] \"$name\" is scanned again")
        None
      }

  /**
   * An unchanged status skips the write. Otherwise the locked row supplies the previous status, and the update skips directories
   * that were paused or moved since the scan read them.
   */
  def store(directory: ScannedDirectory, name: String, problem: Option[String]): Unit =
    val isChanged = directory.statusReason != problem && app.txManager.withTransaction {
      val wasAvailable = dao.lock(directory.persistedId).exists(_.statusReason.isEmpty)
      val updated = dao.setStatusReason(directory.persistedId, directory.path, problem) > 0
      if updated then
        changed()
        if wasAvailable != problem.isEmpty then flipped(directory.persistedId, problem)
      updated
    }
    if isChanged then logChange(directory, name, problem)

  /**
   * Takes the new reason from the locked row and `problem` so the caller can write it with the rest of the scan state. Logging
   * waits for the transaction to commit.
   */
  def afterScan(locked: ScannedDirectory, name: String, problem: Option[String]): Option[String] =
    if locked.isPaused then locked.statusReason
    else
      if locked.statusReason != problem then
        changed()
        if locked.statusReason.isEmpty != problem.isEmpty then flipped(locked.persistedId, problem)
        app.txManager.afterCommit(logChange(locked, name, problem))
      problem

  // The log escapes the problem, which may name a file as a name on disk spells it
  private def logChange(directory: ScannedDirectory, name: String, problem: Option[String]): Unit =
    val one = s"$named [${directory.persistedId}] \"$name\" at ${directory.path}"
    problem match
      case Some(reason) => logger.warn(s"$one is unavailable: ${Util.printable(reason, reason.length * 6)}")
      case None => logger.warn(s"$one is available again")

  def forget(id: String): Unit = notScanned.remove(id): Unit
