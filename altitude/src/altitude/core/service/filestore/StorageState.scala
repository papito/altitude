package altitude.core.service.filestore

import scala.concurrent.duration.Deadline

import altitude.core.ObjectStoreException.Reason

enum StorageState(val apiValue: String):
  case NotChecked extends StorageState("not_checked")

  case Reachable extends StorageState("reachable")

  case Unreachable(why: Reason, since: Deadline) extends StorageState("unreachable")

  def whyUnreachable: Option[Reason] = this match
    case Unreachable(why, _) => Some(why)
    case _ => None
