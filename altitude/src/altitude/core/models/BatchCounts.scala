package altitude.core.models

case class BatchCounts(taken: Int, duplicates: Int = 0, external: Int = 0, hidden: Int = 0)
