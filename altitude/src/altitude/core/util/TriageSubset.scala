package altitude.core.util

import altitude.core.models.Feature

enum TriageSubset(val apiValue: String, val label: String, val feature: Option[Feature] = None):
  case NoFolder extends TriageSubset("noFolder", "No folder", Some(Feature.Folders))

  case NoLocation extends TriageSubset("noLocation", "No Location", Some(Feature.Locations))

  case UnknownPeople extends TriageSubset("unknownPeople", "Unknown people", Some(Feature.People))

  case NoDateTaken extends TriageSubset("noDateTaken", "No Date Taken")

  def bit: Int = 1 << ordinal

  def glyph(slashed: Boolean = false): String =
    // Font Awesome 5 Free has no slashed folder or marker, so CSS draws the slash
    val slash = if slashed then " slashed" else ""
    this match
      case NoFolder => "fa-folder" + slash
      case NoLocation => "fa-map-marker-alt" + slash
      case UnknownPeople => "fa-user-secret"
      case NoDateTaken => "fa-calendar-times"

object TriageSubset:
  def fromApiValue(value: String): Option[TriageSubset] = TriageSubset.values.find(_.apiValue == value)

  def ofMask(mask: Int): List[TriageSubset] = TriageSubset.values.toList.filter(subset => (mask & subset.bit) != 0)
