package altitude.core.service.scan

import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.dao.ScannedDirectoryDao
import altitude.core.models.ScannedDirectory
import altitude.core.models.User
import altitude.core.util.Util

/**
 * Whether the directories of one kind can be scanned, as each scan finds it: one that is held back is not walked, and why one is
 * unavailable is stored as its status reason. Either is logged when it changes and not at every scan. `named` is what the log
 * calls a directory of the kind, `owners` are the rules of its owner, and `changed` is called with what is stored of one changed,
 * in the transaction that changes it.
 */
class Availability(app: Altitude, dao: ScannedDirectoryDao[?], owners: OwnerRules, named: String, changed: () => Unit = () => ()):
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  // Why each directory was last not scanned, by its ID
  private val notScanned = ConcurrentHashMap[String, String]()

  /**
   * How the scan ends that read `directory` and its `owner` so, when it is not to walk it; none when it is. It is paused; or its
   * owner can no longer own it, which pauses it; or it is `lost` to its scans for the reason given. A scan that finds the owner
   * one no longer and yet pauses nothing is not started: the owner may own it again, or it is another's or paused by now.
   */
  def heldBack(directory: ScannedDirectory, name: String, owner: User, lost: Option[String] = None): Option[ScanResult] =
    val id = directory.persistedId

    def blocked(reason: String): Option[ScanResult] =
      if notScanned.put(id, reason) != reason then logger.info(s"$named [$id] \"$name\" is not scanned: $reason")
      Some(ScanResult.Blocked(reason))

    if directory.isPaused then blocked(directory.statusReason.getOrElse(Const.ScannedDirectory.PAUSED))
    else if !OwnerRules.mayOwn(owner) then
      owners.pauseFor(id, owner.persistedId) match
        case Some(reason) =>
          changed()
          blocked(reason)
        case None =>
          logger.info(s"$named [$id] \"$name\" changed since its scan read it, which is not started: the next one reads it again")
          Some(ScanResult.NotStarted)
    else
      lost.map(blocked).getOrElse {
        if notScanned.remove(id) != null then logger.info(s"$named [$id] \"$name\" is scanned again")
        None
      }

  /**
   * Stores and logs a change in the directory's availability: `problem` is why it is unavailable, or none. Only a problem other
   * than the one the scan read is written, so a scan that finds it as before writes nothing; then the row decides, not that
   * earlier read: a paused directory keeps its pause's reason, and one that an edit has moved since is not marked for what was
   * found at its old path. The log escapes the problem, which may name a file as a name on disk spells it (`Util.printable`).
   */
  def store(directory: ScannedDirectory, name: String, problem: Option[String]): Unit =
    val isChanged = directory.statusReason != problem && app.txManager.withTransaction {
      val updated = dao.setStatusReason(directory.persistedId, directory.path, problem) > 0
      if updated then changed()
      updated
    }
    if isChanged then logChange(directory, name, problem)

  /**
   * The status reason that a scan which walked the directory leaves it with, for the scan to write with the rest of its row
   * (`ScannedDirectoryDao.scanned`): `locked` is the row as the scan has locked it, so it decides as [[store]] does. A paused
   * directory keeps its pause's reason; any other is available, or has `problem`. A change is logged once it is committed.
   */
  def afterScan(locked: ScannedDirectory, name: String, problem: Option[String]): Option[String] =
    if locked.isPaused then locked.statusReason
    else
      if locked.statusReason != problem then
        changed()
        app.txManager.afterCommit(logChange(locked, name, problem))
      problem

  // The log escapes the problem, which may name a file as a name on disk spells it
  private def logChange(directory: ScannedDirectory, name: String, problem: Option[String]): Unit =
    val one = s"$named [${directory.persistedId}] \"$name\" at ${directory.path}"
    problem match
      case Some(reason) => logger.warn(s"$one is unavailable: ${Util.printable(reason, reason.length * 6)}")
      case None => logger.warn(s"$one is available again")

  /** Forgets what was logged of one that is removed */
  def forget(id: String): Unit = notScanned.remove(id): Unit
