package altitude.core.models

import java.time.LocalDateTime

/**
 * What a recycle did: the assets it put in the trash, when it ran, as the UTC wall clock of the `recycled_at` it stamped them
 * with (none when it recycled nothing), and the `external` ones it left, as no External asset is recycled
 */
case class RecycleResult(recycled: Set[String], recycledAt: Option[LocalDateTime], external: Set[String]):

  def counts: BatchCounts = BatchCounts(taken = recycled.size, external = external.size)

/**
 * What the Undo of a Curation outcome puts back, as the resolve or the recycling that made it answered: the frames it recycled,
 * each Pick that left its Sequence with that Sequence, and when the recycle ran. It travels to the client and back sealed
 * (`UndoSigner`), so a reopen puts back exactly this, and of the frames only those still carrying that recycle's stamp: a frame
 * recycled again since, by anyone, is not this outcome's to undo.
 */
case class Restoration(assetIds: Set[String], sequenceOf: Map[String, String], recycledAt: Option[LocalDateTime] = None)
