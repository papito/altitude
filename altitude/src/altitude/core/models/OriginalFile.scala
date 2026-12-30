package altitude.core.models

trait OriginalFile:
  def assetId: String
  def fileKey: String
  def assetType: AssetType
  def sizeBytes: Long
