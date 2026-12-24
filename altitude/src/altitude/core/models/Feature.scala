package altitude.core.models

import scala.util.matching.Regex

/**
 * A part of the app that a Library can be without, turned on by the Library setting `setting`. `path` is the segment that the
 * Feature's own routes have after `/htmx/` or `/api/`: each is refused while the Feature is off (`decorators.requireLogin`), so a
 * new route of the Feature goes under it. `apiValue` names the Feature on the page.
 */
enum Feature(val apiValue: String, val label: String, val help: String, val path: String):
  case Albums
    extends Feature(
      "albums",
      "Albums",
      "Sets of photos that you put together. Turning this off hides the albums and keeps what is in them.",
      path = "album")
  case Locations
    extends Feature(
      "locations",
      "Locations",
      "Places that you pin on the map. Turning this off hides the Locations and keeps what is in them. The map then shows " +
        "only photos with a position of their own.",
      path = "location"
    )
  case People
    extends Feature(
      "people",
      "People",
      "Finds the faces in photos and videos and groups them by person. Turning this off looks for no faces, hides the people " +
        "and keeps them. Turned on again, it finds the faces that were missed.",
      path = "people"
    )

  val setting: String = s"feature.$apiValue.enabled"

object Feature:
  private val OWN_ROUTE: Regex = "/(?:htmx|api)/([^/]+)/r/.*".r

  /** The Feature that owns the route of a request's path, if any */
  def ofPath(path: String): Option[Feature] = path match
    case OWN_ROUTE(segment) => Feature.values.find(_.path == segment)
    case _ => None
