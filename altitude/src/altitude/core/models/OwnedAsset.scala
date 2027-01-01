package altitude.core.models

trait OwnedAsset:
  def ownerUserId: String
  def isTriaged: Boolean
