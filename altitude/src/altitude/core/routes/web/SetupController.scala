package altitude.core.routes.web

import cask.model.Response

import altitude.core.Urls

class SetupController extends cask.Routes:
  @cask.get(Urls.Page.setup.path)
  def setup(): cask.Response[String] =
    val payload = "<!doctype html>" + html.setup()
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  initialize()
