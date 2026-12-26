package altitude.core.models

import java.time.LocalDateTime

case class RecycleResult(recycled: Set[String], recycledAt: Option[LocalDateTime], external: Set[String]):

  def counts: BatchCounts = BatchCounts(taken = recycled.size, external = external.size)

  def change: LibraryChange.Recycle = LibraryChange.Recycle(recycled, recycledAt)

case class Restoration(
    assetIds: Set[String],
    sequenceOf: Map[String, String],
    recycledAt: Option[LocalDateTime] = None,
    stacking: Option[Stacking] = None)

case class Stacking(primaryId: String, before: Map[String, Option[String]])
