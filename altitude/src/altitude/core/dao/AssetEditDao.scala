package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetEdit
import altitude.core.models.EditRecipe

trait AssetEditDao extends BaseDao[AssetEdit]:

  def get(assetId: String): Option[AssetEdit]

  def getForUpdate(assetId: String): Option[AssetEdit]

  def insert(edit: AssetEdit, accountId: String): Unit

  def save(
      assetId: String,
      editVersion: Int,
      recipe: EditRecipe,
      isEdited: Boolean,
      width: Int,
      height: Int,
      accountId: String): Unit

  def takeRev(assetId: String): Option[Int]

  def setRendered(assetId: String, editVersion: Int): Unit

  def setToRender(assetId: String, editedSize: Option[(Int, Int)]): Int

  def setAllToRender(): Int

  def pendingRenders(): List[String]

  def pendingRendersOf(assetIds: Set[String]): List[String]
