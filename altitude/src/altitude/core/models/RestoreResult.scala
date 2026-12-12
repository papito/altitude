package altitude.core.models

/** `duplicates` stay in the trash because an asset with the same content is live again */
case class RestoreResult(restored: Set[String], duplicates: Set[String]):

  /** The numbers alone, as a Batch op answers them */
  def counts: BatchCounts = BatchCounts(taken = restored.size, duplicates = duplicates.size)
