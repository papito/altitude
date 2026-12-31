package altitude.core.models

case class NearDuplicatePair(assetId: String, otherAssetId: String, score: Double, isDismissed: Boolean)
  extends BaseModel
  with NoId
  with NoDates
