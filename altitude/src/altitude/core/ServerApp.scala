package altitude.core

import cask.router.EndpointMetadata
import cask.router.Result

import altitude.core.routes.CaskLog

/** What the server's cask apps have in common: how they answer an error and what they log of it */
abstract class ServerApp extends cask.Main:

  /** On in dev alone: in debug mode cask answers an error with its stack trace, which holds SQL and paths */
  override def debugMode: Boolean = Environment.isDev

  implicit override def log: cask.util.Logger = CaskLog

  /** Answers as cask does, without its report of the failure: `requestResponseLogger` logged it */
  override def handleEndpointError(
      routes: cask.Routes,
      metadata: EndpointMetadata[?],
      e: Result.Error,
      req: cask.Request): cask.Response.Raw =
    cask.main.Main.defaultHandleError(routes, metadata, e, debugMode, req)(using CaskLog.Silent)
