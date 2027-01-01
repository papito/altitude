package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.{ Const => C }
import altitude.core.ForbiddenException
import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.OwnedAsset
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.util.Util

object AssetRules:
  private val logger: Logger = LoggerFactory.getLogger(getClass)

  def requireCurate(assets: Iterable[Asset]): Unit = require(assets, "curate %s")(_.mayCurate(_, _))

  def requireStack(assets: Iterable[Asset]): Unit = require(assets, "stack %s")(_.mayStack(_, _))

  def requireRecycle(assets: Iterable[Asset]): Unit = require(assets, "move %s to Trash")(_.mayRecycle(_, _))

  def requireRestore(assets: Iterable[Asset]): Unit = require(assets, "restore %s")(_.mayRecycle(_, _))

  def requireEditImages(): Unit =
    if !RequestContext.holds(Permission.EditImages) then
      throw ForbiddenException(C.Msg.Err.FORBIDDEN_PERMISSION.format(Permission.EditImages.label))

  def whyNotEditable(asset: Asset): Option[String] =
    if !asset.isStillImage then Some(C.Msg.Err.EDIT_NOT_STILL)
    else if asset.isRecycled then Some(C.Msg.Err.EDIT_RECYCLED)
    else if asset.isExternal then Some(C.Msg.Err.EDIT_EXTERNAL)
    else None

  def mayRecycle(asset: OwnedAsset): Boolean = RequestContext.permissions.value.mayRecycle(asset, accountId)

  def mayCurateAndRecycle(asset: Asset): Boolean =
    val permissions = RequestContext.permissions.value
    permissions.mayCurate(asset, accountId) && permissions.mayRecycle(asset, accountId)

  def mayStack(asset: Asset): Boolean = RequestContext.permissions.value.mayStack(asset, accountId)

  def mayEditMetadata(asset: Asset): Boolean = !asset.isRecycled && RequestContext.holds(Permission.EditMetadata)

  def mayOrganize(asset: Asset): Boolean = !asset.isRecycled && RequestContext.holds(Permission.Organize)

  def curatedOwner: Option[String] = Option.unless(RequestContext.permissions.value.has(Permission.CurateAll))(accountId)

  private def accountId: String = RequestContext.account.value.map(_.persistedId).getOrElse("")

  private def require(assets: Iterable[Asset], action: String)(allowed: (Permissions, Asset, String) => Boolean): Unit =
    val permissions = RequestContext.permissions.value
    val refused = assets.filterNot(allowed(permissions, _, accountId))
    if refused.nonEmpty then
      val operation = action.format(Util.counted(refused.size, "selected asset"))
      logger.warn(
        s"Account [$accountId] holding $permissions refused to $operation, " +
          s"[${refused.head.persistedId}] among them")
      throw ForbiddenException(C.Msg.Err.FORBIDDEN_ASSETS.format(operation))
