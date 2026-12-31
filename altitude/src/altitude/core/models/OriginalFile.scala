package altitude.core.models

trait OriginalFile:
  def assetId: String
  def fileKey: String
  def assetType: AssetType
  def fileName: String
  def sizeBytes: Long
