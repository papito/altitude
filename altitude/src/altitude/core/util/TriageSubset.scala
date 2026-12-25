package altitude.core.util

import altitude.core.models.Feature

/**
 * Keep the API values in sync with `Const.search.subsets` in `static/js/constants.js`. Declaration order determines the display
 * order and the mask bits consumed by [[TriageSubset.ofMask]]. `feature` is the one without which nobody can do the to-do, so a
 * Library that has it off has no such to-do.
 */
enum TriageSubset(val apiValue: String, val label: String, val feature: Option[Feature] = None):
  /** In no folder or in the root folder, which counts as none */
  case NoFolder extends TriageSubset("noFolder", "No folder", Some(Feature.Folders))

  /** No Location points at it; a GPS position of its own does not count */
  case NoLocation extends TriageSubset("noLocation", "No Location", Some(Feature.Locations))

  /** With a Face of an Unknown person */
  case UnknownPeople extends TriageSubset("unknownPeople", "Unknown people", Some(Feature.People))

  /** With no Date Taken: no capture time was found when its metadata was extracted */
  case NoDateTaken extends TriageSubset("noDateTaken", "No Date Taken")

  /** The subset's own bit in a mask of Triage to-dos, by its place in their order */
  def bit: Int = 1 << ordinal

  /**
   * Font Awesome 5 Free lacks slashed folder and marker glyphs, so the Results title overlays the slash from
   * `css/includes/results_title.css`. The incognito glyph represents an unnamed Person.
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
