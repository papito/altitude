package altitude.core.dao.sql.search

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import scalasql.Sc
import scalasql.core.Context
import scalasql.core.Expr
import scalasql.core.JoinNullable
import scalasql.core.SqlStr
import scalasql.core.SqlStr.SqlStringSyntax
import scalasql.core.TypeMapper
import scalasql.core.WithSqlExpr
import scalasql.query.Select
import scalasql.query.TableRef

import altitude.core.FieldConst
import altitude.core.dao.AssetDao.HAS_KNOWN_TIME
import altitude.core.dao.sql.Columns
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.DynamicFilter
import altitude.core.dao.sql.tables.AlbumAssetRow
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.dao.sql.tables.BulkyMetadata
import altitude.core.dao.sql.tables.CustomFieldValueRow
import altitude.core.dao.sql.tables.FaceRow
import altitude.core.dao.sql.tables.LocationAssetRow
import altitude.core.dao.sql.tables.LocationRow
import altitude.core.dao.sql.tables.PersonRow
import altitude.core.dao.sql.tables.RepositoryRow
import altitude.core.dao.sql.tables.SearchDocumentRow
import altitude.core.models.CountedAssets
import altitude.core.models.FieldValue
import altitude.core.models.LocationKind
import altitude.core.models.SceneModel
import altitude.core.util.BoundingBox
import altitude.core.util.DateRange
import altitude.core.util.DescribedPart
import altitude.core.util.DescribeRanking
import altitude.core.util.PeopleMatch
import altitude.core.util.ResolvedSearchGroup
import altitude.core.util.ResolvedSearchTerm
import altitude.core.util.ResolvedSearchText
import altitude.core.util.SearchCursor
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SearchSource
import altitude.core.util.SortDirection
import altitude.core.util.SortKey
import altitude.core.util.SortValue
import altitude.core.util.TriageSubset

