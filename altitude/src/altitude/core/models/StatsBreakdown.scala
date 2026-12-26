package altitude.core.models

final case class Tally(assets: Long, bytes: Long):
  def +(other: Tally): Tally = Tally(assets + other.assets, bytes + other.bytes)

object StatsBreakdown:
  final case class Group(mediaType: String, mimeType: String, yearTaken: Option[Int], isExternal: Boolean, tally: Tally)

final case class StatsBreakdown(groups: List[StatsBreakdown.Group]):
  def byMediaType: List[(String, Tally)] = tallied(_.mediaType).sortBy(_._1)

  def byMimeType: List[(String, Tally)] = tallied(_.mimeType).sortBy((mimeType, tally) => (-tally.assets, mimeType))

  def byYearTaken: List[(Option[Int], Tally)] = tallied(_.yearTaken).sortBy(_._1)(using Ordering[Option[Int]].reverse)

  def byIsExternal: List[(Boolean, Tally)] = tallied(_.isExternal).sortBy(_._1)

  private def tallied[K](key: StatsBreakdown.Group => K): List[(K, Tally)] =
    groups.groupMapReduce(key)(_.tally)(_ + _).toList
