package altitude.core.models

/**
 * A Person on the People tab with the count it shows: what clicking that Person finds. It differs from `Person.numOfFaces`, the
 * count over every asset outside the trash.
 */
case class ListedPerson(person: Person, visibleCount: Int)

/**
 * The assets out of the trash that a count covers, of a listed Person or of a folder, and that the advanced search panel's
 * options are offered by: sorted ones (triaged items hidden), triaged ones (the Triage view), or both
 */
enum CountedAssets:
  case Sorted, Triaged, All

object CountedAssets:
  /** Browse's: the sorted assets, and the triaged ones too only while they are shown */
  def inBrowse(showTriaged: Boolean): CountedAssets = if showTriaged then All else Sorted

/**
 * A pane of the People tab. `leftOffByTriage` is whether the list came out empty because everyone in the buckets has only triaged
 * assets while those are hidden.
 */
case class ListedPeople(people: List[ListedPerson], leftOffByTriage: Boolean)
