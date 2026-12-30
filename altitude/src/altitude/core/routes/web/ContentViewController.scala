package altitude.core.routes.web

import cask.Request
import cask.model.Response
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.App
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.Validators
import altitude.core.models.Asset
import altitude.core.models.AssetImage
import altitude.core.models.Feature
import altitude.core.models.OriginalFile
import altitude.core.routes.RangeStreaming
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.maySeeOlderVersions
import altitude.core.routes.decorators.requireLoginOrSignature
import altitude.core.routes.decorators.visibleOnly
import altitude.core.service.AssetEditService
import altitude.core.service.filestore.OpenOriginal

class ContentViewController extends cask.Routes:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  @requireLoginOrSignature()
  @cask.get(Urls.Content.item.path)
  def getContent(
      repoId: String,
      dataType: String,
      itemId: String,
      v: Option[String] = None,
      c: Option[String] = None,
      // Cask answers a request that has an undeclared query parameter with a 400, so a signed URL needs both of these
      exp: Option[String] = None,
      sig: Option[String] = None)(using request: Request): Response.Raw =
    if !Validators.isUuid(itemId) then
      logger.debug(s"Content [$dataType] requested with an item ID that is not a UUID: [$itemId]")
      return plainText(C.Msg.Err.VALUE_NOT_A_UUID, 400)

    val revision = v.map(text => Option.when(text.matches("[0-9]{1,9}"))(text.toInt))
    if revision.contains(None) then
      logger.debug(s"Content [$dataType] [$itemId] requested with a revision that is no whole number: [${v.get}]")
      return plainText(C.Msg.Err.REVISION_NOT_A_NUMBER, 400)

    try content(dataType, itemId, revision.flatten, c)
    catch
      case ex: NotFoundException =>
        logger.debug(s"Content [$dataType] [$itemId] not found: ${ex.getMessage}")
        notFound
      case ex: ObjectStoreException =>
        logger.debug(s"Content [$dataType] [$itemId] cannot be reached: ${ex.getMessage}")
        plainText(C.Msg.Err.FILES_UNREACHABLE, 503)

  private def content(dataType: String, itemId: String, revision: Option[Int], fileKey: Option[String])(using
      request: Request): Response.Raw =
    dataType match {
      case C.DataStore.PREVIEW =>
        revision match
          case None => keyedImage(itemId, fileKey, AssetImage.Preview(_))
          case Some(rev) => editedImage(C.DataStore.PREVIEW, itemId, rev)

      case C.DataStore.DISPLAY =>
        revision match
          case None => plainText(C.Msg.Err.REVISION_REQUIRED, 400)
          case Some(rev) => editedImage(C.DataStore.DISPLAY, itemId, rev)

      case C.DataStore.CAMERA => keyedImage(itemId, fileKey, AssetImage.Camera(_))

      case C.DataStore.FILE =>
        val asset = visibleOnly(App.altitude.service.asset.getById(itemId))
        if asset.isExternal then externalOriginal(asset, App.altitude.service.asset.openOriginal(asset))
        else
          val file = storedFile(asset, fileKey)
          val original = App.altitude.service.fileStore.openOriginal(file)
          withContentHeaders(RangeStreaming.respond(original, file.assetType.mime, asset.fileNameOf(file), header("Range")))

      case C.DataStore.FACE if featuresOff(List(Feature.People)).isDefined =>
        plainText(C.Msg.Err.FEATURE_OFF.format(Feature.People.label), 409)

      case C.DataStore.FACE =>
        App.altitude.service.person.getFaceById(itemId): Unit
        val faceData = App.altitude.service.fileStore.getDisplayFaceById(itemId)
        image(faceData.data, faceData.mimeType)

      case _ =>
        logger.debug(s"Content of an unknown data type [$dataType] requested: [$itemId]")
        notFound
    }

  private def header(name: String)(using request: Request): Option[String] =
    Option(request.exchange.getRequestHeaders.getFirst(name))

  private def externalOriginal(asset: Asset, original: OpenOriginal)(using request: Request): Response.Raw =
    def respond: Response.Raw =
      val tag = App.altitude.service.externalFolder.contentOf(asset.persistedId).map(checksum => s"\"$checksum\"")
      val isHeld = tag.exists(current => header("If-None-Match").exists(isAmong(current, _)))
      val response: Response.Raw =
        if isHeld then
          original.close()
          cask.Response("", 304, Seq(RangeStreaming.ACCEPT_RANGES))
        else
          val range = header("Range").filter(_ => header("If-Range").forall(asked => tag.contains(asked.trim)))
          RangeStreaming.respond(original, asset.assetType.mime, asset.fileName, range)
      withContentHeaders(response, cacheControl = "private, no-cache", tag.map("ETag" -> _).toList)
    try respond
    catch
      case NonFatal(failure) =>
        original.close()
        throw failure

  private def isAmong(tag: String, asked: String): Boolean =
    asked.split(",").map(_.trim.stripPrefix("W/")).exists(one => one == tag || one == "*")

  private def storedFile(asset: Asset, askedKey: Option[String]): OriginalFile =
    val fileKey = askedKey.getOrElse("")
    if fileKey != asset.fileKey && !maySeeOlderVersions then
      throw NotFoundException(s"Asset [${asset.persistedId}] is shown in its latest version alone")
    App.altitude.service.asset.fileOf(asset, fileKey)

  private def keyedImage(itemId: String, askedKey: Option[String], imageOf: String => AssetImage): Response.Raw =
    val asset = visibleOnly(App.altitude.service.asset.getById(itemId))
    if asset.isExternal then
      val (current, key) = App.altitude.service.asset.getKeyedImage(itemId, imageOf)
      if askedKey.forall(_ == key) then image(current.data, current.mimeType)
      else
        withContentHeaders(
          cask.Response(current.data, headers = Seq("Content-Type" -> current.mimeType)),
          cacheControl = "no-store")
    else
      val stored = App.altitude.service.fileStore.getImage(itemId, imageOf(storedFile(asset, askedKey).fileKey))
      image(stored.data, stored.mimeType)

  private def editedImage(kind: String, itemId: String, rev: Int)(using request: Request): Response.Raw =
    if RequestContext.isGuest then visibleOnly(App.altitude.service.asset.getById(itemId)): Unit
    App.altitude.service.assetEdit.editedImage(itemId, rev, kind) match
      case AssetEditService.EditedImage.Current(edited) => image(edited.data, edited.mimeType)
      case AssetEditService.EditedImage.Moved(current) =>
        val signature = for {
          name <- List("exp", "sig")
          value <- request.queryParams.get(name).flatMap(_.headOption)
        } yield name -> value
        cask.Response(
          "",
          302,
          Seq(
            "Location" -> Urls.withQuery(Urls.Content.item(kind, itemId), (("v" -> current.toString) :: signature)*),
            "Cache-Control" -> "no-store"))

  private def plainText(message: String, status: Int): Response.Raw =
    // HTTP lets a cache keep a 404 that has no `Cache-Control`, which would hide an item that is there later
    cask.Response(message, status, Seq("Content-Type" -> "text/plain", "Cache-Control" -> "no-store"))

  private def notFound: Response.Raw = plainText("Not found", 404)

  private def image(data: Array[Byte], mimeType: String): Response.Raw =
    withContentHeaders(cask.Response(data, headers = Seq("Content-Type" -> mimeType)))

  private def withContentHeaders(
      response: Response.Raw,
      cacheControl: String = "private, max-age=31536000, immutable",
      more: Seq[(String, String)] = Nil): Response.Raw =
    response.copy(headers = response.headers ++ more ++ Seq(
      "Cache-Control" -> cacheControl,
      // Without these two, a browser could run an uploaded file as a page of this origin, with the user's session
      "X-Content-Type-Options" -> "nosniff",
      "Content-Security-Policy" -> "sandbox"
    ))

  initialize()
