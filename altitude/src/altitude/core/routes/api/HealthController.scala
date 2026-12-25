package altitude.core.routes.api

import ujson.Obj

/** Answers 200 whatever the `status`: a container that is unhealthy during a Migration may be restarted in the middle of it. */
class HealthController(status: () => String = () => "ok") extends cask.Routes:
  private val prefix = "api"

  @cask.get(s"/$prefix/health")
  def health(): Obj =
    Obj("status" -> status())

  initialize()
