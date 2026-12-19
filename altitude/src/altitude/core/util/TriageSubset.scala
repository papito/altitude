package altitude.core.util

/**
 * A Triage subset as a search scope (`subset`): the assets with one Triage to-do. The cases are the four to-dos in their order,
 * which every list of them follows (the Triage summary's counts and sentences, a TODO row's badges), each with its name as shown
 * wherever it is (`label`, the subset's Results title, a badge's text) and its glyph (`glyph`, a badge's and the Results
 * title's). Only Triage offers a subset, but it narrows any view like a folder, Person, album or Location does.
 * `Const.search.subsets` in `static/js/constants.js` repeats the API values.
 *
 * The statements that read the to-dos of many assets at once (the Triage summary's counts, the TODO rows' badges) give each a
 * mask of them (`SearchQueries.todoMask`), with the subset's `bit` set for each it is in; [[TriageSubset.ofMask]] reads one back.
 */
enum TriageSubset(val apiValue: String, val label: String):
  /** In no folder or in the root folder, which counts as none */
  case NoFolder extends TriageSubset("noFolder", "No folder")

  /** No Location points at it; a GPS position of its own does not count */
  case NoLocation extends TriageSubset("noLocation", "No Location")

  /** With a Face of an Unknown person */
  case UnknownPeople extends TriageSubset("unknownPeople", "Unknown people")

  /** With no Date Taken: no capture time was found when its metadata was extracted */
  case NoDateTaken extends TriageSubset("noDateTaken", "No Date Taken")

  /** The subset's own bit in a mask of Triage to-dos, by its place in their order */
  def bit: Int = 1 << ordinal

  /**
   * The to-do's glyph, its Font Awesome classes to follow `fas` in a `class` attribute: plain on a TODO row's badge
   * (`includes/todo_row`), `slashed` on its Triage subset's Results title and empty state (`includes/search_results`), for what
   * the subset's assets lack. Font Awesome 5 Free has no slashed folder or marker, so `slashed` lays its slash glyph over the
   * plain one (`css/includes/results_title.css`); the other two glyphs show a lack already. Nor has it a person with a question
   * mark, so the incognito user stands for a person with no name.
   */
  def glyph(slashed: Boolean = false): String =
    val slash = if slashed then " slashed" else ""
    this match
      case NoFolder => "fa-folder" + slash
      case NoLocation => "fa-map-marker-alt" + slash
      case UnknownPeople => "fa-user-secret"
      case NoDateTaken => "fa-calendar-times"

object TriageSubset:
  def fromApiValue(value: String): Option[TriageSubset] = TriageSubset.values.find(_.apiValue == value)

  /** The Triage subsets whose bits the mask holds, in the to-dos' order */
  def ofMask(mask: Int): List[TriageSubset] = TriageSubset.values.toList.filter(subset => (mask & subset.bit) != 0)
