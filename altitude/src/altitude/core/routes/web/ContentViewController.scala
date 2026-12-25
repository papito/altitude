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
import altitude.core.models.Feature
import altitude.core.routes.RangeStreaming
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.requireLoginOrSignature
import altitude.core.routes.decorators.visibleOnly
import altitude.core.service.AssetEditService
import altitude.core.service.filestore.OpenOriginal

class ContentViewController extends cask.Routes:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  /**
   * A preview, an edited asset's Display image, a face or an original. The file store builds paths from the item ID, so a
   * non-UUID is a 400. A Guest is answered a triaged or recycled asset's images as an unknown one; a Face's crop is served, since
   * it may be the cover of a Person the Guest sees. Nobody is answered what is stored of an asset marked for purging, its Faces'
   * crops included, but as of an unknown one: a Recoverable asset, or one whose files cannot be deleted yet.
   *
   * What the account may see and the Object store does not give is a 503, never a 404, which would say that it is gone.
   *
   * `v` is the revision of an edited asset's edited images, their URLs' cache key: a Preview with `v` is the edited one, and a
   * Display image needs `v`. An earlier revision, held only by a page built before the last render, is redirected to the current
   * one, so the browser never keeps new bytes under an old revision.
   *
   * `c` is the key of an External asset's content, which its original's and its unedited Preview's URLs carry
   * (`Asset.contentKey`), as the file may be rewritten under the one ID. Whatever it is, the item as it is now is served: a page
   * built before the rewrite shows what there is. Only a Preview of that very content is kept by the browser
   * ([[uneditedPreview]]).
   *
   * `exp` and `sig` are declared only because cask answers an undeclared query parameter with a 400.
   */
  @requireLoginOrSignature()
  @cask.get(Urls.Content.item.path)
  def getContent(
      repoId: String,
      dataType: String,
      itemId: String,
      v: Option[String] = None,
      c: Option[String] = None,
      exp: Option[String] = None,
      sig: Option[String] = None)(using request: Request): Response.Raw =
    if !Validators.isUuid(itemId) then
      logger.debug(s"Content [$dataType] requested with an item ID that is not a UUID: [$itemId]")
      return plainText(C.Msg.Err.VALUE_NOT_A_UUID, 400)

    // Digits alone, at most 9 of them, so it is an Int
    val revision = v.map(text => Option.when(text.matches("[0-9]{1,9}"))(text.toInt))
    if revision.contains(None) then
      logger.debug(s"Content [$dataType] [$itemId] requested with a revision that is no whole number: [${v.get}]")
      return plainText(C.Msg.Err.REVISION_NOT_A_NUMBER, 400)

    try content(dataType, itemId, revision.flatten, c)
    catch
      case ex: NotFoundException =>
        logger.debug(s"Content [$dataType] [$itemId] not found: ${ex.getMessage}")
        notFound
      // A page asks for dozens of images, and the outage itself is logged as it begins
      case ex: ObjectStoreException =>
        logger.debug(s"Content [$dataType] [$itemId] cannot be reached: ${ex.getMessage}")
        plainText(C.Msg.Err.FILES_UNREACHABLE, 503)

  private def content(dataType: String, itemId: String, revision: Option[Int], contentKey: Option[String])(using
      request: Request): Response.Raw =
    dataType match {
      case C.DataStore.PREVIEW =>
        if RequestContext.isGuest then visibleOnly(App.altitude.service.asset.getById(itemId)): Unit
        revision match
          case None => uneditedPreview(itemId, contentKey)
          case Some(rev) => editedImage(C.DataStore.PREVIEW, itemId, rev)

      case C.DataStore.DISPLAY =>
        revision match
          case None => plainText(C.Msg.Err.REVISION_REQUIRED, 400)
          case Some(rev) =>
            if RequestContext.isGuest then visibleOnly(App.altitude.service.asset.getById(itemId)): Unit
            editedImage(C.DataStore.DISPLAY, itemId, rev)

      case C.DataStore.FILE =>
        val asset = visibleOnly(App.altitude.service.asset.getById(itemId))
        val original = App.altitude.service.asset.openOriginal(asset)
        if asset.isExternal then externalOriginal(asset, original)
        else withContentHeaders(RangeStreaming.respond(original, asset.assetType.mime, asset.fileName, header("Range")))

      case C.DataStore.FACE if featuresOff(List(Feature.People)).isDefined =>
        plainText(C.Msg.Err.FEATURE_OFF.format(Feature.People.label), 409)

      case C.DataStore.FACE =>
        // Its images may outlast it, where they could not be deleted
        App.altitude.service.person.getFaceById(itemId): Unit
        val faceData = App.altitude.service.fileStore.getDisplayFaceById(itemId)
        image(faceData.data, faceData.mimeType)

      case _ =>
        logger.debug(s"Content of an unknown data type [$dataType] requested: [$itemId]")
        notFound
    }

  private def header(name: String)(using request: Request): Option[String] =
    Option(request.exchange.getRequestHeaders.getFirst(name))

  /**
   * An External asset's original, whose file may be rewritten at any time: the browser keeps it, but asks each time whether it is
   * still that. Its `ETag` is the checksum of what the file has, as the scans have read it; a file that was touched or rewritten
   * since the last one has none, and is sent whole to whoever asks. The checksum is asked for once the original is open, so it is
   * of what is sent.
   *
   * A browser that has this content is answered a 304 (`If-None-Match`). One that asks for a range to go on from what it has gets
   * the whole file where that is of another content (`If-Range`), or it would join the parts of two.
   */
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

  // By a comma-separated list of tags, or `*` for any. A tag marked weak is as good: the client has the same bytes
  private def isAmong(tag: String, asked: String): Boolean =
    asked.split(",").map(_.trim.stripPrefix("W/")).exists(one => one == tag || one == "*")

  /**
   * The unedited Preview as it is now, which for an External asset is asked for by the key of a content. The browser keeps it for
   * good if it is that content's. A key of an earlier content is answered with it too, and that is not kept: nothing may be
   * cached under a key whose content it is not.
   */
  private def uneditedPreview(itemId: String, askedKey: Option[String]): Response.Raw =
    App.altitude.service.asset.requireNotMarkedForPurging(itemId)
    val (preview, key) = App.altitude.service.asset.getKeyedPreview(itemId)
    // Asked for with no key it is kept for good, as one that never changes: whatever builds the URL of an External asset's gives
    // its key (`Urls.Content.preview`)
    if askedKey.forall(key.contains) then image(preview.data, preview.mimeType)
    else
      withContentHeaders(
        cask.Response(preview.data, headers = Seq("Content-Type" -> preview.mimeType)),
        cacheControl = "no-store")

  /**
   * An earlier revision is a `no-store` 302 to the current one, since that moves on with the next render. A signed request's
   * `exp` and `sig` go with it: they sign the path alone.
   */
  private def editedImage(kind: String, itemId: String, rev: Int)(using request: Request): Response.Raw =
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

  // Never cached, as the item may yet be there under the same URL. A shared cache may keep a 404 that does not say so
  private def plainText(message: String, status: Int): Response.Raw =
    cask.Response(message, status, Seq("Content-Type" -> "text/plain", "Cache-Control" -> "no-store"))

  private def notFound: Response.Raw = plainText("Not found", 404)

  private def image(data: Array[Byte], mimeType: String): Response.Raw =
    withContentHeaders(cask.Response(data, headers = Seq("Content-Type" -> mimeType)))

  /**
   * The bytes under a content URL never change for a page that builds it (previews and faces are written once, an edited image is
   * named by its revision, an original in the store is unique by checksum), so the browser keeps them privately for good. Only an
   * External asset's change, of its original and its unedited Preview, and each says so in a `cacheControl` of its own. An
   * original is a user's upload served on the app's origin with its cookie: `nosniff` and a sandbox CSP stop it being rendered as
   * a document that acts as the user.
   */
  private def withContentHeaders(
      response: Response.Raw,
      cacheControl: String = "private, max-age=31536000, immutable",
      more: Seq[(String, String)] = Nil): Response.Raw =
    response.copy(headers = response.headers ++ more ++ Seq(
      "Cache-Control" -> cacheControl,
      "X-Content-Type-Options" -> "nosniff",
      "Content-Security-Policy" -> "sandbox"))

  initialize()
