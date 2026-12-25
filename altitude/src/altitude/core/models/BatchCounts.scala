package altitude.core.models

/**
 * What a Batch op did: how many assets it took, how many it left in the Trash as `duplicates` ([[RestoreResult]]), which only a
 * move and a restore, the ops that take assets out of the Trash, can leave, and how many External assets it left where they are,
 * which only a move and a recycle do. Of an op not run yet, how many of those it would take are `hidden` in the Stacks of the
 * others, which its dialog says apart.
 */
case class BatchCounts(taken: Int, duplicates: Int = 0, external: Int = 0, hidden: Int = 0)
