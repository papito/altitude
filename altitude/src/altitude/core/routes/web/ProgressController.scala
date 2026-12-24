package altitude.core.routes.web

import altitude.core.App
import altitude.core.Urls
import altitude.core.actors.ProgressWsActor
import altitude.core.models.AccountType
import altitude.core.models.Progress
import altitude.core.routes.BaseController

class ProgressController(using caskLogger: cask.Logger, context: castor.Context) extends BaseController:

  /**
   * The progress feed of the path's Library, for every account but a Guest. What a socket shows is fixed when it opens, so the
   * account's sockets close when its versions change (`ProgressWsActor.CloseAllFor`).
   */
  @cask.websocket(Urls.Progress.feed.path)
  def feed(repoId: String)(using request: cask.Request): cask.WebsocketResult =
    feedSocket("a progress", repoId)(
      opened = socket =>
        val library = App.altitude.service.repository.getById(socket.repositoryId)
        App.altitude.actorSystem ! ProgressWsActor.AddClient(
          socket.repositoryId,
          socket.account.persistedId,
          socket.client,
          Progress.Viewer(socket.permissions, isAdmin = socket.account.accountType == AccountType.Admin),
          App.altitude.service.fileStores.stateOf(library)
        )
      ,
      closed = socket =>
        App.altitude.actorSystem ! ProgressWsActor.RemoveClient(socket.repositoryId, socket.account.persistedId, socket.client)
    )

  initialize()
