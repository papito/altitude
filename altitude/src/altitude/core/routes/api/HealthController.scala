package altitude.core.routes.api

import ujson.Obj

class HealthController(status: () => String = () => "ok") extends cask.Routes:
  private val prefix = "api"

  // Always 200: an orchestrator may restart an unhealthy container, which could be in the middle of a Migration
  @cask.get(s"/$prefix/health")
  def health(): Obj =
    Obj("status" -> status())

  initialize()
