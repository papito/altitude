package altitude.core.models

/** How many assets there are, and the bytes of their originals */
final case class Tally(assets: Long, bytes: Long):
  def +(other: Tally): Tally = Tally(assets + other.assets, bytes + other.bytes)

object StatsBreakdown:
  /** The assets that are alike in all that the breakdowns tell apart; `yearTaken` is None for those with no capture time */
  final case class Group(mediaType: String, mimeType: String, yearTaken: Option[Int], isExternal: Boolean, tally: Tally)

/** The Library's assets in Browse and Triage, counted by one trait at a time */
final case class StatsBreakdown(groups: List[StatsBreakdown.Group]):
  def byMediaType: List[(String, Tally)] = tallied(_.mediaType).sortBy(_._1)

  /** The most frequent first */
  def byMimeType: List[(String, Tally)] = tallied(_.mimeType).sortBy((mimeType, tally) => (-tally.assets, mimeType))

  /** The latest first, and None last */
  def byYearTaken: List[(Option[Int], Tally)] = tallied(_.yearTaken).sortBy(_._1)(using Ordering[Option[Int]].reverse)

  def byIsExternal: List[(Boolean, Tally)] = tallied(_.isExternal).sortBy(_._1)

  private def tallied[K](key: StatsBreakdown.Group => K): List[(K, Tally)] =
    groups.groupMapReduce(key)(_.tally)(_ + _).toList
