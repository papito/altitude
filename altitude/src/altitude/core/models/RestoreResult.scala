package altitude.core.models

case class RestoreResult(restored: Set[String], duplicates: Set[String]):

  def counts: BatchCounts = BatchCounts(taken = restored.size, duplicates = duplicates.size)
