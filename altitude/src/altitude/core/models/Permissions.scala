package altitude.core.models

import altitude.core.util.JsonCodec

object Permissions:
  private val KNOWN_BITS: Int = Permission.values.map(_.mask).foldLeft(0)(_ | _)

  val none: Permissions = Permissions(0)

  val all: Permissions = Permissions(KNOWN_BITS)

  def of(permissions: Permission*): Permissions = Permissions(permissions.map(_.mask).foldLeft(0)(_ | _))

  given JsonCodec.ReadWriter[Permissions] = JsonCodec.readwriter[Int].bimap(_.mask, Permissions(_))

final case class Permissions(mask: Int):
  require((mask & ~Permissions.KNOWN_BITS) == 0, s"Unknown Permission bits in [$mask]")

  def has(permission: Permission): Boolean = (mask & permission.mask) != 0

  def isEmpty: Boolean = mask == 0

  def mayCurate(asset: OwnedAsset, accountId: String): Boolean =
    has(Permission.CurateAll) || (has(Permission.CurateOwn) && asset.ownerUserId == accountId)

  def mayRecycle(asset: OwnedAsset, accountId: String): Boolean =
    if asset.isTriaged then mayCurate(asset, accountId) else has(Permission.Recycle)

  def mayStack(asset: Asset, accountId: String): Boolean =
    has(Permission.Organize) || (asset.isTriaged && mayCurate(asset, accountId))

  def toList: List[Permission] = Permission.values.toList.filter(has)

  override def toString: String = toList.mkString("Permissions(", ", ", ")")
