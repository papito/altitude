package altitude.core

import cask.router.EndpointMetadata
import cask.router.Result

import altitude.core.routes.CaskLog

abstract class ServerApp extends cask.Main:

  // cask's debug mode, on by default, answers an error with its stack trace, which holds SQL and paths.
  override def debugMode: Boolean = Environment.isDev

  implicit override def log: cask.util.Logger = CaskLog

  override def handleEndpointError(
      routes: cask.Routes,
      metadata: EndpointMetadata[?],
      e: Result.Error,
      req: cask.Request): cask.Response.Raw =
    cask.main.Main.defaultHandleError(routes, metadata, e, debugMode, req)(using CaskLog.Silent)
