package altitude.core.models

import altitude.core.util.TriageSubset

/**
 * The assets in triage (none in the trash) and how many of them have each Triage to-do: a count for every `TriageSubset`, the
 * size of that subset
 */
case class TriageSummary(total: Int, counts: Map[TriageSubset, Int]):
  require(counts.keySet == TriageSubset.values.toSet, s"A Triage summary counts every Triage to-do, not ${counts.keySet}")

  /** Each Triage to-do and its count, in the to-dos' order */
  def todos: List[(TriageSubset, Int)] = TriageSubset.values.toList.map(subset => subset -> counts(subset))
