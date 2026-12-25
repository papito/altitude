package altitude.core.models

import altitude.core.Api

/** A Stack: its live assets in their order (`StackRule.order`), the primary first. It has two assets at least. */
case class Stack(assetIds: List[String]):
  def primaryId: String = assetIds.head
  def size: Int = assetIds.size

  /** The asset's place in the Stack, 1 for the primary */
  def positionOf(assetId: String): Int = assetIds.indexOf(assetId) + 1

  def toJson: ujson.Obj = ujson.Obj(Api.Field.Stack.PRIMARY_ID -> primaryId, Api.Field.Stack.IDS -> assetIds)
