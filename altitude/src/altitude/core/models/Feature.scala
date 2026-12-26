package altitude.core.models

import scala.util.matching.Regex

enum Feature(val apiValue: String, val label: String, val about: String, whenOff: String, val paths: Set[String]):
  case Triage
    extends Feature(
      "triage",
      "Triage",
      about = "Holds new photos until you sort them, and lets you pick the best of a burst.",
      whenOff = "Turning this off sorts everything in Triage, and new photos go straight into the Library.",
      paths = Set("triage", "curation")
    )
  case Folders
    extends Feature(
      "folders",
      "Folders",
      about = "A tree of folders for your photos, including External folders.",
      whenOff =
        "Turning this off hides the folders and keeps what is in them. Watch folders and External folders still import new " +
          "photos, but you cannot manage External folders until this is on again.",
      paths = Set("folder", "external-folders")
    )
  case Albums
    extends Feature(
      "albums",
      "Albums",
      about = "Sets of photos that you put together.",
      whenOff = "Turning this off hides the albums and keeps what is in them.",
      paths = Set("album")
    )
  case Locations
    extends Feature(
      "locations",
      "Locations",
      about = "Places that you pin on the map.",
      whenOff =
        "Turning this off hides the Locations and keeps what is in them. The map then shows only photos with a position " +
          "of their own.",
      paths = Set("location")
    )
  case People
    extends Feature(
      "people",
      "People",
      about = "Finds the faces in photos and videos and groups them by person.",
      whenOff =
        "Turning this off looks for no faces, hides the people and keeps them. Turned on again, it finds the faces that " +
          "were missed.",
      paths = Set("people")
    )

  val help: String = s"$about $whenOff"

  val setting: String = s"feature.$apiValue.enabled"

object Feature:
  // Cask ignores empty path segments, so "//htmx//album/r/" would get past a pattern of single slashes
  private val OWN_ROUTE: Regex = "/+(?:htmx|api)/+([^/]+)/+r/.*".r

  def ofPath(path: String): Option[Feature] = path match
    case OWN_ROUTE(segment) => Feature.values.find(_.paths(segment))
    case _ => None
