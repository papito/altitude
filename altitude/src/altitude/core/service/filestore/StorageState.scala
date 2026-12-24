package altitude.core.service.filestore

import scala.concurrent.duration.Deadline

import altitude.core.ObjectStoreException.Reason

/** Whether a Library's files can be used. Those of one on This server always can. */
enum StorageState:
  /** Nothing has told yet. Reads and writes wait for the check. */
  case NotChecked

  case Reachable

  /** Reads and writes fail at once. `since` stays while only the reason changes. */
  case Unreachable(why: Reason, since: Deadline)
