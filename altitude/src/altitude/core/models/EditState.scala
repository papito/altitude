package altitude.core.models

case class EditState(
    editVersion: Int,
    recipe: EditRecipe,
    renderedVersion: Option[Int],
    rev: Int,
    edited: Boolean,
    width: Option[Int],
    height: Option[Int],
    upright: Option[(Int, Int)] = None)
