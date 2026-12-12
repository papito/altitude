package altitude.core.models

/** What a move into a folder did: every asset it `moved`, and what became of the recycled ones, which a move restores */
case class MoveResult(moved: Set[String], fromTrash: RestoreResult)
