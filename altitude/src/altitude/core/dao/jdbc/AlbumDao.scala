package altitude.core.dao.jdbc

import com.typesafe.config.Config
import scalasql.Sc
import scalasql.Table

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.tables.AlbumRow
import altitude.core.models.Album
import altitude.core.util.SortKey

abstract class AlbumDao(override val config: Config) extends MembershipDao[Album] with altitude.core.dao.AlbumDao:
  final override val tableName = "album"
  override protected val membershipTable = "album_asset"
  override protected val groupColumn: String = FieldConst.Album.ALBUM_ID

  final override type Row[T[_]] = AlbumRow[T]
  final override protected def table: Table[Row] = AlbumRow

  override protected val sortKeyColumns: Map[String, String] = Map(FieldConst.Album.NAME -> FieldConst.Album.NAME_SORT)

  // `numOfAssets` is counted only by `getAll`'s hand-written query
  override protected def toModel(row: AlbumRow[Sc]): Album =
    Album(id = Option(row.id), name = row.name, createdAt = row.createdAt.map(toLocalDateTime))

  override protected def makeModel(rec: Map[String, AnyRef]): Album =
    Album(
      id = Option(rec(FieldConst.ID).asInstanceOf[String]),
      name = rec(FieldConst.Album.NAME).asInstanceOf[String],
      numOfAssets = rec.get(FieldConst.Album.NUM_OF_ASSETS).map(getIntField).getOrElse(0),
      createdAt = getDateTimeField(rec.get(FieldConst.CREATED_AT))
    )

  override def add(album: Album): Album =
    val id = album.id.getOrElse(BaseDao.genId)

    val sql = s"""
        INSERT INTO $tableName (${FieldConst.ID}, ${FieldConst.REPO_ID}, ${FieldConst.Album.NAME}, ${FieldConst.Album.NAME_KEY},
                                ${FieldConst.Album.NAME_SORT}, ${FieldConst.CREATED_AT})
             VALUES (?, ?, ?, ?, ?, $createdAtOrNow)
    """

    addRecord(
      sql,
      List(
        id,
        RequestContext.getRepository.persistedId,
        album.name,
        album.nameKey,
        SortKey.of(album.name).bytes,
        createdAtOf(album)))
    album.copy(id = Some(id))

  override def getAll: List[Album] =
    val stacks = hiddenMembers("s", membershipTable, FieldConst.Album.ALBUM_ID, FieldConst.Album.ASSET_ID)
    val sql = s"""
      SELECT a.*, (
        SELECT COUNT(*)
          FROM $membershipTable aa
         WHERE aa.${FieldConst.Album.ALBUM_ID} = a.${FieldConst.ID}
      ) - COALESCE(s.hidden, 0) AS ${FieldConst.Album.NUM_OF_ASSETS}
        FROM $tableName a
             LEFT JOIN $stacks ON s.${FieldConst.Album.ALBUM_ID} = a.${FieldConst.ID}
       WHERE a.${FieldConst.REPO_ID} = ?
       ORDER BY a.${FieldConst.Album.NAME_SORT}, a.${FieldConst.ID}
    """

    val repositoryId = RequestContext.getRepository.persistedId
    manyBySqlQuery(sql, List(repositoryId, repositoryId)).map(makeModel)

  override def removeAssetsFromAllAlbums(assetIds: Set[String]): Int =
    val sql = s"""
      DELETE FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Album.ASSET_ID} $inIdSet
    """

    updateByBySql(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))

  override def getAssetIds(albumId: String): Set[String] =
    val sql = s"""
      SELECT ${FieldConst.Album.ASSET_ID}
        FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Album.ALBUM_ID} = ?
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, albumId))
      .map(_(FieldConst.Album.ASSET_ID).asInstanceOf[String])
      .toSet

  override def getAlbumsOfAsset(assetId: String): List[Album] =
    val sql = s"""
      SELECT a.*
        FROM $tableName a
             JOIN $membershipTable aa ON aa.${FieldConst.Album.ALBUM_ID} = a.${FieldConst.ID}
       WHERE aa.${FieldConst.REPO_ID} = ?
         AND aa.${FieldConst.Album.ASSET_ID} = ?
       ORDER BY a.${FieldConst.Album.NAME_SORT}, a.${FieldConst.ID}
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, assetId)).map(makeModel)

  override def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    membershipsIn(membershipTable, FieldConst.Album.ALBUM_ID, FieldConst.Album.ASSET_ID, assetIds)

  override def getAssetsInAnyAlbum(assetIds: Set[String]): Set[String] =
    if assetIds.isEmpty then return Set.empty[String]

    val sql = s"""
      SELECT DISTINCT ${FieldConst.Album.ASSET_ID}
        FROM $membershipTable
       WHERE ${FieldConst.REPO_ID} = ?
         AND ${FieldConst.Album.ASSET_ID} $inIdSet
    """

    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .map(_(FieldConst.Album.ASSET_ID).asInstanceOf[String])
      .toSet
