package altitude.core.models

case class FieldTally(assets: Int, distinct: Int, commonest: List[(FieldValue, Int)])

object FieldTally:
  val none: FieldTally = FieldTally(0, 0, Nil)
