package altitude.core.models

import altitude.core.Api

case class Stack(assetIds: List[String]):
  def primaryId: String = assetIds.head
  def size: Int = assetIds.size

  def positionOf(assetId: String): Int = assetIds.indexOf(assetId) + 1

  def toJson: ujson.Obj = ujson.Obj(Api.Field.Stack.PRIMARY_ID -> primaryId, Api.Field.Stack.IDS -> assetIds)
