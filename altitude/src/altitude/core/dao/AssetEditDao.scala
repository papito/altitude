package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AssetEdit
import altitude.core.models.EditRecipe

trait AssetEditDao extends BaseDao[AssetEdit]:

  /** None when the asset was never edited */
  def get(assetId: String): Option[AssetEdit]

  /** The Edit locked for the transaction (`FOR UPDATE` on PostgreSQL), so its writers take turns; None locks nothing */
  def getForUpdate(assetId: String): Option[AssetEdit]

  /**
   * The asset's first Edit. The caller holds the asset's lock (`AssetDao.lockUnpurged`), which every save takes before the Edit,
   * so no other first save inserts it meanwhile.
   */
  def insert(edit: AssetEdit, accountId: String): Unit

  def save(
      assetId: String,
      editVersion: Int,
      recipe: EditRecipe,
      isEdited: Boolean,
      width: Int,
      height: Int,
      accountId: String): Unit

  /**
   * Takes the next revision for edited images of the asset, which no other render is given, also where this one comes to nothing.
   * None when the asset has no Edit.
   */
  def takeRev(assetId: String): Option[Int]

  /** Records the edit version whose edited images are stored */
  def setRendered(assetId: String, editVersion: Int): Unit

  /**
   * Has the asset's Edit be rendered again, as its original is another one now, whose edited size is that given, or not known for
   * one that no Edit changes; how many rows changed
   */
  def setToRender(assetId: String, editedSize: Option[(Int, Int)]): Int

  /** Marks every Edit of the Library to be rendered again; how many rows changed */
  def setAllToRender(): Int

  /** The assets whose Edit's edit version is not rendered */
  def pendingRenders(): List[String]

  /** Those of the assets whose Edit's edit version is not rendered, in one statement however many they are */
  def pendingRendersOf(assetIds: Set[String]): List[String]
