package altitude.core.service.filestore

import scala.concurrent.duration.Deadline

import altitude.core.ObjectStoreException.Reason

/** Whether a Library's files can be used. Those of one on This server always can. `apiValue` names it in the progress feed. */
enum StorageState(val apiValue: String):
  /** Nothing has told yet. Reads and writes wait for the check. */
  case NotChecked extends StorageState("not_checked")

  case Reachable extends StorageState("reachable")

  /** Reads and writes fail at once. `since` stays while only the reason changes. */
  case Unreachable(why: Reason, since: Deadline) extends StorageState("unreachable")

  def whyUnreachable: Option[Reason] = this match
    case Unreachable(why, _) => Some(why)
    case _ => None
