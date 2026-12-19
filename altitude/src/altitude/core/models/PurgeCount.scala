package altitude.core.models

import java.time.LocalDateTime

/** How many assets a purge of a whole search would take, which its confirmation states, and what holds the purge to them */
case class PurgeCount(count: Int, bound: PurgeBound)

/**
 * What holds a purge of a whole search to the assets counted for its confirmation (`LibraryService.purgeMatching`). `digest` is
 * of their IDs, as two sets of one size can differ, and stands in for the IDs themselves, which the dialog of 100,000 assets
 * would carry both ways (3.7 MB); `recycledUpTo` is when the latest recycle in the Trash had run, as its UTC wall clock, so the
 * purge can tell an asset recycled since from the ones counted and leave it.
 */
case class PurgeBound(digest: String, recycledUpTo: LocalDateTime)
