package altitude.core.models

import altitude.core.util.TriageSubset

/**
 * The assets in triage (none in the trash) and how many of them have each Triage to-do: a count for every `TriageSubset` in force
 * in the Library, the size of that subset
 */
case class TriageSummary(total: Int, counts: Map[TriageSubset, Int]):
  /** Each Triage to-do and its count, in the to-dos' order */
  def todos: List[(TriageSubset, Int)] = TriageSubset.values.toList.flatMap(subset => counts.get(subset).map(subset -> _))
