package altitude.core.models

/**
 * What a move into a folder did: the `destination` as it was before the move, so a Triaged folder the move took into Browse is
 * still marked as one, every asset it `moved`, what became of the recycled ones, which a move restores, the `external` ones it
 * left, as no External asset is moved, and the `change` as its Undo needs it (`UndoService.remember`)
 */
case class MoveResult(
    destination: Folder,
    moved: Set[String],
    fromTrash: RestoreResult,
    external: Set[String],
    change: LibraryChange.Move):

  def counts: BatchCounts =
    BatchCounts(taken = moved.size, duplicates = fromTrash.duplicates.size, external = external.size)
