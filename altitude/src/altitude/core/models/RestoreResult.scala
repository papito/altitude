package altitude.core.models

/**
 * `duplicates` stay in the trash because an asset with the same content is live again. `editedTaken` are the edited assets that
 * left the trash with their restored Kept originals unasked, counted in neither.
 */
case class RestoreResult(restored: Set[String], duplicates: Set[String], editedTaken: Set[String] = Set.empty):

  def counts: BatchCounts = BatchCounts(taken = restored.size, duplicates = duplicates.size)
