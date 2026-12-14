package altitude.core.models

import java.time.LocalDateTime

/**
 * The album and Location memberships of assets, by album or Location ID: what a recycle took the assets out of, so the Undo of a
 * Curation recycling can put them back
 */
case class Memberships(albums: Map[String, Set[String]] = Map.empty, locations: Map[String, Set[String]] = Map.empty):
  def isEmpty: Boolean = albums.isEmpty && locations.isEmpty

/**
 * What a recycle did: the assets it put in the trash, the memberships it took them out of, when it ran, as the UTC wall clock of
 * the `recycled_at` it stamped them with (none when it recycled nothing), and the `external` ones it left, as no External asset
 * is recycled
 */
case class RecycleResult(
    recycled: Set[String],
    memberships: Memberships,
    recycledAt: Option[LocalDateTime],
    external: Set[String] = Set.empty):

  /** The numbers alone, as a Batch op answers them */
  def counts: BatchCounts = BatchCounts(taken = recycled.size, external = external.size)

/**
 * What the Undo of a Curation outcome puts back, as the resolve or the recycling that made it answered: the frames it recycled,
 * each Pick that left its Sequence with that Sequence, the memberships the recycle removed, and when the recycle ran. It travels
 * to the client and back sealed (`UndoSigner`), so a reopen puts back exactly this, and only into frames still carrying that
 * recycle's stamp: a frame recycled again since, by anyone, is not this outcome's to undo.
 */
case class Restoration(
    assetIds: Set[String],
    sequenceOf: Map[String, String],
    memberships: Memberships,
    recycledAt: Option[LocalDateTime] = None)
