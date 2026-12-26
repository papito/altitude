package altitude.core.models

case class MoveResult(
    destination: Folder,
    moved: Set[String],
    fromTrash: RestoreResult,
    external: Set[String],
    change: LibraryChange.Move):

  def counts: BatchCounts =
    BatchCounts(taken = moved.size, duplicates = fromTrash.duplicates.size, external = external.size)
