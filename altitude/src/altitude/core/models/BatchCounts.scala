package altitude.core.models

/**
 * What a Batch op that can take assets out of the Trash, a move or a restore, did to a whole search: how many assets it took, and
 * how many it left in the Trash as `duplicates` ([[RestoreResult]])
 */
case class BatchCounts(taken: Int, duplicates: Int)
