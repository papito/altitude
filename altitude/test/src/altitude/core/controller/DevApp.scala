package altitude.core.controller

import cask.router.Decorator
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.App
import altitude.core.routes.web.StyleGuideController

/** `App` as it is in dev: its decorators and routes, plus the style guide's, which `App` registers only there */
object DevApp extends cask.Main:
  given logger: Logger = LoggerFactory.getLogger(getClass)

  override def mainDecorators: Seq[Decorator[?, ?, ?, ?]] = App.mainDecorators

  override def allRoutes: Seq[cask.Routes] = App.allRoutes :+ new StyleGuideController
