package altitude.core.models

/**
 * What a set of assets has in one Custom field: how many of them have a value in it (`assets`), how many different values they
 * have (`distinct`), and the commonest of those, each with the number of assets that have it. The values of a text field are only
 * counted: `distinct` is 0 there.
 */
case class FieldTally(assets: Int, distinct: Int, commonest: List[(FieldValue, Int)])

object FieldTally:
  val none: FieldTally = FieldTally(0, 0, Nil)
