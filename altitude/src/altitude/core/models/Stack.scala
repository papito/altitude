package altitude.core.models

import altitude.core.Api

case class Stack(assetIds: List[String]):
  def primaryId: String = assetIds.head
  def size: Int = assetIds.size

  def toJson: ujson.Obj = ujson.Obj(Api.Field.Stack.PRIMARY_ID -> primaryId, Api.Field.Stack.IDS -> assetIds)

case class StackRemoval(left: Option[Stack], change: LibraryChange.RemoveFromStack)
