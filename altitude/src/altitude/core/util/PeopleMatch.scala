package altitude.core.util

enum PeopleMatch(val apiValue: String):
  case All extends PeopleMatch("all")
  case Any extends PeopleMatch("any")

object PeopleMatch:
  def fromApiValue(value: String): Option[PeopleMatch] = PeopleMatch.values.find(_.apiValue == value)
