package altitude.core.models

import java.time.LocalDateTime

/**
 * What a recycle did: the assets it put in the trash, when it ran, as the UTC wall clock of the `recycled_at` it stamped them
 * with (none when it recycled nothing), and the `external` ones it left, as no External asset is recycled
 */
case class RecycleResult(recycled: Set[String], recycledAt: Option[LocalDateTime], external: Set[String]):

  def counts: BatchCounts = BatchCounts(taken = recycled.size, external = external.size)

  /** The recycle as its Undo needs it (`UndoService.remember`) */
  def change: LibraryChange.Recycle = LibraryChange.Recycle(recycled, recycledAt)

/**
 * What the Undo of a Curation outcome puts back, as the resolve or the recycling that made it answered: the frames it recycled,
 * each Pick that left its Sequence with that Sequence, and when the recycle ran. It travels to the client and back sealed
 * (`UndoSigner`), so a reopen puts back exactly this, and of the frames only those still carrying that recycle's stamp: a frame
 * recycled again since, by anyone, is not this outcome's to undo. Of a set that was stacked it has the `stacking`.
 */
case class Restoration(
    assetIds: Set[String],
    sequenceOf: Map[String, String],
    recycledAt: Option[LocalDateTime] = None,
    stacking: Option[Stacking] = None)

/** That Curation stacked a set under the primary, and which primary each asset whose own changed named `before`, if any */
case class Stacking(primaryId: String, before: Map[String, Option[String]])
