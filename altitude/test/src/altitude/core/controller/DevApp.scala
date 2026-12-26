package altitude.core.controller

import cask.router.Decorator

import altitude.core.App
import altitude.core.routes.web.SqlDebugController
import altitude.core.routes.web.StyleGuideController

/** `App` as it is in dev: its decorators and routes, plus those of the Dev menu's pages, which `App` registers only there */
object DevApp extends cask.Main:
  override def mainDecorators: Seq[Decorator[?, ?, ?, ?]] = App.mainDecorators

  override def allRoutes: Seq[cask.Routes] = App.allRoutes ++ Seq(new StyleGuideController, new SqlDebugController)
