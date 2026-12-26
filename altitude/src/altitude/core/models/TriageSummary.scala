package altitude.core.models

import altitude.core.util.TriageSubset

case class TriageSummary(total: Int, counts: Map[TriageSubset, Int]):
  def todos: List[(TriageSubset, Int)] = TriageSubset.values.toList.flatMap(subset => counts.get(subset).map(subset -> _))
