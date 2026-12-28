package altitude.core.dao.jdbc

import com.typesafe.config.Config
import java.time.LocalDate
import java.time.LocalDateTime
import scalasql.Sc
import scalasql.core.Expr
import scalasql.core.Queryable
import scalasql.core.SqlStr
import scalasql.core.TypeMapper
import scalasql.query.Select

import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.search.SearchDialect
import altitude.core.dao.sql.search.SearchQueries
import altitude.core.dao.sql.tables.AlbumRow
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.FolderRow
import altitude.core.dao.sql.tables.LocationRow
import altitude.core.models._
import altitude.core.util.BoundingBox
import altitude.core.util.DescribeRanking
import altitude.core.util.GroupBy
import altitude.core.util.GroupedSearchPage
import altitude.core.util.GroupedSearchRow
import altitude.core.util.ResolvedSearchText
import altitude.core.util.SearchCursor
import altitude.core.util.SearchGroupKey
import altitude.core.util.SearchName
import altitude.core.util.SearchPage
import altitude.core.util.SearchQuery
import altitude.core.util.SearchRow
import altitude.core.util.SearchSource
import altitude.core.util.SearchWords
import altitude.core.util.SortValue
import altitude.core.util.TriageSubset
import altitude.core.util.WeakerMatches

object SearchDao:
  private val SEARCHED_TYPES =
    CustomFieldType.values.filter(_.isSearched).map(fieldType => s"'${fieldType.dbValue}'").mkString("(", ", ", ")")

  private val DOCUMENT_BATCH_SIZE = 250

  // Both engines index `/x` as a word, which no Search text can hold, so no phrase matches across two texts. PostgreSQL gives
  // bare punctuation no position, so a phrase would match across that.
  private val TEXT_SEPARATOR = " /x "

  // PostgreSQL refuses a `tsvector` over 1 MB, which can need up to 4 bytes for each UTF-16 unit counted here
  private val MAX_DOCUMENT_LENGTH = 250000

