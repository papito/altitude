package altitude.core.dao.sql.tables

import java.time.OffsetDateTime
import scalasql.Table

import altitude.core.FieldConst

/** The `asset_edit` table. `recipe` is the Edit's JSON text: `jsonb` on PostgreSQL, `TEXT` on SQLite. */
case class AssetEditRow[T[_]](
    repositoryId: T[String],
    assetId: T[String],
    recipe: T[String],
    editVersion: T[Int],
    renderedVersion: T[Option[Int]],
    lastRev: T[Int],
    isEdited: T[Boolean],
    width: T[Int],
    height: T[Int],
    updatedByAccountId: T[Option[String]],
    keptOriginalId: T[Option[String]],
    createdAt: T[Option[OffsetDateTime]],
    updatedAt: T[Option[OffsetDateTime]])

object AssetEditRow extends Table[AssetEditRow]:
  override def tableName: String = "asset_edit"

  /**
   * The Edits, as `e`, each with its edited asset, as `edited`, where that is not marked for purging: the links by which a
   * restore of a Kept original reverts an Edit, for a `FROM`
   */
  val revertingLinks: String =
    val repo = FieldConst.REPO_ID
    s"$tableName AS e JOIN asset AS edited ON edited.$repo = e.$repo" +
      s" AND edited.${FieldConst.ID} = e.${FieldConst.AssetEdit.ASSET_ID} AND edited.${FieldConst.Asset.IS_PURGED} = FALSE"
