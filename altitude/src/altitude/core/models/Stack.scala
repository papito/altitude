package altitude.core.models

/** A Stack: its live assets in their order (`StackRule.order`), the primary first. It has two assets at least. */
case class Stack(assetIds: List[String]):
  def primaryId: String = assetIds.head
  def size: Int = assetIds.size
