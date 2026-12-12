package altitude.core.models

/**
 * What a move into a folder did: the `destination` as it was before the move, so a Triaged folder the move took into Browse is
 * still marked as one, every asset it `moved`, and what became of the recycled ones, which a move restores
 */
case class MoveResult(destination: Folder, moved: Set[String], fromTrash: RestoreResult):

  /** The numbers alone, as a Batch op answers them */
  def counts: BatchCounts = BatchCounts(taken = moved.size, duplicates = fromTrash.duplicates.size)
