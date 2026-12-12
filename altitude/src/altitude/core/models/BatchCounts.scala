package altitude.core.models

/**
 * What a Batch op did to a whole search: how many assets it took, and how many it left in the Trash as `duplicates`
 * ([[RestoreResult]]), which only a move and a restore, the ops that take assets out of the Trash, can leave
 */
case class BatchCounts(taken: Int, duplicates: Int = 0)