object SearchQueries:

  def matching(engine: SearchDialect, query: SearchQuery, repositoryId: String): Select[AssetRow[Expr], AssetRow[Sc]] =
    import engine.dialect.*

    val matches = unfolded(engine, query, repositoryId)
    if !query.foldsStacks then matches
    else if !query.canSplitStacks then matches.filter(_.stackPrimaryId.isEmpty)
    else
      matches.filter {
        asset => engine.standsForItself(asset.stackPrimaryId, findsPrimaryOf(engine, query.ofPrimaries, repositoryId, asset))
      }

  private def findsPrimaryOf(
      engine: SearchDialect,
      query: SearchQuery,
      repositoryId: String,
      asset: AssetRow[Expr]): Expr[Boolean] =
    import engine.dialect.*

    unfolded(engine, query, repositoryId)
      .filter(primary => primary.id `=` asset.stackPrimaryId.get)
      .map(_.id)
      .nonEmpty

  private def unfolded(engine: SearchDialect, query: SearchQuery, repositoryId: String): Select[AssetRow[Expr], AssetRow[Sc]] =
    import engine.dialect.*

    AssetRow.select
      .filter(asset => (asset.repositoryId `=` repositoryId) && (asset.isPipelineProcessed `=` true))
      .filter(asset => DynamicFilter(AssetRow, Columns.of(AssetRow, asset, engine.dialect), query, engine.dialect))
      .filterIf(query.takenRange.isDefined)(asset => takenFilter(engine, asset, query.takenRange.get))
      .filterIf(query.importedRange.isDefined)(
        asset => importedFilter(engine, asset, query.importedRange.get, ZoneId.systemDefault))
      .filterIf(query.folderIds.nonEmpty)(asset => folderFilter(engine, asset, query.folderIds))
      .filterIf(query.isText)(asset => textFilter(engine, asset, query.requireResolvedText))
      .filterIf(query.personIds.nonEmpty)(asset => peopleFilter(engine, asset, query.personIds, query.peopleMatch))
      .filterIf(query.albumIds.nonEmpty)(asset => albumFilter(engine, asset, query.albumIds))
      .filterIf(query.locationIds.nonEmpty)(asset => locationFilter(engine, asset, query.locationIds))
      .filterIf(query.fieldValues.nonEmpty)(asset => fieldValuesFilter(engine, asset, query.fieldValues))
      .filterIf(query.subset.isDefined)(asset => subsetFilter(engine, asset, repositoryId, query.subset.get))
      .filterIf(query.bbox.isDefined)(asset => bboxFilter(engine, asset, query, repositoryId, query.bbox.get))
      .filterIf(query.exceptIds.nonEmpty)(asset => !Columns.isInSet(asset.id, query.exceptIds, engine.dialect))
      .filterIf(query.described.isDefined)(
        asset => Expr[Boolean](implicit ctx => sql"${asset.id} IN (SELECT id FROM ${SqlStr.raw(DescribedRow.tableName)})"))

  def searchablePeople(engine: SearchDialect, repositoryId: String): Select[(Expr[String], Expr[String]), (String, String)] =
    import engine.dialect.*

    PersonRow.select
      .filter {
        person =>
          (person.repositoryId `=` repositoryId) && (person.isNamed `=` true) && (person.isHidden `=` false) &&
          (person.isDeleted `=` false) && (person.isBadMatch `=` false)
      }
      .map(person => (person.id, person.name))

  def folderCounts(
      engine: SearchDialect,
      repositoryId: String,
      counted: CountedAssets): Select[(Expr[Option[String]], Expr[Int]), (Option[String], Int)] =
    import engine.dialect.*

    matching(engine, new SearchQuery(params = SearchQuery.viewOf(counted)), repositoryId).groupBy(_.folderId)(_.size)

  def count(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    statement(
      engine,
      query,
      repositoryId,
      Nil,
      sql"SELECT count(*) FROM (${matchingIds(engine, matching(engine, query, repositoryId), None)}) AS m")

  def countExternal(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    statement(
      engine,
      query,
      repositoryId,
      Nil,
      sql"SELECT count(*) FROM (${matchingIds(engine, matching(engine, query, repositoryId), Some(isExternal))}) AS m")

  private def isExternal(asset: AssetRow[Expr]): Expr[Boolean] =
    Expr[Boolean](implicit ctx => sql"${asset.externalFolderId} IS NOT NULL")

  def countHidden(
      engine: SearchDialect,
      query: SearchQuery,
      repositoryId: String,
      among: Option[SearchQuery],
      externalOnly: Boolean): SqlStr =
    import engine.dialect.*

    val hidden = AssetRow.select
      .filter(asset => (asset.repositoryId `=` repositoryId) && (asset.isRecycled `=` false) && asset.stackPrimaryId.isDefined)
      .filterIf(among.isDefined)(
        asset => unfolded(engine, among.get, repositoryId).filter(found => found.id `=` asset.id).map(_.id).nonEmpty)
      .filterIf(externalOnly)(isExternal)
      .filter(asset => findsPrimaryOf(engine, query, repositoryId, asset))
    statement(engine, query, repositoryId, Nil, sql"SELECT count(*) FROM (${matchingIds(engine, hidden, None)}) AS m")

  def cappedCount(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    statement(
      engine,
      query,
      repositoryId,
      Nil,
      sql"SELECT count(*) FROM (${cappedIds(engine, matching(engine, query, repositoryId), query.totalCap)}) AS m")

  def allIds(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    statement(engine, query, repositoryId, Nil, matchingIds(engine, matching(engine, query, repositoryId), None))

  def mask(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    import engine.dialect.*

    def foundPrimaryOf(asset: AssetRow[Expr]): Expr[Option[String]] =
      if !query.foldsStacks then Expr[Option[String]](implicit ctx => sql"NULL")
      else if !query.canSplitStacks || query.primariesAreMatches then asset.stackPrimaryId
      else
        val isFound = findsPrimaryOf(engine, query.ofPrimaries, repositoryId, asset)
        Expr[Option[String]] {
          implicit ctx => sql"CASE WHEN ${asset.stackPrimaryId} IS NOT NULL AND $isFound THEN ${asset.stackPrimaryId} END"
        }

    val rows = unfolded(engine, query, repositoryId).map(asset => (asset.id, foundPrimaryOf(asset)))
    statement(engine, query, repositoryId, Nil, Db.render(rows, engine.dialect).withCompleteQuery(false))

  def todoCounts(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    import engine.dialect.*

    val masks = matching(engine, query, repositoryId).map(asset => todoMask(engine, asset, repositoryId)).subquery
    val counted = masks.groupBy(mask => mask)(_.size)
    statement(engine, query, repositoryId, Nil, Db.render(counted, engine.dialect).withCompleteQuery(false))

  def todoMasks(engine: SearchDialect, query: SearchQuery, repositoryId: String, assetIds: Set[String]): SqlStr =
    import engine.dialect.*

    val masks = unfolded(engine, query, repositoryId)
      .filter(asset => Columns.isInSet(asset.id, assetIds, engine.dialect))
      .map(asset => (asset.id, todoMask(engine, asset, repositoryId)))
    statement(engine, query, repositoryId, Nil, Db.render(masks, engine.dialect).withCompleteQuery(false))

  def embeddedCount(engine: SearchDialect, query: SearchQuery, repositoryId: String, cap: Int): SqlStr =
    val matches = embedded(matching(engine, query, repositoryId))
    statement(engine, query, repositoryId, Nil, sql"SELECT count(*) FROM (${cappedIds(engine, matches, cap)}) AS m")

  def flat(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    import engine.dialect.*
    given TypeMapper[SortValue] = engine.sortValueMapper

    if query.rpp < 1 then throw IllegalArgumentException("A flat page needs a page size")

    val base = matching(engine, query, repositoryId)
    val asset = WithSqlExpr.get(base)
    val sort = query.searchSort.headOption
    val byCaptureDay = sort.filter(_.field == FieldConst.Asset.ORIGINAL_CREATED_AT)
    val readsOnce = readsScored(engine, query)

    def candidatesOf[Q, R](relation: Select[Q, R], position: Position): SqlStr =
      val after = query.cursor.map(_ => afterBySort(engine, query, position, idOnly = sort.isEmpty, seeks = true))
      candidatesCte(
        sliced(
          engine,
          after
            .fold(relation)(isAfter => relation.filter(_ => isAfter))
            .map(
              _ => (position.id, position.day, sortValueOf(position), sort.fold(nullSortValue)(secondSortValueOf(_, position)))),
          sort.fold(sql"${position.id} ASC")(_ => orderWithinGroup(engine, query, position)),
          SqlStr.raw(s" LIMIT ${query.rpp + 1}")
        ),
        None
      )

    val candidates = byCaptureDay match
      case Some(byDay) => dayCandidates(engine, query, base, byDay.field, byDay.direction)
      case None if readsOnce =>
        val scored = ScoredRow.select
        candidatesOf(scored, scoredPosition(WithSqlExpr.get(scored)))
      case None =>
        val sortValue = sort.fold[Expr[?]](nullSortValue)(_ => sortColumn(engine, query, asset))
        candidatesOf(base, Position(asset.id, nullDay, sortValue, asset.originalCreatedAt))

    val total = totalFragments(engine, base, query.isTotalCounted, query.totalCap, readsOnce)

    def order(prefix: String): SqlStr =
      SqlStr.raw(
        byCaptureDay.fold("")(byDay => s"${prefix}day ${byDay.direction}, ") +
          sort.fold(s"${prefix}id ASC")(candidateOrderWithinGroup(prefix, _)))

    val day = byCaptureDay.map(byDay => (row: AssetRow[Expr]) => engine.day(row, byDay.field))
    val ctes = Option.when(readsOnce)(scoredCte(engine, query, base, day)).toSeq ++ Seq(
      candidates,
      sql"""page $narrowColumns AS MATERIALIZED (
        SELECT $narrowColumnList FROM candidates
         ORDER BY ${order("")}
         LIMIT ${SqlStr.raw(query.rpp.toString)}
      )"""
    ) ++ total.cte

    statement(
      engine,
      query,
      repositoryId,
      ctes,
      sql"""
      SELECT $assetColumns, p.day AS day, p.sort_value AS sort_value, p.second_sort_value AS second_sort_value,
             (SELECT count(*) FROM candidates) AS candidate_count${total.column}
        FROM page AS p
             JOIN asset ON asset.id = p.id
             ${total.join}
       ORDER BY ${order("p.")}
      """
    )

  private def readsScored(engine: SearchDialect, query: SearchQuery): Boolean =
    query.searchSort.exists(_.isScored) ||
      (query.isSorted && (query.isTotalCounted || query.isGrouped) && engine.readsMatchesOnce(query))

  private def dayCandidates(
      engine: SearchDialect,
      query: SearchQuery,
      base: Select[AssetRow[Expr], AssetRow[Sc]],
      dateField: String,
      direction: SortDirection)(using TypeMapper[SortValue]): SqlStr =
    import engine.dialect.*

    val sort = query.searchSort.head
    val asset = WithSqlExpr.get(base)
    val scored = ScoredRow.select
    val cursorDay = cursorKey(query)(LocalDate.parse)

    def slice[Q, R](relation: Select[Q, R], position: Position, extra: Option[Position => Expr[Boolean]], limit: SqlStr): SqlStr =
      sliced(
        engine,
        extra
          .fold(relation)(isAfter => relation.filter(_ => isAfter(position)))
          .map(_ => (position.id, position.day, sortValueOf(position), secondSortValueOf(sort, position))),
        // With a NULLS clause neither engine reads the day index in order
        sql"${position.day} ${towards(direction)}, ${orderWithinGroup(engine, query, position)}",
        limit
      )

    def candidates(extra: Option[Position => Expr[Boolean]], limit: SqlStr): SqlStr =
      if readsScored(engine, query) then slice(scored, scoredPosition(WithSqlExpr.get(scored)), extra, limit)
      else
        slice(
          base,
          Position(asset.id, engine.day(asset, dateField), sortColumn(engine, query, asset), asset.originalCreatedAt),
          extra,
          limit)

    val continuation =
      query.cursor.map(_ => (position: Position) => afterDay(engine, query, cursorDay, dateField, direction, position))
    val needsUndatedSlice = engine.isNullableTimestamp(dateField) && !engine.nullsFirst(direction) && cursorDay.isDefined

    candidatesCte(
      candidates(continuation, SqlStr.raw(s" LIMIT ${query.rpp + 1}")),
      Option.when(needsUndatedSlice)(
        candidates(
          Some(position => Expr[Boolean](implicit ctx => sql"${position.day} IS NULL")),
          guardedLimit(LEADING_SLICE, query.rpp)))
    )

  private val LEADING_SLICE = "dated"

  private def candidatesCte(leading: SqlStr, trailingNulls: Option[SqlStr]): SqlStr =
    trailingNulls.fold(sql"candidates $narrowColumns AS MATERIALIZED ($leading)") {
      trailing =>
        sql"""${SqlStr.raw(LEADING_SLICE)} $narrowColumns AS MATERIALIZED ($leading), undated $narrowColumns AS MATERIALIZED ($trailing),
          candidates $narrowColumns AS MATERIALIZED (
            SELECT $narrowColumnList FROM ${SqlStr.raw(LEADING_SLICE)} UNION ALL SELECT $narrowColumnList FROM undated)"""
    }

  def grouped(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    given TypeMapper[SortValue] = engine.sortValueMapper

    val grouping = query.grouping.getOrElse(throw IllegalArgumentException("A grouped search needs a grouping"))
    val dateField = grouping.by.dateField.getOrElse(throw IllegalArgumentException("A day grouping needs a date field"))
    val sort = query.searchSort.head
    val base = matching(engine, query, repositoryId)

    val ownGroup = engine.isNullableTimestamp(dateField)

    def day(row: AssetRow[Expr]): Expr[Option[LocalDate]] = engine.day(row, dateField)
    def isUndated(row: AssetRow[Expr]): Expr[Boolean] = Expr[Boolean](implicit ctx => sql"${day(row)} IS NULL")

    val readsOnce = readsScored(engine, query)
    val candidatesCte = dayCandidates(engine, query, base, dateField, grouping.direction)

    // One null-safe comparison would count both the dated days and the undated group, but could not use the day index
    val isCursorDay = (row: AssetRow[Expr]) => Expr[Boolean](implicit ctx => sql"${day(row)} = p.day")
    val datedDriver = if ownGroup then SqlStr.raw(" WHERE day IS NOT NULL") else SqlStr.empty
    val datedCounts =
      if readsOnce then sql"SELECT day, count(*) AS n FROM scored WHERE day IN (SELECT day FROM page) GROUP BY day"
      else sql"""SELECT p.day AS day,
               (SELECT count(*) FROM (${matchingIds(engine, base, Some(isCursorDay))}) AS m) AS n
          FROM (SELECT DISTINCT day FROM page$datedDriver) AS p"""
    val undatedIds =
      if readsOnce then sql"SELECT id FROM scored WHERE day IS NULL" else matchingIds(engine, base, Some(isUndated))
    val nullCount =
      if ownGroup then sql""" UNION ALL SELECT p.day AS day,
          (SELECT count(*) FROM ($undatedIds) AS m) AS n
          FROM (SELECT DISTINCT day FROM page WHERE day IS NULL) AS p"""
      else SqlStr.empty
    val nullJoin = if ownGroup then SqlStr.raw(" OR (d.day IS NULL AND p.day IS NULL)") else SqlStr.empty

    val total = totalFragments(engine, base, query.isTotalCounted, query.totalCap, readsOnce)

    def order(prefix: String): SqlStr =
      SqlStr.raw(s"${prefix}day ${grouping.direction}, ${candidateOrderWithinGroup(prefix, sort)}")

    val ctes = Option.when(readsOnce)(scoredCte(engine, query, base, Some(day))).toSeq ++ Seq(
      candidatesCte,
      sql"""page $narrowColumns AS MATERIALIZED (
        SELECT $narrowColumnList FROM candidates
         ORDER BY ${order("")}
         LIMIT ${SqlStr.raw(query.rpp.toString)}
      )""",
      sql"day_counts AS MATERIALIZED ($datedCounts$nullCount)"
    ) ++ total.cte

    statement(
      engine,
      query,
      repositoryId,
      ctes,
      sql"""
      SELECT $assetColumns, p.day AS day, p.sort_value AS sort_value, p.second_sort_value AS second_sort_value, d.n AS day_total,
             (SELECT count(*) FROM candidates) AS candidate_count${total.column}
        FROM page AS p
             JOIN asset ON asset.id = p.id
             LEFT JOIN day_counts AS d ON d.day = p.day$nullJoin
             ${total.join}
       ORDER BY ${order("p.")}
      """
    )

  def groupedByLocation(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    import engine.dialect.*
    given TypeMapper[SortValue] = engine.sortValueMapper

    val sort = query.searchSort.head
    val base = matching(engine, query, repositoryId)
    val scored = ScoredRow.select
    val inLocatedPart = query.cursor.forall(_.key.isDefined)

    def assetPosition(row: AssetRow[Expr]): Position = assetPositionIn(engine, query, row)
    def nullText: Expr[Option[String]] = Expr[Option[String]](implicit ctx => sql"NULL")

    def locatedSlice[Q, R](
        relation: Select[Q, R],
        position: Position,
        location: LocationRow[Expr],
        category: JoinNullable[LocationRow[Expr]]): SqlStr =
      val categoryName: Expr[Option[String]] = category.map(_.name)
      val pathKey = engine.pathKey(category.get.nameSort, location.nameSort)

      def afterLocation(cursor: SearchCursor): Expr[Boolean] =
        val key = cursor.key.get
        val groupId = cursor.groupId.getOrElse(throw SearchCursor.malformed)
        val after = afterBySort(engine, query, position, idOnly = false)
        Expr[Boolean] {
          implicit ctx =>
            sql"($pathKey > $key OR ($pathKey = $key AND (${location.id} > $groupId OR (${location.id} = $groupId AND $after))))"
        }

      sliced(
        engine,
        relation
          .filterIf(query.cursor.isDefined && inLocatedPart)(_ => afterLocation(query.cursor.get))
          .map(
            _ =>
              (
                position.id,
                location.id,
                pathKey,
                location.name,
                categoryName,
                sortValueOf(position),
                secondSortValueOf(sort, position))),
        sql"$pathKey ASC, ${location.id} ASC, ${orderWithinGroup(engine, query, position)}",
        SqlStr.raw(s" LIMIT ${query.rpp + 1}")
      )

    def unlocatedSlice[Q, R](relation: Select[Q, R], position: Position): SqlStr =
      sliced(
        engine,
        relation
          .filterIf(!inLocatedPart)(_ => afterBySort(engine, query, position, idOnly = false))
          .map(
            _ => (position.id, nullText, nullText, nullText, nullText, sortValueOf(position), secondSortValueOf(sort, position))),
        sql"${orderWithinGroup(engine, query, position)}",
        if inLocatedPart then guardedLimit("located", query.rpp) else SqlStr.raw(s" LIMIT ${query.rpp + 1}")
      )

    val located =
      if sort.isScored then
        val relation = scored
          .join(LocationAssetRow)((row, link) => row.id `=` link.assetId)
          .join(LocationRow)((row, location) => row._2.locationId `=` location.id)
          .leftJoin(LocationRow)((row, category) => Expr[Boolean](implicit ctx => sql"${row._3.categoryId} = ${category.id}"))
        val ((row, _, location), category) = WithSqlExpr.get(relation)
        locatedSlice(relation, scoredPosition(row), location, category)
      else
        val relation = base
          .join(LocationAssetRow)((asset, link) => asset.id `=` link.assetId)
          .join(LocationRow)((row, location) => row._2.locationId `=` location.id)
          .leftJoin(LocationRow)((row, category) => Expr[Boolean](implicit ctx => sql"${row._3.categoryId} = ${category.id}"))
        val ((asset, _, location), category) = WithSqlExpr.get(relation)
        locatedSlice(relation, assetPosition(asset), location, category)

    val unlocated =
      if sort.isScored then
        val relation = scored.filter(row => noLocationFilter(engine, row.id))
        unlocatedSlice(relation, scoredPosition(WithSqlExpr.get(relation)))
      else
        val relation = base.filter(row => noLocationFilter(engine, row.id))
        unlocatedSlice(relation, assetPosition(WithSqlExpr.get(relation)))

    val candidatesCte =
      if inLocatedPart then
        sql"""located $locationColumns AS MATERIALIZED ($located), unlocated $locationColumns AS MATERIALIZED ($unlocated),
          candidates $locationColumns AS MATERIALIZED (
            SELECT $locationColumnList FROM located UNION ALL SELECT $locationColumnList FROM unlocated)"""
      else sql"candidates $locationColumns AS MATERIALIZED ($unlocated)"

    val pageLocationMembers = Db
      .render(
        base
          .join(LocationAssetRow)((asset, link) => asset.id `=` link.assetId)
          .filter((_, link) => Expr[Boolean](implicit ctx => sql"${link.locationId} = p.location_id"))
          .map((asset, _) => asset.id),
        engine.dialect
      )
      .withCompleteQuery(false)

    val total = totalFragments(engine, base, query.isTotalCounted, query.totalCap)

    def order(prefix: String): SqlStr = SqlStr.raw(
      s"CASE WHEN ${prefix}location_id IS NULL THEN 1 ELSE 0 END, ${prefix}path_key ASC, ${prefix}location_id ASC, " +
        candidateOrderWithinGroup(prefix, sort))

    val ctes = Option.when(sort.isScored)(scoredCte(engine, query, base, None)).toSeq ++ Seq(
      candidatesCte,
      sql"""page $locationColumns AS MATERIALIZED (
        SELECT $locationColumnList FROM candidates AS c
         ORDER BY ${order("c.")}
         LIMIT ${SqlStr.raw(query.rpp.toString)}
      )""",
      sql"""group_counts AS MATERIALIZED (
        SELECT p.location_id AS location_id,
               (SELECT count(*) FROM ($pageLocationMembers) AS m) AS n
          FROM (SELECT DISTINCT location_id FROM page WHERE location_id IS NOT NULL) AS p
        UNION ALL
        SELECT p.location_id AS location_id,
               (SELECT count(*) FROM (${matchingIds(engine, base, Some(row => noLocationFilter(engine, row.id)))}) AS m) AS n
          FROM (SELECT DISTINCT location_id FROM page WHERE location_id IS NULL) AS p
      )"""
    ) ++ total.cte

    statement(
      engine,
      query,
      repositoryId,
      ctes,
      sql"""
      SELECT $assetColumns, p.location_id AS location_id, p.path_key AS path_key, p.location_name AS location_name,
             p.category_name AS category_name, p.sort_value AS sort_value, p.second_sort_value AS second_sort_value,
             g.n AS group_total,
             (SELECT count(*) FROM candidates) AS candidate_count${total.column}
        FROM page AS p
             JOIN asset ON asset.id = p.id
             LEFT JOIN group_counts AS g ON g.location_id = p.location_id OR (g.location_id IS NULL AND p.location_id IS NULL)
             ${total.join}
       ORDER BY ${order("p.")}
      """
    )

  def groupedBySequence(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    import engine.dialect.*
    given TypeMapper[SortValue] = engine.sortValueMapper

    val sort = query.searchSort.head
    val base = matching(engine, query, repositoryId)
    val scored = ScoredRow.select
    val inSequencedPart = query.cursor.forall(_.groupId.isDefined)

    val frames = SequenceFrameRow.select
    val frame = WithSqlExpr.get(frames)
    val framePosition = Position(frame.id, nullDay, frame.sortValue, frame.secondSortValue)

    def framesOf[Q, R](relation: Select[Q, R], asset: AssetRow[Expr], position: Position): SqlStr =
      val taken = Expr[SortValue](implicit ctx => sql"${position.taken}")
      val projected = relation.map(_ => (position.id, asset.sequenceId, sortValueOf(position), taken))
      Db.render(projected, engine.dialect).withCompleteQuery(false)

    def afterSequence(cursor: SearchCursor): Expr[Boolean] =
      val sequenceId = cursor.groupId.get
      val after = afterBySort(engine, query, framePosition, idOnly = false)
      val first = frame.firstCapturedAt
      val anchorCapture = cursorKey(query)(LocalDateTime.parse)
      Expr[Boolean] {
        implicit ctx =>
          val laterGroup = anchorCapture.fold(sql"($first IS NULL AND ${frame.sequenceId} > $sequenceId)") {
            capture => sql"($first > $capture OR $first IS NULL OR ($first = $capture AND ${frame.sequenceId} > $sequenceId))"
          }
          sql"((${frame.sequenceId} = $sequenceId AND $after) OR (${frame.sequenceId} <> $sequenceId AND $laterGroup))"
      }

    def unsequencedSlice[Q, R](relation: Select[Q, R], position: Position): SqlStr =
      // PostgreSQL takes a bare NULL in a CTE as text, which fails the union with the sequenced slice
      val noSequence = Expr[Option[String]](implicit ctx => sql"CAST(NULL AS CHAR(36))")
      val noCapture = Expr[Option[LocalDateTime]](implicit ctx => sql"CAST(NULL AS TIMESTAMP)")
      sliced(
        engine,
        relation
          .filterIf(!inSequencedPart)(_ => afterBySort(engine, query, position, idOnly = false))
          .map(_ => (position.id, noSequence, noCapture, sortValueOf(position), secondSortValueOf(sort, position))),
        sql"${orderWithinGroup(engine, query, position)}",
        if inSequencedPart then guardedLimit("sequenced", query.rpp) else SqlStr.raw(s" LIMIT ${query.rpp + 1}")
      )

    def scoredWhere(isIn: AssetRow[Expr] => Expr[Boolean]) =
      scored.join(AssetRow)((row, asset) => row.id `=` asset.id).filter((_, asset) => isIn(asset))

    val unsequenced =
      if sort.isScored then
        val relation = scoredWhere(_.sequenceId.isEmpty)
        unsequencedSlice(relation, scoredPosition(WithSqlExpr.get(relation)._1))
      else
        val relation = base.filter(_.sequenceId.isEmpty)
        unsequencedSlice(relation, assetPositionIn(engine, query, WithSqlExpr.get(relation)))

    val candidatesCte =
      if inSequencedPart then
        val sequenceFrames =
          if sort.isScored then
            val relation = scoredWhere(_.sequenceId.isDefined)
            val (row, asset) = WithSqlExpr.get(relation)
            framesOf(relation, asset, scoredPosition(row))
          else
            val relation = base.filter(_.sequenceId.isDefined)
            val asset = WithSqlExpr.get(relation)
            framesOf(relation, asset, assetPositionIn(engine, query, asset))
        val sequenced = sliced(
          engine,
          frames
            .filterIf(query.cursor.isDefined)(_ => afterSequence(query.cursor.get))
            .map(
              _ =>
                (
                  frame.id,
                  frame.sequenceId,
                  frame.firstCapturedAt,
                  sortValueOf(framePosition),
                  secondSortValueOf(sort, framePosition))),
          sql"${frame.firstCapturedAt} ASC NULLS LAST, ${frame.sequenceId} ASC, ${orderWithinGroup(engine, query, framePosition)}",
          SqlStr.raw(s" LIMIT ${query.rpp + 1}")
        )
        val firstCaptures = SqlStr.raw(
          s"SELECT ${FieldConst.Asset.SEQUENCE_ID} AS sequence_id, MIN(${FieldConst.Asset.ORIGINAL_CREATED_AT}) AS first_captured_at " +
            s"FROM ${AssetRow.tableName} WHERE ${FieldConst.REPO_ID} = ")
        val ofTheMatches = SqlStr.raw(
          s" AND ${FieldConst.Asset.SEQUENCE_ID} IN (SELECT sequence_id FROM sequence_matches) GROUP BY ${FieldConst.Asset.SEQUENCE_ID}")
        sql"""sequence_matches (id, sequence_id, sort_value, second_sort_value) AS MATERIALIZED ($sequenceFrames),
          sequence_frames $sequenceColumns AS MATERIALIZED (
            SELECT m.id, m.sequence_id, s.first_captured_at, m.sort_value, m.second_sort_value
              FROM sequence_matches AS m
                   JOIN ($firstCaptures$repositoryId$ofTheMatches) AS s ON s.sequence_id = m.sequence_id),
          sequenced $sequenceColumns AS MATERIALIZED ($sequenced), unsequenced $sequenceColumns AS MATERIALIZED ($unsequenced),
          candidates $sequenceColumns AS MATERIALIZED (
            SELECT $sequenceColumnList FROM sequenced UNION ALL SELECT $sequenceColumnList FROM unsequenced)"""
      else sql"candidates $sequenceColumns AS MATERIALIZED ($unsequenced)"

    val inPageSequence = (row: AssetRow[Expr]) => Expr[Boolean](implicit ctx => sql"${row.sequenceId} = p.sequence_id")

    val timedFrames = SqlStr.raw(
      s"SELECT 1 FROM ${AssetRow.tableName} WHERE ${FieldConst.Asset.SEQUENCE_ID} = p.sequence_id " +
        s"AND ${FieldConst.Asset.ORIGINAL_CREATED_AT} = p.first_captured_at AND $HAS_KNOWN_TIME AND ${FieldConst.REPO_ID} = ")

    val total = totalFragments(engine, base, query.isTotalCounted, query.totalCap)

    def order(prefix: String): SqlStr = SqlStr.raw(
      s"CASE WHEN ${prefix}sequence_id IS NULL THEN 1 ELSE 0 END, ${prefix}first_captured_at ASC NULLS LAST, " +
        s"${prefix}sequence_id ASC, " + candidateOrderWithinGroup(prefix, sort))

    val ctes = Option.when(sort.isScored)(scoredCte(engine, query, base, None)).toSeq ++ Seq(
      candidatesCte,
      sql"""page $sequenceColumns AS MATERIALIZED (
        SELECT $sequenceColumnList FROM candidates AS c
         ORDER BY ${order("c.")}
         LIMIT ${SqlStr.raw(query.rpp.toString)}
      )""",
      sql"""group_counts AS MATERIALIZED (
        SELECT p.sequence_id AS sequence_id,
               (SELECT count(*) FROM (${matchingIds(engine, base, Some(inPageSequence))}) AS m) AS n,
               EXISTS ($timedFrames$repositoryId) AS has_time
          FROM (SELECT DISTINCT sequence_id, first_captured_at FROM page WHERE sequence_id IS NOT NULL) AS p
        UNION ALL
        SELECT p.sequence_id AS sequence_id,
               (SELECT count(*) FROM (${matchingIds(engine, base, Some(_.sequenceId.isEmpty))}) AS m) AS n,
               FALSE AS has_time
          FROM (SELECT DISTINCT sequence_id FROM page WHERE sequence_id IS NULL) AS p
      )"""
    ) ++ total.cte

    statement(
      engine,
      query,
      repositoryId,
      ctes,
      sql"""
      SELECT $assetColumns, p.sequence_id AS sequence_id, p.first_captured_at AS first_captured_at,
             g.has_time AS has_time, p.sort_value AS sort_value, p.second_sort_value AS second_sort_value,
             g.n AS group_total,
             (SELECT count(*) FROM candidates) AS candidate_count${total.column}
        FROM page AS p
             JOIN asset ON asset.id = p.id
             LEFT JOIN group_counts AS g ON g.sequence_id = p.sequence_id OR (g.sequence_id IS NULL AND p.sequence_id IS NULL)
             ${total.join}
       ORDER BY ${order("p.")}
      """
    )

  def described(engine: SearchDialect, query: SearchQuery, repositoryId: String, ranking: DescribeRanking): SqlStr =
    import engine.dialect.*

    if query.rpp < 1 then throw IllegalArgumentException("A page of a Describe search needs a page size")
    if query.described.isDefined then
      throw IllegalArgumentException("A search among a part of a description's matches is no ranking of them")

    val after = query.cursor.fold(SqlStr.empty) {
      cursor =>
        cursor.sortValue match
          case SortValue.Real(distance) => sql"WHERE (distance, id) > ($distance, ${cursor.id})"
          case _ => throw SearchCursor.malformed
    }
    val total = if query.isTotalCounted then SqlStr.raw(", (SELECT count(*) FROM ranked) AS total") else SqlStr.empty

    statement(
      engine,
      query,
      repositoryId,
      rankedCtes(engine, query, repositoryId, ranking),
      sql"""
      SELECT $assetColumnsWithoutBulkyMetadata, page.distance AS distance,
             (SELECT cosine FROM weaker_line) AS weaker_under,
             (SELECT count(*) FROM ranked WHERE $IS_WEAKER) AS weaker_count$total
        FROM (SELECT id, distance
                FROM ranked
               $after
               ORDER BY distance, id
               LIMIT ${SqlStr.raw((query.rpp + 1).toString)}) AS page
             JOIN asset ON asset.id = page.id
       ORDER BY page.distance, page.id
      """
    )

  private def plottedPoints(engine: SearchDialect, query: SearchQuery, repositoryId: String, bbox: Option[BoundingBox]): SqlStr =
    import engine.dialect.*

    val base = matching(engine, query, repositoryId)

    val own = base
      .filter(asset => asset.latitude.isDefined)
      .filterIf(bbox.isDefined)(asset => inBox(engine, bbox.get, asset.latitude, asset.longitude))
      .map(asset => (asset.id, asset.latitude, asset.longitude, asset.originalCreatedAt))

    lazy val pinned = base
      .filter(asset => asset.latitude.isEmpty)
      .join(LocationAssetRow)((asset, link) => asset.id `=` link.assetId)
      .join(LocationRow)((row, location) => row._2.locationId `=` location.id)
      .filterIf(bbox.isDefined)((_, _, location) => inBox(engine, bbox.get, location.latitude, location.longitude))
      .map((asset, _, location) => (asset.id, location.latitude, location.longitude, asset.originalCreatedAt))

    val ownPoints = Db.render(own, engine.dialect).withCompleteQuery(false)
    if query.plotsLocations then sql"$ownPoints UNION ALL ${Db.render(pinned, engine.dialect).withCompleteQuery(false)}"
    else ownPoints

  private def pointsCte(engine: SearchDialect, query: SearchQuery, repositoryId: String, bbox: Option[BoundingBox]): SqlStr =
    sql"points (asset_id, latitude, longitude, taken) AS (${plottedPoints(engine, query, repositoryId, bbox)})"

  def mapCells(engine: SearchDialect, query: SearchQuery, repositoryId: String, bbox: BoundingBox, cellDegrees: Double): SqlStr =
    import engine.dialect.*

    statement(
      engine,
      query,
      repositoryId,
      Seq(
        pointsCte(engine, query, repositoryId, Some(bbox)),
        sql"""gridded AS (
        SELECT asset_id, latitude, longitude, taken, floor(longitude / $cellDegrees) AS cell_x, floor(latitude / $cellDegrees) AS cell_y
          FROM points
      )""",
        sql"""cells AS (
        SELECT asset_id, cell_x, cell_y,
               COUNT(*) OVER w AS n, AVG(latitude) OVER w AS latitude, AVG(longitude) OVER w AS longitude,
               ROW_NUMBER() OVER (PARTITION BY cell_x, cell_y ORDER BY CASE WHEN taken IS NULL THEN 1 ELSE 0 END, taken DESC, asset_id ASC) AS rn
          FROM gridded
        WINDOW w AS (PARTITION BY cell_x, cell_y)
      )"""
      ),
      sql"""SELECT cells.n, cells.latitude, cells.longitude, cells.asset_id, asset.file_key
              FROM cells JOIN asset ON asset.id = cells.asset_id AND asset.repository_id = $repositoryId
             WHERE cells.rn = 1
          ORDER BY cells.cell_y, cells.cell_x"""
    )

  def mapLocations(engine: SearchDialect, query: SearchQuery, repositoryId: String, bbox: BoundingBox): SqlStr =
    import engine.dialect.*

    def column(name: String): Expr[Option[Double]] = Expr[Option[Double]](_ => SqlStr.raw(name))
    val inTheBox = inBox(engine, bbox, column("location.latitude"), column("location.longitude"))

    statement(
      engine,
      query,
      repositoryId,
      Seq(
        sql"matched (id) AS MATERIALIZED (${matchingIds(engine, matching(engine, query, repositoryId), Some(asset => membersOfLocationsIn(engine, bbox, repositoryId).contains(asset.id)))})"),
      sql"""
      SELECT location.id, location.name, category.name, location.latitude, location.longitude, count(*)
        FROM location
             JOIN location_asset ON location_asset.location_id = location.id
             JOIN matched ON matched.id = location_asset.asset_id
             LEFT JOIN location AS category ON category.id = location.category_id
       WHERE location.repository_id = $repositoryId AND location.kind = ${LocationKind.Location.dbValue} AND ${Db.render(inTheBox, engine.dialect)}
       GROUP BY location.id, location.name, category.name, location.latitude, location.longitude
      """
    )

  def mapBounds(engine: SearchDialect, query: SearchQuery, repositoryId: String): SqlStr =
    statement(
      engine,
      query,
      repositoryId,
      Seq(pointsCte(engine, query, repositoryId, None)),
      sql"SELECT min(latitude), max(latitude), min(longitude), max(longitude), count(*) FROM points"
    )

  def textProbe(engine: SearchDialect, text: ResolvedSearchText, repositoryId: String, limit: Int): Option[SqlStr] =
    val branches = text.groups.zipWithIndex.filter(_._1.isPositive).map {
      (group, groupIndex) =>
        val hits = textSources(group, groupIndex).flatten.map(sourceRelation(engine, _, Some(repositoryId)))
        sql"""SELECT ${SqlStr.raw(groupIndex.toString)} AS grp, hits.* FROM (
          ${SqlStr.join(hits, sql" UNION ALL ")} LIMIT ${SqlStr.raw((limit + 1).toString)}) AS hits"""
    }
    Option.when(branches.nonEmpty)(SqlStr.join(branches, sql" UNION ALL "))

  private def statement(
      engine: SearchDialect,
      query: SearchQuery,
      repositoryId: String,
      ctes: Seq[SqlStr],
      body: SqlStr): SqlStr =
    requireCursorFits(engine, query)
    textCtes(engine, query) ++ pickedCte(engine, query) ++ describedCtes(engine, query, repositoryId) ++ ctes match
      case Seq() => body
      case all => sql"WITH " + SqlStr.join(all, SqlStr.raw(", ")) + sql" " + body

  private def requireCursorFits(engine: SearchDialect, query: SearchQuery): Unit =
    for cursor <- query.cursor; sort <- query.searchSort.headOption do
      if !engine.readsAs(sort.field, cursor.sortValue) then throw SearchCursor.malformed
      if sort.isScored && !engine.readsAs(FieldConst.Asset.ORIGINAL_CREATED_AT, cursor.requireSecondSortValue) then
        throw SearchCursor.malformed

  private def cursorKey[K](query: SearchQuery)(read: String => K): Option[K] =
    query.cursor
      .flatMap(_.key)
      .map(
        key =>
          try read(key)
          catch case _: DateTimeException => throw SearchCursor.malformed)

  private def rankedCtes(
      engine: SearchDialect,
      filters: SearchQuery,
      repositoryId: String,
      ranking: DescribeRanking): Seq[SqlStr] =
    import engine.dialect.*

    val rankedMatches = engine.ranked(matching(engine, filters, repositoryId), ranking)
    rankedMatches.sources ++ Seq(
      sql"ranked (id, distance) AS MATERIALIZED (${rankedMatches.rows})",
      sql"weaker_line (cosine) AS (SELECT ${ranking.weakerRatio} * (1 - min(distance)) FROM ranked)"
    )

  private val IS_WEAKER: SqlStr =
    SqlStr.raw("((SELECT cosine FROM weaker_line) > 0 AND 1 - distance < (SELECT cosine FROM weaker_line))")

  private def describedCtes(engine: SearchDialect, query: SearchQuery, repositoryId: String): Seq[SqlStr] =
    query.described.fold(Seq.empty[SqlStr]) {
      described =>
        val part = described.part match
          case DescribedPart.Nearer => sql"NOT $IS_WEAKER"
          case DescribedPart.Weaker => IS_WEAKER
        rankedCtes(engine, query.undescribed, repositoryId, described.ranking) :+
          sql"""${SqlStr.raw(DescribedRow.tableName)} (id, similarity) AS MATERIALIZED (
            SELECT id, 1 - distance FROM ranked WHERE $part)"""
    }

  private case class Position(id: Expr[String], day: Expr[Option[LocalDate]], sortValue: Expr[?], taken: Expr[?])

  private def scoredPosition(row: ScoredRow[Expr]): Position = Position(row.id, row.day, row.sortValue, row.secondSortValue)

  private def assetPositionIn(engine: SearchDialect, query: SearchQuery, row: AssetRow[Expr]): Position =
    Position(row.id, nullDay, sortColumn(engine, query, row), row.originalCreatedAt)

  private def scoredCte(
      engine: SearchDialect,
      query: SearchQuery,
      base: Select[AssetRow[Expr], AssetRow[Sc]],
      day: Option[AssetRow[Expr] => Expr[Option[LocalDate]]])(using TypeMapper[SortValue]): SqlStr =
    import engine.dialect.*

    val scores =
      if query.searchSort.head.isSimilarity then
        if query.described.isEmpty then throw IllegalArgumentException("The similarity sort requires a description")
        val described = base.join(DescribedRow)((row, described) => row.id `=` described.id)
        val (row, similar) = WithSqlExpr.get(described)
        Db.render(
          described.map(_ => (row.id, day.fold(nullDay)(_(row)), similar.similarity, row.originalCreatedAt)),
          engine.dialect)
      else
        Db.render(
          base.map {
            row =>
              val position = assetPositionIn(engine, query, row)
              (row.id, day.fold(nullDay)(_(row)), sortValueOf(position), secondSortValueOf(query.searchSort.head, position))
          },
          engine.dialect
        )
    sql"scored (id, day, sort_value, second_sort_value) AS MATERIALIZED (${scores.withCompleteQuery(false)})"

  private def afterDay(
      engine: SearchDialect,
      query: SearchQuery,
      cursorDay: Option[LocalDate],
      dateField: String,
      direction: SortDirection,
      position: Position): Expr[Boolean] =
    import engine.dialect.*

    val dayOp = SqlStr.raw(if direction == SortDirection.DESC then "<" else ">")
    val day = position.day
    val idOnly = cursorDay.isEmpty && query.searchSort.head.field == dateField
    val after = afterBySort(engine, query, position, idOnly)

    cursorDay match
      case Some(anchor) =>
        // The first comparison is redundant, but the engines can seek to it in the day index, and not to the OR
        Expr[Boolean](implicit ctx => sql"$day $dayOp= $anchor AND ($day $dayOp $anchor OR $after)")
      case None if engine.nullsFirst(direction) =>
        Expr[Boolean](implicit ctx => sql"($day IS NOT NULL OR $after)")
      case None =>
        Expr[Boolean](implicit ctx => sql"$day IS NULL AND $after")

  private def afterBySort(
      engine: SearchDialect,
      query: SearchQuery,
      position: Position,
      idOnly: Boolean,
      seeks: Boolean = false): Expr[Boolean] =
    import engine.dialect.*
    given TypeMapper[SortValue] = engine.sortValueMapper

    val cursor = query.cursor.get
    val afterById = Expr[Boolean](implicit ctx => sql"${position.id} > ${cursor.id}")

    if idOnly then afterById
    else
      val sort = query.searchSort.head
      val sortOp = SqlStr.raw(if sort.direction == SortDirection.DESC then "<" else ">")
      val column = position.sortValue

      cursorSortValue(sort, cursor.sortValue) match
        case SortValue.Null if engine.nullsFirst(sort.direction) =>
          Expr[Boolean](implicit ctx => sql"($column IS NOT NULL OR $afterById)")
        case SortValue.Null =>
          Expr[Boolean](implicit ctx => sql"($column IS NULL AND $afterById)")
        case value =>
          val afterTie =
            if sort.isScored then afterByCaptureTime(engine, cursor.requireSecondSortValue, position.taken, afterById)
            else afterById
          Expr[Boolean] {
            implicit ctx =>
              val after = sql"($column $sortOp $value OR ($column = $value AND $afterTie))"
              // The first comparison is redundant, but the engines can seek to it in an index, and not to the OR
              if seeks then sql"$column $sortOp= $value AND $after"
              else if engine.isNullableTimestamp(sort.field) && !engine.nullsFirst(sort.direction) then
                sql"($after OR $column IS NULL)"
              else after
          }

  private def afterByCaptureTime(
      engine: SearchDialect,
      anchor: SortValue,
      taken: Expr[?],
      afterById: Expr[Boolean]): Expr[Boolean] =
    given TypeMapper[SortValue] = engine.sortValueMapper

    anchor match
      case SortValue.Null => Expr[Boolean](implicit ctx => sql"($taken IS NULL AND $afterById)")
      case value =>
        Expr[Boolean](implicit ctx => sql"($taken < $value OR $taken IS NULL OR ($taken = $value AND $afterById))")

  private def orderedBy[Q, R](select: Select[Q, R], order: Context ?=> SqlStr): Select[Q, R] =
    Select.withExprSuffix(
      Select.toSimpleFrom(select),
      false,
      ctx =>
        given Context = ctx
        sql" ORDER BY " + order
    )

  private[search] def sliced[Q, R](
      engine: SearchDialect,
      projected: Select[Q, R],
      order: Context ?=> SqlStr,
      limit: SqlStr): SqlStr =
    Db.render(orderedBy(projected, order + limit), engine.dialect).withCompleteQuery(false)

  // The guard is in the LIMIT because SQLite stops at a zero limit, but scans every row for a false `WHERE`
  private def guardedLimit(leading: String, rpp: Int): SqlStr =
    SqlStr.raw(s" LIMIT CASE WHEN (SELECT count(*) FROM $leading) > $rpp THEN 0 ELSE ${rpp + 1} END")

  private[search] def assetColumn(relation: Select[AssetRow[Expr], AssetRow[Sc]], name: String): Expr[?] =
    Select.toSimpleFrom(relation).from match
      case Seq(asset: TableRef) =>
        Expr[Any](implicit ctx => SqlStr.raw(ctx.fromNaming.get(asset).filter(_.nonEmpty).fold(name)(table => s"$table.$name")))
      case other => throw IllegalStateException(s"A search reads the asset table alone, not $other")

  private[search] def embedded(relation: Select[AssetRow[Expr], AssetRow[Sc]]): Select[AssetRow[Expr], AssetRow[Sc]] =
    val embedding = assetColumn(relation, SceneModel.Siglip2.column)
    relation.filter(_ => Expr[Boolean](implicit ctx => sql"$embedding IS NOT NULL"))

  private def matchingIds(
      engine: SearchDialect,
      base: Select[AssetRow[Expr], AssetRow[Sc]],
      extra: Option[AssetRow[Expr] => Expr[Boolean]]): SqlStr =
    import engine.dialect.*
    Db.render(extra.fold(base)(base.filter).map(_.id), engine.dialect).withCompleteQuery(false)

  private def cappedIds(engine: SearchDialect, base: Select[AssetRow[Expr], AssetRow[Sc]], cap: Int): SqlStr =
    matchingIds(engine, base, None) + SqlStr.raw(s" LIMIT ${cap + 1}")

  private case class TotalFragments(cte: Option[SqlStr], column: SqlStr, join: SqlStr)

  private def totalFragments(
      engine: SearchDialect,
      base: Select[AssetRow[Expr], AssetRow[Sc]],
      isTotalCounted: Boolean,
      cap: Int,
      readsOnce: Boolean = false): TotalFragments =
    if isTotalCounted then
      val ids = if readsOnce then SqlStr.raw(s"SELECT id FROM scored LIMIT ${cap + 1}") else cappedIds(engine, base, cap)
      TotalFragments(
        Some(sql"total AS MATERIALIZED (SELECT count(*) AS n FROM ($ids) AS m)"),
        SqlStr.raw(", t.n AS total"),
        SqlStr.raw("CROSS JOIN total AS t")
      )
    else TotalFragments(None, SqlStr.empty, SqlStr.empty)

  private def sortColumn(engine: SearchDialect, query: SearchQuery, row: AssetRow[Expr]): Expr[?] =
    val sort = query.searchSort.head
    if sort.isSimilarity then throw IllegalStateException("The similarity is read from the scored matches")
    if sort.isRelevance then relevance(engine, row, query.requireResolvedText)
    else if sort.field == FieldConst.Asset.FILENAME then unmappedAssetColumn(FieldConst.Asset.FILENAME_SORT)
    else if sort.field == FieldConst.UPDATED_AT then unmappedAssetColumn(FieldConst.UPDATED_AT)
    else Columns.required(AssetRow, row, sort.field, engine.dialect)

  private def unmappedAssetColumn(name: String): Expr[Any] =
    Expr[Any] {
      implicit ctx =>
        ctx.fromNaming.toList.collect { case (asset: TableRef, alias) if asset.value == AssetRow => alias } match
          case List(alias) => SqlStr.raw(if alias.isEmpty then name else s"$alias.$name")
          case aliases =>
            throw IllegalStateException(s"An asset column needs one asset table in its context, not ${aliases.size}")
    }

  private def cursorSortValue(sort: SearchSort, value: SortValue): SortValue = value match
    case SortValue.Text(name) if sort.field == FieldConst.Asset.FILENAME => SortValue.Bytes(SortKey.of(name).bytes)
    case other => other

  private def sortValueOf(position: Position)(using TypeMapper[SortValue]): Expr[SortValue] =
    Expr[SortValue](implicit ctx => sql"${position.sortValue}")

  private def secondSortValueOf(sort: SearchSort, position: Position)(using TypeMapper[SortValue]): Expr[SortValue] =
    if sort.isScored then Expr[SortValue](implicit ctx => sql"${position.taken}") else nullSortValue

  private def nullSortValue(using TypeMapper[SortValue]): Expr[SortValue] = Expr[SortValue](implicit ctx => sql"NULL")

  private def nullDay: Expr[Option[LocalDate]] = Expr[Option[LocalDate]](implicit ctx => sql"NULL")

  private def orderWithinGroup(engine: SearchDialect, query: SearchQuery, position: Position)(using Context): SqlStr =
    val sort = query.searchSort.head
    val direction = towards(sort.direction)
    if sort.isScored then sql"${position.sortValue} $direction, ${position.taken} DESC NULLS LAST, ${position.id} ASC"
    else
      sql"${query.grouping.fold(position.sortValue)(engine.secondarySort(position.sortValue, sort, _))} $direction, ${position.id} ASC"

  private def candidateOrderWithinGroup(prefix: String, sort: SearchSort): String =
    val byCaptureTime = if sort.isScored then s"${prefix}second_sort_value DESC NULLS LAST, " else ""
    s"${prefix}sort_value ${sort.direction}, $byCaptureTime${prefix}id ASC"

  private def towards(direction: SortDirection): SqlStr = SqlStr.raw(direction.toString)

  private val narrowColumnList: SqlStr = SqlStr.raw("id, day, sort_value, second_sort_value")
  private val narrowColumns: SqlStr = sql"($narrowColumnList)"

  private val locationColumnList: SqlStr =
    SqlStr.raw("id, location_id, path_key, location_name, category_name, sort_value, second_sort_value")
  private val locationColumns: SqlStr = sql"($locationColumnList)"

  private val sequenceColumnList: SqlStr = SqlStr.raw("id, sequence_id, first_captured_at, sort_value, second_sort_value")
  private val sequenceColumns: SqlStr = sql"($sequenceColumnList)"

  private val assetColumns: SqlStr = SqlStr.raw(AssetRow.columnList())

  private val assetColumnsWithoutBulkyMetadata: SqlStr = SqlStr.raw(AssetRow.columnList(BulkyMetadata.AsNull))

  private case class TextSource(group: Int, alternative: Int, term: ResolvedSearchTerm, source: SearchSource, ids: Set[String]):
    val name: String = s"text_${group}_${alternative}_${source.toString.toLowerCase}"

    val isAssetColumn: Boolean = source == SearchSource.Folder

  private def textSources(group: ResolvedSearchGroup, groupIndex: Int): Seq[Seq[TextSource]] =
    group.alternatives.zipWithIndex.map {
      (term, alternative) =>
        term.ids.toSeq
          .sortBy(_._1.ordinal)
          .map((source, ids) => TextSource(groupIndex, alternative, term, source, ids)) :+
          TextSource(groupIndex, alternative, term, SearchSource.Document, Set())
    }

  private def allTextSources(text: ResolvedSearchText): Seq[TextSource] =
    text.groups.zipWithIndex.flatMap((group, groupIndex) => textSources(group, groupIndex).flatten)

  private def sourceRelation(engine: SearchDialect, source: TextSource, repositoryId: Option[String]): SqlStr =
    import engine.dialect.*

    def inSet(column: Expr[?]): Expr[Boolean] = Columns.isInSet(column, source.ids, engine.dialect)

    val relation = source.source match
      case SearchSource.Person => FaceRow.select.filter(face => inSet(face.personId)).map(_.assetId)
      case SearchSource.Location | SearchSource.Category =>
        LocationAssetRow.select.filter(link => inSet(link.locationId)).map(_.assetId)
      case SearchSource.Folder => AssetRow.select.filter(asset => inSet(asset.folderId)).map(_.id)
      case SearchSource.Album => AlbumAssetRow.select.filter(link => inSet(link.albumId)).map(_.assetId)
      case SearchSource.Preset => CustomFieldValueRow.select.filter(held => inSet(held.presetId)).map(_.assetId)
      case SearchSource.Document =>
        SearchDocumentRow.select
          .filter(document => engine.textMatch(document, source.term.term))
          .filterIf(repositoryId.isDefined)(document => document.repositoryId `=` repositoryId.get)
          .map(_.assetId)

    Db.render(relation, engine.dialect).withCompleteQuery(false)

  private def textCtes(engine: SearchDialect, query: SearchQuery): Seq[SqlStr] =
    if !query.isText || query.requireResolvedText.candidates.isDefined then Nil
    else
      allTextSources(query.requireResolvedText)
        .filterNot(_.isAssetColumn)
        .map(source => sql"${SqlStr.raw(source.name)} (asset_id) AS MATERIALIZED (${sourceRelation(engine, source, None)})")

  private def isIn(engine: SearchDialect, asset: AssetRow[Expr], text: ResolvedSearchText, source: TextSource): Expr[Boolean] =
    import engine.dialect.*

    def inSet(column: Expr[?]): Expr[Boolean] = Columns.isInSet(column, source.ids, engine.dialect)

    if source.isAssetColumn then inFolders(engine, asset, source.ids)
    else if text.candidates.isEmpty then
      Expr[Boolean](implicit ctx => sql"(${asset.id} IN (SELECT asset_id FROM ${SqlStr.raw(source.name)}))")
    else
      source.source match
        case SearchSource.Person =>
          FaceRow.select.filter(face => (face.assetId `=` asset.id) && inSet(face.personId)).map(_.assetId).nonEmpty
        case SearchSource.Location | SearchSource.Category =>
          LocationAssetRow.select.filter(link => (link.assetId `=` asset.id) && inSet(link.locationId)).map(_.assetId).nonEmpty
        case SearchSource.Album =>
          AlbumAssetRow.select.filter(link => (link.assetId `=` asset.id) && inSet(link.albumId)).map(_.assetId).nonEmpty
        case SearchSource.Preset =>
          CustomFieldValueRow.select.filter(held => (held.assetId `=` asset.id) && inSet(held.presetId)).map(_.assetId).nonEmpty
        case SearchSource.Document =>
          SearchDocumentRow.select
            .filter(document => (document.assetId `=` asset.id) && engine.textMatch(document, source.term.term))
            .map(_.assetId)
            .nonEmpty
        case SearchSource.Folder => throw IllegalStateException("A folder is the asset's own column")

  private def textFilter(engine: SearchDialect, asset: AssetRow[Expr], text: ResolvedSearchText): Expr[Boolean] =
    import engine.dialect.*

    def notIn(source: TextSource): Expr[Boolean] =
      if source.isAssetColumn || text.candidates.isDefined then !isIn(engine, asset, text, source)
      else engine.excludes(asset.id, source.name)

    def groupFilter(group: ResolvedSearchGroup, groupIndex: Int): Expr[Boolean] =
      val sources = textSources(group, groupIndex)
      group.alternatives match
        case Seq(only) if only.term.isExcluded => sources.head.map(notIn).reduce(_ && _)
        case alternatives =>
          alternatives
            .zip(sources)
            .map {
              (term, termSources) =>
                val inAnySource = termSources.map(isIn(engine, asset, text, _)).reduce(_ || _)
                if term.term.isExcluded then !inAnySource else inAnySource
            }
            .reduce(_ || _)

    val candidates = text.candidates.map(ids => Columns.isInSet(asset.id, ids, engine.dialect))
    val untested = text.groups.zipWithIndex.filterNot((group, _) => candidates.isDefined && group.isComplete)
    (candidates.toSeq ++ untested.map(groupFilter)).reduce(_ && _)

  private def relevance(engine: SearchDialect, asset: AssetRow[Expr], text: ResolvedSearchText): Expr[Int] =
    import engine.dialect.*

    def score(group: ResolvedSearchGroup, groupIndex: Int): Option[Expr[Int]] =
      val matches = textSources(group, groupIndex).flatten.filterNot(_.term.term.isExcluded).sortBy(-_.source.relevance)
      Option.when(matches.nonEmpty) {
        Expr[Int] {
          implicit ctx =>
            val branches =
              matches.map(
                source => sql"WHEN ${isIn(engine, asset, text, source)} THEN ${SqlStr.raw(source.source.relevance.toString)}")
            sql"CASE ${SqlStr.join(branches, sql" ")} ELSE 0 END"
        }
      }

    text.groups.zipWithIndex.flatMap(score).reduceOption(_ + _).getOrElse(Expr(0))

  private def folderFilter(engine: SearchDialect, asset: AssetRow[Expr], folderIds: Set[String]): Expr[Boolean] =
    Columns.isInSet(asset.folderId, folderIds, engine.dialect)

  private def inFolders(engine: SearchDialect, asset: AssetRow[Expr], folderIds: Set[String]): Expr[Boolean] =
    val inAny = folderFilter(engine, asset, folderIds)
    // In SQL the comparison is NULL for an asset in no folder, and so is its negation: without the NULL test, a search that
    // excludes a folder would lose the asset
    Expr[Boolean](implicit ctx => sql"(${asset.folderId} IS NOT NULL AND $inAny)")

  private def takenFilter(engine: SearchDialect, asset: AssetRow[Expr], range: DateRange): Expr[Boolean] =
    import engine.dialect.*

    val day = engine.day(asset, FieldConst.Asset.ORIGINAL_CREATED_AT)
    val fromFirst = range.from.map(first => Expr[Boolean](implicit ctx => sql"$day >= $first"))
    val toLast = range.to.map(last => Expr[Boolean](implicit ctx => sql"$day <= $last"))

    withinBoth(engine, fromFirst, toLast)

  private def importedFilter(engine: SearchDialect, asset: AssetRow[Expr], range: DateRange, zone: ZoneId): Expr[Boolean] =
    import engine.dialect.*

    val (firstBegins, afterLastBegins) = range.boundsIn(zone)
    val fromFirst = firstBegins.map(first => Expr[Boolean](implicit ctx => sql"${asset.createdAt} >= $first"))
    val beforeNext = afterLastBegins.map(next => Expr[Boolean](implicit ctx => sql"${asset.createdAt} < $next"))

    if fromFirst.isEmpty && beforeNext.isEmpty then Expr[Boolean](implicit ctx => sql"${asset.createdAt} IS NOT NULL")
    else withinBoth(engine, fromFirst, beforeNext)

  private def withinBoth(engine: SearchDialect, lower: Option[Expr[Boolean]], upper: Option[Expr[Boolean]]): Expr[Boolean] =
    import engine.dialect.*

    (lower ++ upper).reduce(_ && _)

  private def peopleFilter(
      engine: SearchDialect,
      asset: AssetRow[Expr],
      personIds: Set[String],
      peopleMatch: PeopleMatch): Expr[Boolean] =
    import engine.dialect.*

    peopleMatch match
      case PeopleMatch.Any => personFilter(engine, asset, personIds)
      case PeopleMatch.All => personIds.toList.sorted.map(id => personFilter(engine, asset, Set(id))).reduce(_ && _)

  private def personFilter(engine: SearchDialect, asset: AssetRow[Expr], personIds: Set[String]): Expr[Boolean] =
    import engine.dialect.*

    FaceRow.select
      .filter(face => Columns.isInSet(face.personId, personIds, engine.dialect))
      .map(_.assetId)
      .contains(asset.id)

  private def albumFilter(engine: SearchDialect, asset: AssetRow[Expr], albumIds: Set[String]): Expr[Boolean] =
    import engine.dialect.*

    AlbumAssetRow.select
      .filter(link => Columns.isInSet(link.albumId, albumIds, engine.dialect))
      .map(_.assetId)
      .contains(asset.id)

  private def locationFilter(engine: SearchDialect, asset: AssetRow[Expr], locationIds: Set[String]): Expr[Boolean] =
    import engine.dialect.*

    LocationAssetRow.select
      .filter(link => Columns.isInSet(link.locationId, locationIds, engine.dialect))
      .map(_.assetId)
      .contains(asset.id)

  private def fieldValuesFilter(
      engine: SearchDialect,
      asset: AssetRow[Expr],
      fieldValues: Map[String, Set[String]]): Expr[Boolean] =
    fieldValues.toList match
      case List(pick) => assetsWith(engine, pick).contains(asset.id)
      case _ => Expr[Boolean](implicit ctx => sql"${asset.id} IN (SELECT asset_id FROM picked)")

  private def pickedCte(engine: SearchDialect, query: SearchQuery): Option[SqlStr] =
    Option.when(query.fieldValues.size > 1) {
      val ofFields = query.fieldValues.toList.sortBy(_._1).map {
        pick => Db.render(assetsWith(engine, pick), engine.dialect).withCompleteQuery(false)
      }
      sql"picked (asset_id) AS MATERIALIZED (${SqlStr.join(ofFields, sql" INTERSECT ")})"
    }

  private def assetsWith(engine: SearchDialect, pick: (String, Set[String])): Select[Expr[String], String] =
    import engine.dialect.*

    val (fieldId, valueIds) = pick
    def isPicked(held: CustomFieldValueRow[Expr]): Expr[Boolean] =
      if valueIds.exists(YES_NO_KEYS) then (held.fieldId `=` fieldId) && Columns.isInSet(held.valueKey, valueIds, engine.dialect)
      // Naming the field too would have PostgreSQL expect far too few assets, as it does not know that a Preset is of one field
      else Columns.isInSet(held.presetId, valueIds, engine.dialect)

    CustomFieldValueRow.select.filter(isPicked).map(_.assetId)

  private val YES_NO_KEYS: Set[String] = FieldValue.YES_NO.flatMap(_.key).toSet

  private def todoMask(engine: SearchDialect, asset: AssetRow[Expr], repositoryId: String): Expr[Int] =
    Expr[Int] {
      implicit ctx =>
        val terms = TriageSubset.values.toList.map {
          subset =>
            sql"CASE WHEN ${subsetFilter(engine, asset, repositoryId, subset)} THEN ${SqlStr.raw(subset.bit.toString)} ELSE 0 END"
        }
        sql"(" + SqlStr.join(terms, SqlStr.raw(" + ")) + sql")"
    }

  private def subsetFilter(
      engine: SearchDialect,
      asset: AssetRow[Expr],
      repositoryId: String,
      subset: TriageSubset): Expr[Boolean] =
    subset match
      case TriageSubset.NoFolder => noFolderFilter(engine, asset, repositoryId)
      case TriageSubset.NoLocation => noLocationFilter(engine, asset.id)
      case TriageSubset.UnknownPeople => unknownPeopleFilter(engine, asset, repositoryId)
      case TriageSubset.NoDateTaken => noDateTakenFilter(engine, asset)

  private def noFolderFilter(engine: SearchDialect, asset: AssetRow[Expr], repositoryId: String): Expr[Boolean] =
    import engine.dialect.*

    val rootFolder = RepositoryRow.select.filter(repository => repository.id `=` repositoryId).map(_.rootFolderId)
    asset.folderId.isEmpty || rootFolder.contains(asset.folderId.get)

  private def noDateTakenFilter(engine: SearchDialect, asset: AssetRow[Expr]): Expr[Boolean] =
    import engine.dialect.*

    asset.originalCreatedAt.isEmpty

  // The test of the person is nested so that SQLite starts with the asset's Faces; in a join it could start with the people.
  // The repository test on the person lets PostgreSQL hash the people of the Library once.
  private def unknownPeopleFilter(engine: SearchDialect, asset: AssetRow[Expr], repositoryId: String): Expr[Boolean] =
    import engine.dialect.*

    FaceRow.select
      .filter {
        face =>
          (face.assetId `=` asset.id) && (face.repositoryId `=` repositoryId) &&
          PersonRow.select
            .filter {
              person =>
                (person.id `=` face.personId) && (person.repositoryId `=` repositoryId) && (person.isNamed `=` false) &&
                (person.isHidden `=` false) && (person.isDeleted `=` false) && (person.isBadMatch `=` false)
            }
            .map(_.id)
            .nonEmpty
      }
      .map(_.assetId)
      .nonEmpty

  private def noLocationFilter(engine: SearchDialect, id: Expr[String]): Expr[Boolean] =
    import engine.dialect.*

    LocationAssetRow.select.filter(link => link.assetId `=` id).map(_.assetId).isEmpty

  private def bboxFilter(
      engine: SearchDialect,
      asset: AssetRow[Expr],
      query: SearchQuery,
      repositoryId: String,
      bbox: BoundingBox): Expr[Boolean] =
    import engine.dialect.*

    // A union of IDs, with the search's own filters repeated, so that an index bounds each part. For an OR of the two parts the
    // engines would test every match.
    val located = AssetRow.select
      .filter(own => (own.repositoryId `=` repositoryId) && (own.isPipelineProcessed `=` true))
      .filter(own => DynamicFilter(AssetRow, Columns.of(AssetRow, own, engine.dialect), query, engine.dialect))
      .filter(own => inBox(engine, bbox, own.latitude, own.longitude))
      .map(_.id)

    lazy val pinned = membersOfLocationsIn(engine, bbox, repositoryId)
      .join(AssetRow)((memberId, member) => memberId `=` member.id)
      .filter((_, member) => member.latitude.isEmpty)
      .map((memberId, _) => memberId)

    Expr[Boolean] {
      implicit ctx =>
        val own = Db.render(located, engine.dialect).withCompleteQuery(false)
        val inBox =
          if query.plotsLocations then sql"$own UNION ALL ${Db.render(pinned, engine.dialect).withCompleteQuery(false)}" else own
        sql"(${asset.id} IN ($inBox))"
    }

  private def membersOfLocationsIn(engine: SearchDialect, bbox: BoundingBox, repositoryId: String): Select[Expr[String], String] =
    import engine.dialect.*

    LocationAssetRow.select
      .join(LocationRow)((link, location) => link.locationId `=` location.id)
      .filter(
        (_, location) => (location.repositoryId `=` repositoryId) && inBox(engine, bbox, location.latitude, location.longitude))
      .map((link, _) => link.assetId)

  private def inBox(
      engine: SearchDialect,
      bbox: BoundingBox,
      latitude: Expr[Option[Double]],
      longitude: Expr[Option[Double]]): Expr[Boolean] =
    import engine.dialect.*

    val longitudes =
      if bbox.crossesAntimeridian then
        Expr[Boolean](implicit ctx => sql"($longitude >= ${bbox.west} OR $longitude <= ${bbox.east})")
      else Expr[Boolean](implicit ctx => sql"$longitude BETWEEN ${bbox.west} AND ${bbox.east}")

    Expr[Boolean](implicit ctx => sql"($latitude BETWEEN ${bbox.south} AND ${bbox.north} AND $longitudes)")