abstract class SearchDao(override val config: Config)
  extends AssetDao(config)
  with FieldValueColumns
  with altitude.core.dao.SearchDao:
  protected def searchDialect: SearchDialect

  override def rankingFor(query: SearchQuery, ranking: DescribeRanking): DescribeRanking =
    ranking.copy(throughIndex = false)

  override def describe(query: SearchQuery, ranking: DescribeRanking): SearchPage =
    import dialect.*

    val isTotalCounted = query.isTotalCounted
    if matchesNothing(query) then return SearchPage(Nil, Option.when(isTotalCounted)(0), hasMore = false)

    val statement =
      SearchQueries.described(searchDialect, query, RequestContext.getRepository.persistedId, rankingFor(query, ranking))
    val candidates = readPage[(AssetRow[Sc], Double, Double, Int)](statement, isTotalCounted)
    val rows = candidates.take(query.rpp).toList.map(_._1)

    val page = SearchPage(
      rows = rows.map {
        (asset, distance, _, _) =>
          SearchRow(toModel(asset), day = None, sortValue = SortValue.Real(distance), secondSortValue = SortValue.Null)
      },
      total = Option.when(isTotalCounted)(candidates.headOption.flatMap(_._2).getOrElse(0)),
      hasMore = candidates.length > query.rpp,
      weaker = rows.headOption.flatMap {
        (_, _, weakerUnder, weakerCount) => weakerMatches(rows.map(_._2), query.cursor, weakerUnder, weakerCount)
      },
      weakerTotal = Option.when(isTotalCounted)(rows.headOption.fold(0)(_._4))
    )
    logPage(page.rows.length, page.total, page.hasMore)
    page

  private def weakerMatches(
      distances: List[Double],
      cursor: Option[SearchCursor],
      weakerUnder: Double,
      count: Int): Option[WeakerMatches] =
    def isWeaker(distance: Double): Boolean = weakerUnder > 0 && 1 - distance < weakerUnder
    val index = distances.indexWhere(isWeaker)
    val followsNearer = index > 0 || cursor.map(_.sortValue).exists {
      case SortValue.Real(distance) => !isWeaker(distance)
      case _ => false
    }
    Option.when(index >= 0 && followsNearer)(WeakerMatches(index, count))

  override def search(query: SearchQuery): SearchPage =
    import dialect.*
    given TypeMapper[SortValue] = searchDialect.sortValueMapper

    val isTotalCounted = query.isTotalCounted
    if matchesNothing(query) then return SearchPage(Nil, Option.when(isTotalCounted)(0), hasMore = false)

    val statement = SearchQueries.flat(searchDialect, query, RequestContext.getRepository.persistedId)
    val page = readPage[(AssetRow[Sc], Option[LocalDate], SortValue, SortValue, Int)](statement, isTotalCounted)
    val total = Option.when(isTotalCounted)(page.headOption.flatMap(_._2).getOrElse(0))
    val hasMore = page.headOption.exists(_._1._5 > query.rpp)
    logPage(page.length, total, hasMore)

    SearchPage(
      rows = page.map {
        case ((asset, day, sortValue, secondSortValue, _), _) =>
          SearchRow(toModel(asset), day, sortValue, secondSortValue)
      }.toList,
      total = total,
      hasMore = hasMore
    )

  override def count(query: SearchQuery): Int =
    import dialect.*

    if matchesNothing(query) then return 0
    val statement = SearchQueries.count(searchDialect, query, RequestContext.getRepository.persistedId)
    val count = Db.read(dialect)(_.runSql[Int](statement)).head
    logger.trace(s"Counted $count records")
    count

  override def countExternal(query: SearchQuery): Int =
    import dialect.*

    if matchesNothing(query) then return 0
    val statement = SearchQueries.countExternal(searchDialect, query, RequestContext.getRepository.persistedId)
    val count = Db.read(dialect)(_.runSql[Int](statement)).head
    logger.trace(s"Counted $count External assets among the matches")
    count

  override def countHidden(query: SearchQuery, among: Option[SearchQuery], externalOnly: Boolean): Int =
    import dialect.*

    if !query.foldsStacks || matchesNothing(query) then return 0
    val statement = SearchQueries.countHidden(searchDialect, query, RequestContext.getRepository.persistedId, among, externalOnly)
    val count = Db.read(dialect)(_.runSql[Int](statement)).head
    logger.trace(s"Counted $count assets that the matches hide")
    count

  override def countByFolder(counted: CountedAssets): Map[String, Int] =

    val counts =
      Db.read(dialect)(_.run(SearchQueries.folderCounts(searchDialect, RequestContext.getRepository.persistedId, counted)))
    logger.trace(s"Counted the assets of ${counts.length} folders")
    counts.collect { case (Some(folderId), count) => folderId -> count }.toMap

  override def foldersHolding(folders: Seq[(String, Set[String])], counted: CountedAssets): Set[String] =
    holding(folders.map((id, reached) => id -> (s"a.${FieldConst.Asset.FOLDER_ID} $inIdSet", List(idSet(reached)))), "asset a")(
      counted)

  override def locationsHolding(locationIds: Seq[String], counted: CountedAssets): Set[String] =
    val members = "location_asset la JOIN asset a ON a.id = la.asset_id"
    holding(locationIds.map(id => id -> ("la.location_id = ?", List(id))), members)(counted)

  private def holding(candidates: Seq[(String, (String, List[Any]))], from: String)(counted: CountedAssets): Set[String] =
    if candidates.isEmpty then return Set.empty

    val view = SearchQuery.viewOf(counted).toList.sortBy(_._1)
    val inView = (s"a.${FieldConst.REPO_ID} = ?" :: s"a.${FieldConst.Asset.IS_PIPELINE_PROCESSED} = ?" ::
      view.map((column, _) => s"a.$column = ?")).mkString(" AND ")
    val viewValues = RequestContext.getRepository.persistedId :: nativeBool(true) ::
      view.map((_, value) => nativeBool(value.asInstanceOf[Boolean]))
    val branches = candidates.zipWithIndex.map {
      case ((_, (condition, values)), place) =>
        (s"SELECT $place AS place WHERE EXISTS (SELECT 1 FROM $from WHERE $inView AND $condition)", viewValues ::: values)
    }
    val held = manyBySqlQuery(branches.map(_._1).mkString(" UNION ALL "), branches.flatMap(_._2).toList)
      .map(rec => getIntField(rec("place")))
    logger.trace(s"${held.size} of ${candidates.size} hold one of the $counted assets")
    held.map(place => candidates(place)._1).toSet

  override def cappedCount(query: SearchQuery): Int =
    import dialect.*

    if matchesNothing(query) then return 0
    val statement = SearchQueries.cappedCount(searchDialect, query, RequestContext.getRepository.persistedId)
    val count = Db.read(dialect)(_.runSql[Int](statement)).head
    logger.trace(s"Counted $count records, capped at ${query.totalCap}")
    count

  override def triageSummary(query: SearchQuery): TriageSummary =
    import dialect.*

    val masks =
      if matchesNothing(query) then Nil
      else
        val statement = SearchQueries.todoCounts(searchDialect, query, RequestContext.getRepository.persistedId)
        Db.read(dialect)(_.runSql[(Int, Int)](statement))
    val summary = TriageSummary(
      total = masks.map(_._2).sum,
      counts = TriageSubset.values.map {
        subset => subset -> masks.collect { case (mask, count) if TriageSubset.ofMask(mask).contains(subset) => count }.sum
      }.toMap
    )
    logger.trace(s"Counted the Triage subsets of ${summary.total} records in ${masks.size} sets of to-dos")
    summary

  override def triageTodos(query: SearchQuery, assetIds: Set[String]): Map[String, List[TriageSubset]] =
    import dialect.*

    if assetIds.isEmpty || matchesNothing(query) then return Map.empty
    val statement = SearchQueries.todoMasks(searchDialect, query, RequestContext.getRepository.persistedId, assetIds)
    val masks = Db.read(dialect)(_.runSql[(String, Int)](statement))
    logger.trace(s"Read the Triage to-dos of ${masks.size} of ${assetIds.size} records")
    masks.map((id, mask) => id -> TriageSubset.ofMask(mask)).toMap

  override def matchingIds(query: SearchQuery): Set[String] =
    import dialect.*

    if matchesNothing(query) then return Set.empty
    val statement = SearchQueries.allIds(searchDialect, query, RequestContext.getRepository.persistedId)
    val ids = Db.read(dialect)(_.runSql[String](statement)).toSet
    logger.trace(s"Read the IDs of ${ids.size} matching records")
    ids

  override def foreachInMask(query: SearchQuery)(f: (String, Option[String]) => Unit): Unit =
    import dialect.*

    if matchesNothing(query) then return
    val statement = SearchQueries.mask(searchDialect, query, RequestContext.getRepository.persistedId)
    Db.read(dialect)(_.streamSql[(String, Option[String])](statement, BaseDao.ID_PAIRS_FETCH_SIZE).foreach(f.tupled))

  override def searchGrouped(query: SearchQuery): GroupedSearchPage =
    import dialect.*
    given TypeMapper[SortValue] = searchDialect.sortValueMapper

    val repositoryId = RequestContext.getRepository.persistedId
    val grouping = query.grouping.getOrElse(throw IllegalArgumentException("A grouped search needs a grouping"))
    val isTotalCounted = query.isTotalCounted
    if matchesNothing(query) then return GroupedSearchPage(Nil, Option.when(isTotalCounted)(0), hasMore = false)

    val page: IndexedSeq[(GroupedSearchRow, Int, Option[Int])] = grouping.by match
      case GroupBy.DateTaken =>
        val statement = SearchQueries.grouped(searchDialect, query, repositoryId)
        readPage[(AssetRow[Sc], Option[LocalDate], SortValue, SortValue, Int, Int)](statement, isTotalCounted).map {
          case ((asset, day, sortValue, secondSortValue, groupTotal, candidates), total) =>
            val row = GroupedSearchRow(toModel(asset), SearchGroupKey.Day(day), sortValue, secondSortValue, groupTotal)
            (row, candidates, total)
        }
      case GroupBy.Location =>
        val statement = SearchQueries.groupedByLocation(searchDialect, query, repositoryId)
        readPage[(AssetRow[Sc], Option[String], Option[String], Option[String], Option[String], SortValue, SortValue, Int, Int)](
          statement,
          isTotalCounted).map {
          case ((asset, locationId, pathKey, name, categoryName, sortValue, secondSortValue, groupTotal, candidates), total) =>
            val group = SearchGroupKey.Location(id = locationId, pathKey = pathKey, name = name, categoryName = categoryName)
            (GroupedSearchRow(toModel(asset), group, sortValue, secondSortValue, groupTotal), candidates, total)
        }
      case GroupBy.Sequence =>
        val statement = SearchQueries.groupedBySequence(searchDialect, query, repositoryId)
        readPage[(AssetRow[Sc], Option[String], Option[LocalDateTime], SortValue, SortValue, Int, Int)](statement, isTotalCounted)
          .map {
            case ((asset, sequenceId, firstCapturedAt, sortValue, secondSortValue, groupTotal, candidates), total) =>
              val group = SearchGroupKey.Sequence(id = sequenceId, firstCapturedAt = firstCapturedAt)
              (GroupedSearchRow(toModel(asset), group, sortValue, secondSortValue, groupTotal), candidates, total)
          }

    val total = Option.when(isTotalCounted)(page.headOption.flatMap(_._3).getOrElse(0))
    val hasMore = page.headOption.exists(_._2 > query.rpp)
    logPage(page.length, total, hasMore)

    GroupedSearchPage(rows = page.map(_._1).toList, total = total, hasMore = hasMore)

  override def mapCells(query: SearchQuery, bbox: BoundingBox, cellDegrees: Double): List[MapCell] =
    import dialect.*

    if matchesNothing(query) then return Nil
    val statement = SearchQueries.mapCells(searchDialect, query, RequestContext.getRepository.persistedId, bbox, cellDegrees)
    val cells = Db
      .read(dialect)(_.runSql[(Int, Double, Double, String, Int, Option[String])](statement))
      .map(
        (count, latitude, longitude, assetId, editRev, checksum) =>
          MapCell(count, latitude, longitude, assetId, editRev, checksum.map(Asset.contentKeyOf)))
      .toList
    logger.trace(s"Map cells of $cellDegrees degrees in $bbox: ${cells.length} cells over ${cells.map(_.count).sum} points")
    cells

  override def mapLocations(query: SearchQuery, bbox: BoundingBox): List[MapLocation] =
    import dialect.*

    if matchesNothing(query) then return Nil
    val statement = SearchQueries.mapLocations(searchDialect, query, RequestContext.getRepository.persistedId, bbox)
    val locations =
      Db.read(dialect)(_.runSql[(String, String, Option[String], Option[Double], Option[Double], Int)](statement)).toList.map {
        case (id, name, categoryName, latitude, longitude, count) =>
          MapLocation(id, name, categoryName, latitude.get, longitude.get, count)
      }
    logger.trace(s"Map Locations in $bbox: ${locations.length} pinned")
    locations

  override def mapBounds(query: SearchQuery): Option[MapBounds] =
    import dialect.*

    if matchesNothing(query) then return None
    val statement = SearchQueries.mapBounds(searchDialect, query, RequestContext.getRepository.persistedId)
    val (south, north, west, east, count) =
      Db.read(dialect)(_.runSql[(Option[Double], Option[Double], Option[Double], Option[Double], Int)](statement)).head
    logger.trace(s"Map bounds over $count points")
    Option.when(count > 0)(MapBounds(south = south.get, west = west.get, north = north.get, east = east.get, count = count))

  override def searchNames(sources: Set[SearchSource]): Map[SearchSource, Seq[SearchName]] =
    import dialect.*

    val repository = RequestContext.getRepository
    val repositoryId = repository.persistedId

    lazy val (categoryRows, locationRows) =
      val locations = LocationRow.select
        .filter(location => location.repositoryId `=` repositoryId)
        .map(location => (location.id, location.name, location.kind, location.categoryId, location.isTriaged))
      Db.read(dialect)(_.run(locations)).partition((_, _, kind, _, _) => kind == LocationKind.Category.dbValue)

    def candidates(source: SearchSource): Seq[SearchName] = source match
      case SearchSource.Person =>
        val people = SearchQueries.searchablePeople(searchDialect, repositoryId)
        Db.read(dialect)(_.run(people)).map((id, name) => SearchName(id, name))
      case SearchSource.Location =>
        locationRows.map((id, name, _, categoryId, isTriaged) => SearchName(id, name, categoryId, isTriaged))
      case SearchSource.Category => categoryRows.map((id, name, _, _, isTriaged) => SearchName(id, name, isTriaged = isTriaged))
      case SearchSource.Folder =>
        val folders = FolderRow.select
          .filter {
            folder =>
              (folder.repositoryId `=` repositoryId) && (folder.isRecycled `=` false) && (folder.id <> repository.rootFolderId)
          }
          .map(folder => (folder.id, folder.name, folder.parentId, folder.isTriaged, folder.externalFolderId))
        Db.read(dialect)(_.run(folders)).map {
          (id, name, parentId, isTriaged, externalFolderId) =>
            SearchName(id, name, Some(parentId), isTriaged, isExternal = externalFolderId.isDefined)
        }
      case SearchSource.Album =>
        val albums = AlbumRow.select.filter(album => album.repositoryId `=` repositoryId).map(album => (album.id, album.name))
        Db.read(dialect)(_.run(albums)).map((id, name) => SearchName(id, name))
      case SearchSource.Preset =>
        val fieldType = FieldConst.CustomField.FIELD_TYPE
        val valueText = FieldConst.CustomFieldValue.VALUE_TEXT
        val sql = s"""
          SELECT preset.${FieldConst.ID}, field.$fieldType, preset.$valueText
            FROM custom_field field
                 JOIN custom_field_preset preset ON preset.${FieldConst.CustomFieldPreset.FIELD_ID} = field.${FieldConst.ID}
           WHERE field.${FieldConst.REPO_ID} = ? AND preset.${FieldConst.REPO_ID} = ?
             AND field.$fieldType IN ${SearchDao.SEARCHED_TYPES}
        """
        manyBySqlQuery(sql, List(repositoryId, repositoryId))
          .map(rec => SearchName(rec(FieldConst.ID).toString, valueOf(rec).searched))
      case SearchSource.Document => throw IllegalArgumentException("The Search document is no name source")

    val names = SearchSource.values.filter(sources.contains).map(source => source -> candidates(source)).toMap
    logger.trace(s"Search name candidates: ${names.map((source, candidates) => s"$source=${candidates.size}").mkString(", ")}")
    names

  override def probeText(text: ResolvedSearchText, limit: Int): Map[Int, Seq[String]] =
    import dialect.*

    val hits = SearchQueries
      .textProbe(searchDialect, text, RequestContext.getRepository.persistedId, limit)
      .fold(Map.empty)(statement => Db.read(dialect)(_.runSql[(Int, String)](statement)).groupMap(_._1)(_._2))
    val hitsByGroup = hits.toSeq.sortBy(_._1).map((group, ids) => s"$group=${ids.size}").mkString(", ")
    logger.trace(s"Probed the Search text, hits by group: $hitsByGroup")
    hits

  private def matchesNothing(query: SearchQuery): Boolean = query.resolvedText.exists(_.candidates.exists(_.isEmpty))

  private def logPage(numOfRows: Int, total: Option[Int], hasMore: Boolean): Unit =
    logger.trace(s"Retrieved [$numOfRows] records, total ${total.getOrElse("not counted")}, more: $hasMore")

  private def readPage[Row](statement: SqlStr, isTotalCounted: Boolean)(using
      Queryable.Row[?, Row],
      Queryable.Row[?, (Row, Int)]): IndexedSeq[(Row, Option[Int])] =
    if isTotalCounted then Db.read(dialect)(_.runSql[(Row, Int)](statement)).map((row, total) => (row, Some(total)))
    else Db.read(dialect)(_.runSql[Row](statement)).map(row => (row, None))

  override def indexAssets(assetIds: Set[String]): Unit =
    val assetId = FieldConst.SearchToken.ASSET_ID
    // `WHERE TRUE` is for SQLite, which without a `WHERE` reads the `ON` of `ON CONFLICT` after a `SELECT` as a join's
    val sql = s"""
      INSERT INTO search_document (${FieldConst.REPO_ID}, $assetId, body)
      SELECT ?, ${jsonRowColumn("indexed", assetId)}, ${jsonRowColumn("indexed", "body")}
        FROM ${jsonRows("indexed", List(assetId, "body"), json = Set.empty)}
       WHERE TRUE
          ON CONFLICT (${FieldConst.REPO_ID}, $assetId)
          DO UPDATE SET body = excluded.body WHERE search_document.body <> excluded.body
    """
    assetIds.grouped(SearchDao.DOCUMENT_BATCH_SIZE).foreach {
      batch =>
        val rows = documentsOf(batch).map((id, body) => ujson.Obj(assetId -> id, "body" -> body))
        val written = updateByBySql(sql, List(RequestContext.getRepository.persistedId, jsonRowsBind(rows)))
        logger.trace(s"Search documents of ${batch.size} asset(s) read, $written written")
    }

  private def documentsOf(assetIds: Set[String]): Map[String, String] =
    val fileName = FieldConst.Asset.FILENAME
    val fieldType = FieldConst.CustomField.FIELD_TYPE
    val V = FieldConst.CustomFieldValue
    val sql = s"""
      SELECT asset.${FieldConst.ID}, asset.$fileName, field.$fieldType, given.${V.VALUE_TEXT}
        FROM asset
             LEFT JOIN custom_field_value given ON given.${V.ASSET_ID} = asset.${FieldConst.ID}
                                               AND given.${V.PRESET_ID} IS NULL
             LEFT JOIN custom_field field ON field.${FieldConst.ID} = given.${V.FIELD_ID}
                                         AND field.$fieldType IN ${SearchDao.SEARCHED_TYPES}
       WHERE asset.${FieldConst.REPO_ID} = ? AND asset.${FieldConst.ID} $inIdSet
    ORDER BY given.${V.FIELD_ID}, given.${V.VALUE_KEY}
    """
    manyBySqlQuery(sql, List(RequestContext.getRepository.persistedId, idSet(assetIds)))
      .groupBy(_(FieldConst.ID).toString)
      .view
      .mapValues {
        ofAsset =>
          val values = ofAsset.filter(_(fieldType) != null)
          documentOf(ofAsset.head(fileName).toString :: values.map(valueOf(_).searched))
      }
      .toMap

  private def documentOf(texts: List[String]): String =
    val body = texts.map(SearchWords.readings(_).flatten.mkString(" ")).filter(_.nonEmpty).mkString(SearchDao.TEXT_SEPARATOR)
    if body.length <= SearchDao.MAX_DOCUMENT_LENGTH then body
    else body.take(body.lastIndexOf(' ', SearchDao.MAX_DOCUMENT_LENGTH))
