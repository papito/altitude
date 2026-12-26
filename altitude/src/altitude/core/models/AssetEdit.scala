package altitude.core.models

import java.time.LocalDateTime

import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given

object AssetEdit:
  given JsonCodec.ReadWriter[AssetEdit] = JsonCodec.macroRW

case class AssetEdit(
    assetId: String,
    recipe: EditRecipe,
    editVersion: Int,
    renderedVersion: Option[Int] = None,
    lastRev: Int = 0,
    isEdited: Boolean,
    width: Int,
    height: Int,
    updatedByAccountId: Option[String] = None,
    createdAt: Option[LocalDateTime] = None,
    updatedAt: Option[LocalDateTime] = None)
  extends BaseModel
  with NoId
