package altitude.core.models

case class ListedPerson(person: Person, visibleCount: Int)

enum CountedAssets:
  case Sorted, Triaged, All

object CountedAssets:
  def inBrowse(showTriaged: Boolean): CountedAssets = if showTriaged then All else Sorted

case class ListedPeople(people: List[ListedPerson], leftOffByTriage: Boolean)
