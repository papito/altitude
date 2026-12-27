package altitude.core.unit

import altitude.test.IntegrationTestUtil.withJvmTimeZone
import altitude.test.TestFocus
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*
import scalasql.Table
import scalasql.core.DbApi
import scalasql.core.Queryable
import scalasql.core.SqlStr

import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.SearchCursorException
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.search.PostgresSearchDialect
import altitude.core.dao.sql.search.SearchDialect
import altitude.core.dao.sql.search.SearchQueries
import altitude.core.dao.sql.search.SqliteSearchDialect
import altitude.core.dao.sql.tables.AssetRow
import altitude.core.util.BoundingBox
import altitude.core.util.DateRange
import altitude.core.util.GroupBy
import altitude.core.util.PeopleMatch
import altitude.core.util.ResolvedSearchGroup
import altitude.core.util.ResolvedSearchTerm
import altitude.core.util.ResolvedSearchText
import altitude.core.util.SearchCursor
import altitude.core.util.SearchGrouping
import altitude.core.util.SearchQuery
import altitude.core.util.SearchSort
import altitude.core.util.SearchSource
import altitude.core.util.SearchText
import altitude.core.util.SortDirection
import altitude.core.util.SortKey
import altitude.core.util.SortValue
import altitude.core.util.TriageSubset

/**
 * The SQL a search renders to.
 *
 * The assertions are structural: the joined-in filters are semi-joins on `asset.id` rather than comma joins, every value is bound
 * rather than inlined, and the ordering terms come out in page order. Behaviour itself is covered by the integration suites,
 * which run every one of these shapes against both engines.
 */
@DoNotDiscover class SearchSqlTests extends funsuite.AnyFunSuite with TestFocus {

  private val engines = List("postgres" -> PostgresSearchDialect, "sqlite" -> SqliteSearchDialect)

  test("Cursors validate values for every supported sort and reject unknown sort fields") {

    /**
     * Setup:
     *
     * Every field of `Const.Search.SORT_FIELDS`, the Relevance and the similarity, on both dialects.
     *
     * Assertions:
     *
     * Each takes a null sort value, so no field a search sorts by has its cursors refused for want of a rule, and a field no
     * search sorts by is an `IllegalArgumentException`, not a refusal of every cursor.
     */
    for ((engine, dialect) <- engines) withClue(s"$engine: ") {
      (Const.Search.SORT_FIELDS + Const.Search.SORT_RELEVANCE + Const.Search.SORT_SIMILARITY).foreach {
        field => withClue(s"$field: ")(dialect.readsAs(field, SortValue.Null) shouldBe true)
      }
      intercept[IllegalArgumentException](dialect.readsAs("checksum", SortValue.Null))
    }
  }

  test("Search SQL matches only processed assets in the current Library") {

    /**
     * Setup:
     *
     * An empty query's matching relation, rendered on both engines.
     *
     * Assertions:
     *
     * The relation reads the asset table limited to the repository and to assets the pipeline has processed, binding those two
     * values and nothing else.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val sql = matchingSql(dialect, new SearchQuery())

      sql.contains("FROM asset asset0") shouldBe true
      sql.contains("asset0.repository_id = ?") shouldBe true
      sql.contains("asset0.is_pipeline_processed = ?") shouldBe true
      placeholders(sql) shouldBe 2
    }
  }

  test("A flat page selects a bounded slice of IDs and sort values after its cursor and joins back to the assets") {

    /**
     * Setup:
     *
     * A 25-row page sorted by file name descending, rendered on both engines as a first page and as a continuation from a cursor.
     *
     * Assertions:
     *
     * The candidates are a materialized slice of IDs and sort values, ordered by the sort then the ID, one row past the page.
     * Only the page's rows are joined back to the asset table, in the same order, with no window count, offset or explicit null
     * ordering. A continuation starts after its cursor's anchor, under an inclusive bound an index can seek to. Only the first
     * page counts the matches, capped one past 10,000, and every placeholder is bound.
     *
     * Edge cases:
     *
     * A query without a page size is refused, so no flat page is unbounded.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      def page(cursor: Option[SearchCursor]): SqlStr = SearchQueries.flat(
        dialect,
        new SearchQuery(rpp = 25, searchSort = List(SearchSort("filename", SortDirection.DESC)), cursor = cursor),
        "repo-1")
      val continued = page(Some(SearchCursor(None, None, SortValue.Text("m.jpg"), "asset-1", "scope")))
      val text = continued.toString.replaceAll("\\s+", " ").trim

      withClue(text) {
        text.contains(
          "WITH candidates (id, day, sort_value, second_sort_value) AS MATERIALIZED (SELECT asset0.id AS ") shouldBe true
        // After the anchor, in the sort's order and then the ID's, one row past the page
        text.contains(
          "asset0.filename_sort <= ? AND (asset0.filename_sort < ? OR (asset0.filename_sort = ? AND asset0.id > ?))") shouldBe true
        text.contains("ORDER BY asset0.filename_sort DESC, asset0.id ASC LIMIT 26)") shouldBe true
        // The cursor carries the file name, and the statement compares its sort key
        bound(continued).takeRight(4).map {
          case SortValue.Bytes(bytes) => bytes.toSeq
          case other => other
        } shouldBe List.fill(3)(SortKey.of("m.jpg").bytes.toSeq) :+ "asset-1"
        text.contains("OFFSET") shouldBe false
        text.contains("COUNT(1) OVER") shouldBe false
        // Only the page's own rows are read in full, in the same order
        text.contains("FROM candidates ORDER BY sort_value DESC, id ASC LIMIT 25") shouldBe true
        text.contains("FROM page AS p JOIN asset ON asset.id = p.id") shouldBe true
        text.contains("(SELECT count(*) FROM candidates) AS candidate_count") shouldBe true
        text.trim.endsWith("ORDER BY p.sort_value DESC, p.id ASC") shouldBe true
        text.contains("NULLS FIRST") shouldBe false
        text.contains("NULLS LAST") shouldBe false
        // Only a first page counts the matches, up to one past the cap
        text.contains("total AS MATERIALIZED") shouldBe false
        page(None).toString.replaceAll("\\s+", " ") should include("LIMIT 10001) AS m)")
        text.count(_ == '?') shouldBe binds(continued)
      }

      // Every flat page is bounded
      intercept[IllegalArgumentException](SearchQueries.flat(dialect, new SearchQuery(), "repo-1"))
    }
  }

  test("A term's document source uses a leading CTE with engine-specific text matching") {

    /**
     * Setup:
     *
     * The text "beach", resolved to no names, rendered as an exact count on each engine.
     *
     * Assertions:
     *
     * The statement opens with a materialized CTE over the search documents that the asset tests membership in. The CTE has no
     * repository filter, since the asset is scoped. PostgreSQL matches with `to_tsquery`, SQLite through its full-text table, and
     * only the text, the repository and the pipeline flag are bound.
     */
    val postgres = countSql(PostgresSearchDialect, textQuery("beach"))
    val sqlite = countSql(SqliteSearchDialect, textQuery("beach"))

    for (sql <- List(postgres, sqlite)) withClue(sql) {
      "^WITH text_0_0_document \\(asset_id\\) AS MATERIALIZED \\(SELECT search_document\\d\\.asset_id AS \\w+ FROM search_document search_document\\d WHERE ".r
        .findFirstIn(sql)
        .isDefined shouldBe true
      sql.contains("(asset0.id IN (SELECT asset_id FROM text_0_0_document))") shouldBe true
      sql.contains("search_document0.repository_id") shouldBe false
      // the text, then the repository and the pipeline flag
      placeholders(sql) shouldBe 3
    }
    postgres.contains("WHERE tsv @@ to_tsquery('simple', ?))") shouldBe true
    sqlite.contains("WHERE id IN (SELECT rowid FROM search_document_fts WHERE search_document_fts MATCH ?))") shouldBe true
  }

  test("Term groups are joined with AND, alternatives with OR, and exclusions are negated") {

    /**
     * Setup:
     *
     * The text `beach OR -lake "golden gate"`: two alternatives, one excluded, and a phrase.
     *
     * Assertions:
     *
     * Alternatives are OR-ed with the excluded one negated, groups are AND-ed, each term's document source is built once at the
     * head of the statement, and each term binds one query string.
     */
    for ((engine, dialect) <- engines) {
      val sql = countSql(dialect, textQuery("""beach OR -lake "golden gate""""))

      withClue(s"$engine: $sql") {
        sql.contains(
          "(asset0.id IN (SELECT asset_id FROM text_0_0_document)) OR " +
            "(NOT (asset0.id IN (SELECT asset_id FROM text_0_1_document)))") shouldBe true
        sql.contains("AND (asset0.id IN (SELECT asset_id FROM text_1_0_document))") shouldBe true
        // Each source is built once, at the head of the statement
        "FROM search_document ".r.findAllIn(sql).size shouldBe 3
        // the engine's query string per term, then the repository and the pipeline flag
        placeholders(sql) shouldBe 5
      }
    }
  }

  test("A term binds one engine-specific query string and treats its last word as a prefix unless quoted") {

    /**
     * Setup:
     *
     * The text `beach IMG_12 "golden gate" -"lake"`: a word, a file-name-like word, a phrase and an excluded phrase.
     *
     * Assertions:
     *
     * Each term binds one string in the engine's full-text syntax, with a prefix match on the last word of a word term and none
     * on a phrase.
     *
     * Edge cases:
     *
     * `IMG_12` splits into two adjacent words, and the excluded term is bound like any other: its negation lives in the SQL.
     */
    val text = """beach IMG_12 "golden gate" -"lake""""

    textBinds(PostgresSearchDialect, text) shouldBe List("beach:*", "img <-> 12:*", "golden <-> gate", "lake")
    textBinds(SqliteSearchDialect, text) shouldBe List("\"beach\" *", "\"img 12\" *", "\"golden gate\"", "\"lake\"")
  }

  test("A camelCase term binds one query string with both readings joined by OR") {

    /**
     * Setup:
     *
     * The text `McDonald "LaGuardia airport"`: a camelCase word and a phrase that starts with one.
     *
     * Assertions:
     *
     * Each term binds one string that ORs the split reading with the joined one, the word with its prefix match.
     */
    val text = """McDonald "LaGuardia airport""""

    textBinds(PostgresSearchDialect, text) shouldBe
      List("mc <-> donald:* | mcdonald:*", "la <-> guardia <-> airport | laguardia <-> airport")
    textBinds(SqliteSearchDialect, text) shouldBe
      List("\"mc donald\" * OR \"mcdonald\" *", "\"la guardia airport\" OR \"laguardia airport\"")
  }

  test("Text without a usable term adds no filter") {

    /**
     * Setup:
     *
     * Text made only of an operator, punctuation and a dangling `OR`.
     *
     * Assertions:
     *
     * The matching relation reads no search document on either engine.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      matchingSql(dialect, new SearchQuery(text = Some("- !!! OR"))).contains("search_document") shouldBe false
    }
  }

  test("A term matches any resolved name source or the Search document, with one parameter per ID set") {

    /**
     * Setup:
     *
     * The text "alice" resolved to a Preset, an album, two people, three folders, a category and a Location.
     *
     * Assertions:
     *
     * The term ORs one membership test per source in declaration order, each a CTE except the folder, which is the asset's own
     * column, tested two-valued (not NULL first). The person CTE reads faces by person ID, and each ID set is bound as one
     * parameter.
     */
    val ids = Map(
      SearchSource.Preset -> Set("v1"),
      SearchSource.Album -> Set("a1"),
      SearchSource.Person -> Set("p1", "p2"),
      SearchSource.Folder -> Set("f1", "f2", "f3"),
      SearchSource.Category -> Set("l2"),
      SearchSource.Location -> Set("l1")
    )

    for ((engine, dialect) <- engines) {
      val sql = countSql(dialect, textQuery("alice", ids))
      val inSet = if (dialect == PostgresSearchDialect) raw"= ANY\(\?\)" else raw"IN \(SELECT value FROM json_each\(\?\)\)"
      def in(source: String) = raw"\(asset0\.id IN \(SELECT asset_id FROM text_0_0_$source\)\)"

      withClue(s"$engine: $sql") {
        // Person, Location, Category (as its Locations), folder, album, Preset, document
        (raw"${in("person")}\)* OR ${in("location")}\)* OR ${in("category")}\)* OR \(asset0\.folder_id IS NOT NULL AND \(?asset0\.folder_id $inSet\)* OR " +
          raw"${in("album")}\)* OR ${in("preset")}\)* OR ${in("document")}").r.findFirstIn(sql).isDefined shouldBe true
        raw"text_0_0_person \(asset_id\) AS MATERIALIZED \(SELECT face\d\.asset_id AS \w+ FROM face face\d WHERE \(?face\d\.person_id $inSet".r
          .findFirstIn(sql)
          .isDefined shouldBe true
        sql.contains("text_0_0_folder") shouldBe false
        // one parameter per ID set, the document's query string, then the repository and the pipeline flag
        placeholders(sql) shouldBe 9
      }
    }
  }

  test("A single excluded term uses an anti-join for each source") {

    /**
     * Setup:
     *
     * The text `-alice` resolved to one person, rendered as an exact count on each engine.
     *
     * Assertions:
     *
     * Each of the term's sources, the person and the document, is AND-ed as an anti-join: `NOT EXISTS` on PostgreSQL and `NOT IN`
     * on SQLite.
     */
    val postgres = countSql(PostgresSearchDialect, textQuery("-alice", Map(SearchSource.Person -> Set("p1"))))
    val sqlite = countSql(SqliteSearchDialect, textQuery("-alice", Map(SearchSource.Person -> Set("p1"))))

    withClue(postgres) {
      postgres.contains(
        "(NOT EXISTS (SELECT 1 FROM text_0_0_person WHERE text_0_0_person.asset_id = asset0.id)) AND " +
          "(NOT EXISTS (SELECT 1 FROM text_0_0_document WHERE text_0_0_document.asset_id = asset0.id))") shouldBe true
    }
    withClue(sqlite) {
      sqlite.contains(
        "(asset0.id NOT IN (SELECT asset_id FROM text_0_0_person)) AND " +
          "(asset0.id NOT IN (SELECT asset_id FROM text_0_0_document))") shouldBe true
    }
  }

  test("The text probe uses one branch per positive group, reads one row past the limit, and scopes documents to the Library") {

    /**
     * Setup:
     *
     * The text `alice OR bob beach -lake` with every term resolved to one person, probed with a limit of 10 on both engines.
     *
     * Assertions:
     *
     * The probe has one branch per positive group, each reading one row past the limit. Every document source is scoped to the
     * repository; a person source is not, since its person was resolved from the repository's names. Every placeholder is bound.
     *
     * Edge cases:
     *
     * Text of an exclusion alone has no probe.
     */
    for ((engine, dialect) <- engines) {
      val text = resolved("alice OR bob beach -lake", Map(SearchSource.Person -> Set("p1"))).get
      val statement = SearchQueries.textProbe(dialect, text, "repo-1", 10).get
      val sql = statement.toString.replaceAll("\\s+", " ").trim

      withClue(s"$engine: $sql") {
        // The first two groups are positive; the excluded term has no hits to read
        "SELECT \\d+ AS grp, hits\\.\\* FROM \\(".r.findAllIn(sql).toList shouldBe
          List("SELECT 0 AS grp, hits.* FROM (", "SELECT 1 AS grp, hits.* FROM (")
        "LIMIT 11\\) AS hits".r.findAllIn(sql).size shouldBe 2
        // alice, bob and beach, each through its person and its document; only the document names the repository
        "FROM face face\\d+ WHERE face\\d+\\.person_id".r.findAllIn(sql).size shouldBe 3
        sql.contains("face0.repository_id") shouldBe false
        "search_document\\d+\\.repository_id = \\?".r.findAllIn(sql).size shouldBe 3
        sql.count(_ == '?') shouldBe binds(statement)
      }

      SearchQueries.textProbe(dialect, resolved("-lake").get, "repo-1", 10) shouldBe None
    }
  }

  test("A selective text search starts from candidate IDs and tests the remaining terms against each asset") {

    /**
     * Setup:
     *
     * The text `alice beach -lake` resolved to one person, with a hand-made probe outcome: alice's group complete, beach too
     * broad, two candidate assets. Sorted by Relevance.
     *
     * Assertions:
     *
     * The count builds no text CTE: it filters by the candidates and tests beach and lake as correlated `EXISTS` probes on the
     * asset's row, lake negated. The flat page scores the Relevance of alice and beach as a `CASE` over their sources' probes.
     */
    for ((engine, dialect) <- engines) {
      val text = resolved("alice beach -lake", Map(SearchSource.Person -> Set("p1"))).get
      // The probe found alice complete and beach too broad; an exclusion is never complete
      val selective = text.copy(
        groups = text.groups.zipWithIndex.map((group, index) => group.copy(isComplete = index == 0)),
        candidates = Some(Set("a1", "a2")))
      val query = new SearchQuery(
        text = Some("alice beach -lake"),
        resolvedText = Some(selective),
        rpp = 50,
        searchSort = List(SearchSort.Relevance))
      val count = countSql(dialect, query)
      val page = flatSql(dialect, query)
      val candidates =
        if (dialect == PostgresSearchDialect) "asset0.id = ANY(?)" else "asset0.id IN (SELECT value FROM json_each(?))"
      val probe =
        "EXISTS \\(SELECT (face|search_document)\\d+\\.asset_id AS \\w+ FROM (face|search_document) \\w+ WHERE \\(*\\w+\\.asset_id = asset0\\.id"

      withClue(s"$engine: $count") {
        count.contains("text_") shouldBe false
        count.contains(candidates) shouldBe true
        // beach and lake, each through its person and its document; the candidates stand for alice, and lake is in none of its
        // sources
        probe.r.findAllIn(count).size shouldBe 4
        "\\(NOT \\(EXISTS \\(SELECT".r.findAllIn(count).size shouldBe 2
      }
      withClue(s"$engine: $page") {
        "CASE WHEN \\(EXISTS \\(SELECT face".r.findAllIn(page).size shouldBe 2
      }
    }
  }

  test("Text searches require name resolution before querying the Search document") {

    /**
     * Setup:
     *
     * A query with the text "beach" but no resolved text.
     *
     * Assertions:
     *
     * Rendering it fails with an `IllegalStateException` on both engines.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      intercept[IllegalStateException](matchingSql(dialect, new SearchQuery(text = Some("beach"))))
    }
  }

  test("An album filter is a semi-join over the album memberships that binds its album IDs as one set") {

    /**
     * Setup:
     *
     * A filter of one album rendered on PostgreSQL.
     *
     * Assertions:
     *
     * The filter reads the album memberships, with its album IDs bound as one parameter.
     */
    val albums = matchingSql(PostgresSearchDialect, new SearchQuery(albumIds = Set("a1")))

    withClue(albums) {
      albums.contains("FROM album_asset album_asset1") shouldBe true
      albums.contains("album_asset1.album_id = ANY(?)") shouldBe true
    }
  }

  test("Leaving out what a Stack hides is an anti-join on PostgreSQL, and on SQLite a lookup for a hidden match alone") {

    /**
     * Setup:
     *
     * A search of an album in Browse, which can find a hidden asset without its primary, rendered for each engine.
     *
     * Assertions:
     *
     * Both look for a match with the ID of the primary. SQLite tests first whether the asset names one. PostgreSQL has no such
     * test, whose OR would make a hashed SubPlan of the anti-join.
     */
    val query = new SearchQuery(params = Map(FieldConst.Asset.IS_RECYCLED -> false), albumIds = Set("a1"))

    for ((name, engine) <- engines) {
      val sql = matchingSql(engine, query)
      withClue(s"$name: $sql") {
        (sql should include).regex(raw"NOT \(?EXISTS \(SELECT .*asset1\.id = asset0\.stack_primary_id")
        sql.contains("(asset0.stack_primary_id IS NULL)") shouldBe (engine == SqliteSearchDialect)
      }
    }
  }

  test("Matching all People uses one semi-join per Person and matching any uses one semi-join for the set") {

    /**
     * Setup:
     *
     * Filters of two people and of one person, each matching all and matching any.
     *
     * Assertions:
     *
     * Matching all is one face subquery per person, AND-ed, each binding a set of one; matching any is one subquery binding both
     * people as one set, which it reads the face's own person ID against as each engine binds a set. Neither joins people.
     *
     * Edge cases:
     *
     * With one person the two matches render the same statement.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      def people(ids: Set[String], peopleMatch: PeopleMatch): SearchQuery =
        new SearchQuery(personIds = ids, peopleMatch = peopleMatch)
      // An ID set as each engine binds it
      def idSet(ids: String*): Any = if (dialect == PostgresSearchDialect) ids.toSet else ujson.write(ids)
      def faceSubqueries(sql: String): Int =
        "asset0\\.id IN \\(SELECT face\\d+\\.asset_id AS res FROM face face\\d+ ".r.findAllIn(sql).size

      val all = matchingSql(dialect, people(Set("p1", "p2"), PeopleMatch.All))
      withClue(all) {
        faceSubqueries(all) shouldBe 2
        all should include(") AND (asset0.id IN (SELECT face")
        all.contains("JOIN person") shouldBe false
        // repository, pipeline flag and one set per person
        placeholders(all) shouldBe 4
      }
      bound(dialect, people(Set("p1", "p2"), PeopleMatch.All)).takeRight(2) shouldBe List(idSet("p1"), idSet("p2"))

      val any = matchingSql(dialect, people(Set("p1", "p2"), PeopleMatch.Any))
      withClue(any) {
        faceSubqueries(any) shouldBe 1
        any should include(
          if (dialect == PostgresSearchDialect) "face1.person_id = ANY(?)"
          else "face1.person_id IN (SELECT value FROM json_each(?))")
        any.contains("JOIN person") shouldBe false
        // repository, pipeline flag and the set
        placeholders(any) shouldBe 3
      }
      bound(dialect, people(Set("p1", "p2"), PeopleMatch.Any)).last shouldBe idSet("p1", "p2")

      matchingSql(dialect, people(Set("p1"), PeopleMatch.All)) shouldBe matchingSql(dialect, people(Set("p1"), PeopleMatch.Any))
    }
  }

  test("A Date Taken range compares the capture-day expression of the engine's index with bound days") {

    /**
     * Setup:
     *
     * A Date Taken range of June 2024, one open at its start and one open at its end.
     *
     * Assertions:
     *
     * The relation compares the capture-day expression exactly as `asset_search_date_taken` indexes it with both days,
     * inclusively, each bound. A row without a capture time fails either comparison, since its day is NULL.
     *
     * Edge cases:
     *
     * A range open at one end renders the other end's comparison alone.
     */
    val first = LocalDate.parse("2024-06-01")
    val last = LocalDate.parse("2024-06-30")

    for ((engine, dialect) <- engines) withClue(engine) {
      val day = if (dialect == PostgresSearchDialect) "asset0.original_created_at::date" else "date(asset0.original_created_at)"
      def taken(from: Option[LocalDate], to: Option[LocalDate]): SearchQuery =
        new SearchQuery(takenRange = Some(DateRange(from, to)))

      val june = matchingSql(dialect, taken(Some(first), Some(last)))
      withClue(june) {
        june should include(s"$day >= ?")
        june should include(s"$day <= ?")
        june.contains("IS NULL") shouldBe false
        // repository, pipeline flag and the two days
        placeholders(june) shouldBe 4
      }
      bound(dialect, taken(Some(first), Some(last))).takeRight(2) shouldBe List(first, last)

      val openStart = matchingSql(dialect, taken(None, Some(last)))
      withClue(openStart) {
        openStart should include(s"$day <= ?")
        openStart.contains(">=") shouldBe false
      }
      bound(dialect, taken(None, Some(last))).last shouldBe last

      val openEnd = matchingSql(dialect, taken(Some(first), None))
      withClue(openEnd) {
        openEnd should include(s"$day >= ?")
        openEnd.contains("<=") shouldBe false
      }
      bound(dialect, taken(Some(first), None)).last shouldBe first
    }
  }

  test("A Date Imported range is half-open and uses day boundaries in the server's time zone") {

    /**
     * Setup:
     *
     * A server in New York. Date Imported ranges of 1 to 2 June 2024, open at either end, and of 10 March 2024 alone, the day New
     * York's clocks go forward.
     *
     * Assertions:
     *
     * The relation compares the bare import time column, so `asset_search_created` can seek: from the instant the first day
     * begins in New York to before the instant the day after the last begins, both bound as instants.
     *
     * Edge cases:
     *
     * An open range renders the other end alone. The day the clocks go forward is 23 hours long.
     */
    def imported(from: Option[String], to: Option[String]): SearchQuery =
      new SearchQuery(importedRange = Some(DateRange(from.map(LocalDate.parse), to.map(LocalDate.parse))))
    def instants(values: List[Any]): List[Instant] = values.collect { case instant: OffsetDateTime => instant.toInstant }

    withJvmTimeZone("America/New_York") {
      for ((engine, dialect) <- engines) withClue(engine) {
        val twoDays = matchingSql(dialect, imported(Some("2024-06-01"), Some("2024-06-02")))
        withClue(twoDays) {
          twoDays should include("asset0.created_at >= ?")
          twoDays should include("asset0.created_at < ?")
          twoDays.contains("date(") shouldBe false
          twoDays.contains("::date") shouldBe false
          // repository, pipeline flag and the two instants
          placeholders(twoDays) shouldBe 4
        }
        // New York is four hours behind UTC in June
        instants(bound(dialect, imported(Some("2024-06-01"), Some("2024-06-02")))) shouldBe
          List(Instant.parse("2024-06-01T04:00:00Z"), Instant.parse("2024-06-03T04:00:00Z"))

        val openStart = matchingSql(dialect, imported(None, Some("2024-06-02")))
        withClue(openStart) {
          openStart should include("asset0.created_at < ?")
          openStart.contains(">=") shouldBe false
        }

        val openEnd = matchingSql(dialect, imported(Some("2024-06-01"), None))
        withClue(openEnd) {
          openEnd should include("asset0.created_at >= ?")
          openEnd.contains("<") shouldBe false
        }

        // Five hours behind UTC when the day begins, four when the next one does
        instants(bound(dialect, imported(Some("2024-03-10"), Some("2024-03-10")))) shouldBe
          List(Instant.parse("2024-03-10T05:00:00Z"), Instant.parse("2024-03-11T04:00:00Z"))
      }
    }
  }

  test("Location and bounding-box filters are semi-joins that bind their values") {

    /**
     * Setup:
     *
     * A filter of two Locations rendered on SQLite, a bounding box around Paris rendered on PostgreSQL, and a box across the
     * antimeridian rendered on SQLite.
     *
     * Assertions:
     *
     * The Location filter is a semi-join over the memberships, its ID set bound as one parameter. The box is one semi-join over
     * the union of the assets with their own point in the box and the pointless members of a repository's Location pinned in it,
     * the repository and every edge bound.
     *
     * Edge cases:
     *
     * A box across the antimeridian turns the longitude range into two open-ended halves.
     */
    val byLocation = matchingSql(SqliteSearchDialect, new SearchQuery(locationIds = Set("l1", "l2")))
    withClue(byLocation) {
      byLocation.contains("asset0.id IN (SELECT") shouldBe true
      byLocation.contains("FROM location_asset location_asset1") shouldBe true
      byLocation.contains("location_asset1.location_id IN (SELECT value FROM json_each(?))") shouldBe true
      // repository, pipeline flag and the ID set
      placeholders(byLocation) shouldBe 3
    }

    val inView = new SearchQuery(params = Map("is_recycled" -> false), bbox = Some(BoundingBox(48.0, 2.0, 49.0, 3.0)))
    val box = matchingSql(PostgresSearchDialect, inView)
    withClue(box) {
      // The located branch repeats the repository and the view's flags, which lead the index of the located assets
      box.contains(
        "(asset0.id IN (SELECT asset0.id AS res FROM asset asset0 WHERE ((asset0.repository_id = ?) AND " +
          "(asset0.is_pipeline_processed = ?)) AND asset0.is_recycled = ? AND " +
          "(asset0.latitude BETWEEN ? AND ? AND asset0.longitude BETWEEN ? AND ?) UNION ALL SELECT") shouldBe true
      box.contains("FROM location_asset location_asset0 JOIN location location1 ON") shouldBe true
      box.contains(
        "((location1.repository_id = ?) AND (location1.latitude BETWEEN ? AND ? AND location1.longitude BETWEEN ? AND ?)) AND " +
          "(asset2.latitude IS NULL)") shouldBe true
      box.contains(" OR ") shouldBe false
      // repository, pipeline flag and recycled flag, twice; four edges for the asset, the Location's repository and four for its pin
      placeholders(box) shouldBe 15
    }

    val across = matchingSql(SqliteSearchDialect, new SearchQuery(bbox = Some(BoundingBox(-1.0, 179.0, 1.0, -179.0))))
    withClue(across) {
      across.contains("(asset0.longitude >= ? OR asset0.longitude <= ?)") shouldBe true
      across.contains("BETWEEN ? AND ? AND (") shouldBe true
    }
  }

  test("A count uses one aggregate and a capped count reads one row past the cap") {

    /**
     * Setup:
     *
     * The text "beach" with a recycled flag, a Location filter and a cap of 2, rendered as an exact and a capped count.
     *
     * Assertions:
     *
     * Both are one `count(*)` over the matching relation after the text's CTE, with every filter and no ordering; only the capped
     * one has a limit, one past its cap.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val query = textQuery("beach", params = Map("is_recycled" -> false), locationIds = Set("l1"), totalCap = 2)
      val exact = SearchQueries.count(dialect, query, "repo-1").toString.replaceAll("\\s+", " ").trim
      val capped = SearchQueries.cappedCount(dialect, query, "repo-1").toString.replaceAll("\\s+", " ").trim

      for (sql <- List(exact, capped)) withClue(sql) {
        sql.contains(") SELECT count(*) FROM (SELECT asset0.id AS ") shouldBe true
        sql.contains("FROM asset asset0") shouldBe true
        sql.contains("asset0.is_recycled = ?") shouldBe true
        sql.contains("location_asset") shouldBe true
        sql.contains("ORDER BY") shouldBe false
      }
      exact.contains("LIMIT") shouldBe false
      capped.endsWith("LIMIT 3) AS m") shouldBe true
    }
  }

  test("The Triage summary counts each to-do in one pass over matching assets") {

    /**
     * Setup:
     *
     * The triage view, rendered as the statement that counts it and each of its Triage subsets.
     *
     * Assertions:
     *
     * It reads the matching relation once, giving each match its mask of Triage to-dos: a `CASE` per Triage subset, in the
     * to-dos' order, adding the subset's bit when the subset's own filter holds (the folder or the root folder's,
     * `location_asset`, an unnamed person's Face, the capture time). It then counts the matches of each mask, grouped by it, with
     * no ordering or limit. The people filter is correlated with the match: its own Faces in its Library, each Face's person
     * tested by its ID and its Library, so a plan that reads the people apart from the match reads the Library's alone.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
      val sql = SearchQueries.todoCounts(dialect, triage, "repo-1").toString.replaceAll("\\s+", " ").trim

      withClue(sql) {
        "FROM asset ".r.findAllIn(sql).size shouldBe 1
        "CASE WHEN ".r.findAllIn(sql).size shouldBe TriageSubset.values.length
        val bits = TriageSubset.values.toList.map(subset => sql.indexOf(s"THEN ${subset.bit} ELSE 0 END"))
        bits.forall(_ > 0) shouldBe true
        bits shouldBe bits.sorted
        sql.contains("(asset0.folder_id IS NULL) OR (asset0.folder_id IN (SELECT repository1.root_folder_id ") shouldBe true
        sql.contains("NOT EXISTS (SELECT location_asset1.asset_id ") shouldBe true
        sql.contains("EXISTS (SELECT face1.asset_id AS res FROM face face1 WHERE ") shouldBe true
        sql.contains("(face1.asset_id = asset0.id) AND (face1.repository_id = ?)") shouldBe true
        sql.contains("EXISTS (SELECT person2.id AS res FROM person person2 WHERE ") shouldBe true
        sql.contains("(person2.id = face1.person_id)") shouldBe true
        sql.contains("(person2.repository_id = ?)") shouldBe true
        sql.contains(" IN (SELECT face1.") shouldBe false
        sql.contains("CASE WHEN (asset0.original_created_at IS NULL) THEN ") shouldBe true
        sql.contains("COUNT(1)") shouldBe true
        sql.contains("GROUP BY") shouldBe true
        sql.contains("ORDER BY") shouldBe false
        sql.contains("LIMIT") shouldBe false
      }
    }
  }

  test("TODO rows use one pass over requested matching assets and return each asset's to-do mask") {

    /**
     * Setup:
     *
     * The triage view and three asset IDs, rendered as the statement that reads each of those assets' Triage to-dos.
     *
     * Assertions:
     *
     * It reads the matching relation once, narrowed to the IDs bound as one set, and selects each match's ID and its mask of
     * Triage to-dos: the summary's `CASE` per Triage subset, in the to-dos' order. It counts, groups, orders and limits nothing.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val triage = new SearchQuery(params = SearchQuery.TRIAGE_VIEW)
      val sql = SearchQueries.todoMasks(dialect, triage, "repo-1", Set("a1", "a2", "a3")).toString.replaceAll("\\s+", " ").trim

      withClue(sql) {
        sql should startWith("SELECT asset0.id AS res_0, (CASE WHEN ")
        "FROM asset ".r.findAllIn(sql).size shouldBe 1
        val inSet =
          if (dialect == PostgresSearchDialect) "asset0.id = ANY(?)" else "asset0.id IN (SELECT value FROM json_each(?))"
        sql.contains(inSet) shouldBe true
        "CASE WHEN ".r.findAllIn(sql).size shouldBe TriageSubset.values.length
        val bits = TriageSubset.values.toList.map(subset => sql.indexOf(s"THEN ${subset.bit} ELSE 0 END"))
        bits.forall(_ > 0) shouldBe true
        bits shouldBe bits.sorted
        for (absent <- List("COUNT(", "GROUP BY", "ORDER BY", "LIMIT")) withClue(absent)(sql.contains(absent) shouldBe false)
      }
    }
  }

  test("The query reads all matching IDs without counting, sorting, or limiting them") {

    /**
     * Setup:
     *
     * The text "beach" with a recycled flag, a Location filter and a cap of 2, rendered as the statement that reads the ID of
     * every match.
     *
     * Assertions:
     *
     * It selects the asset's ID alone from the matching relation, after the text's CTE and with every filter. It counts nothing
     * and has neither an ordering nor a limit: the cap of a search's total plays no part.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val query = textQuery("beach", params = Map("is_recycled" -> false), locationIds = Set("l1"), totalCap = 2)
      val ids = SearchQueries.allIds(dialect, query, "repo-1").toString.replaceAll("\\s+", " ").trim

      withClue(ids) {
        ids.contains(") SELECT asset0.id AS res FROM asset asset0 WHERE ") shouldBe true
        ids.contains("asset0.is_recycled = ?") shouldBe true
        ids.contains("location_asset") shouldBe true
        ids.contains("count(") shouldBe false
        ids.contains("ORDER BY") shouldBe false
        ids.contains("LIMIT") shouldBe false
      }
    }
  }

  test("A search binds all Exclusions as one set in one predicate") {

    /**
     * Setup:
     *
     * The text "beach" with a recycled flag and a Location filter, leaving out no asset, two assets and 5,000, each rendered as
     * the exact count and as the statement that reads the ID of every match.
     *
     * Assertions:
     *
     * Leaving assets out adds one AND-ed predicate on the asset's own ID to each statement, negating membership in the set, which
     * is bound as one value. The statement is otherwise that of the search that leaves none out, every other filter with it.
     *
     * Edge cases:
     *
     * The statement for 5,000 assets is the one for two, and a search that leaves none out has no such predicate.
     */
    def leavingOut(ids: Set[String]): SearchQuery =
      textQuery("beach", params = Map("is_recycled" -> false), locationIds = Set("l1"), exceptIds = ids)

    for ((engine, dialect) <- engines) {
      val (predicate, boundSet) =
        if (dialect == PostgresSearchDialect) (" AND (NOT asset0.id = ANY(?))", Set("a1", "a2"))
        else (" AND (NOT asset0.id IN (SELECT value FROM json_each(?)))", """["a1","a2"]""")

      for ((statement, render) <- List("count" -> SearchQueries.count, "IDs" -> SearchQueries.allIds))
        withClue(s"$engine, $statement: ") {
          def rendered(ids: Set[String]): SqlStr = render(dialect, leavingOut(ids), "repo-1")
          def sql(ids: Set[String]): String = rendered(ids).toString.replaceAll("\\s+", " ").trim

          val exceptTwo = sql(Set("a1", "a2"))
          withClue(exceptTwo) {
            exceptTwo should include(predicate)
            exceptTwo.patch(exceptTwo.indexOf(predicate), "", predicate.length) shouldBe sql(Set())
          }
          bound(rendered(Set("a1", "a2"))).diff(bound(rendered(Set()))) shouldBe List(boundSet)
          sql((1 to 5000).map(n => s"a$n").toSet) shouldBe exceptTwo
        }
    }
  }

  test("Folder and column filters bind their values") {

    /**
     * Setup:
     *
     * A recycled-flag filter and a filter of two folders, rendered on SQLite.
     *
     * Assertions:
     *
     * Both are bound predicates on the asset's own columns, the folder set bound as one JSON parameter.
     */
    val query = new SearchQuery(params = Map("is_recycled" -> false), folderIds = Set("f1", "f2"))
    val sql = matchingSql(SqliteSearchDialect, query)

    withClue(sql) {
      sql.contains("asset0.is_recycled = ?") shouldBe true
      sql.contains("asset0.folder_id IN (SELECT value FROM json_each(?))") shouldBe true
      // repository, pipeline flag, the recycled flag and the folder set
      placeholders(sql) shouldBe 4
    }
  }

  test("A grouped page guards null slices and uses day counts that the index can serve") {

    /**
     * Setup:
     *
     * A 50-row page grouped by Date Taken with a recycled flag and a folder, over every combination that changes its shape:
     * engine, group direction, first page or continuation from a dated or undated anchor, and a sort by the grouping column or
     * another.
     *
     * Assertions:
     *
     * The undated slice and its guard appear only when a continuation from a dated anchor can run into undated assets sorted
     * after it. The day counts are separate dated and undated queries joined to the page null-safely, no null ordering is spelled
     * out, only a first page counts the total (capped one past 10,000), and every placeholder is bound.
     *
     * Edge cases:
     *
     * An undated anchor sorted by capture time continues within or past the undated group, by where the engine puts nulls.
     */
    for {
      (engine, dialect) <- engines
      direction <- SortDirection.values.toList
      position <- List("first", "dated", "undated")
      field <- List("original_created_at", "filename")
    } {
      val day = if (engine == "sqlite") "date(asset0.original_created_at)" else "asset0.original_created_at::date"
      val cursor = Option.when(position != "first")(
        SearchCursor(
          key = Option.when(position == "dated")("2026-09-06"),
          groupId = None,
          sortValue = if (field == "original_created_at") SortValue.Null else SortValue.Text("image.jpg"),
          id = "id",
          scope = "scope"
        ))
      val query = new SearchQuery(
        params = Map("is_recycled" -> false),
        rpp = 50,
        folderIds = Set("folder"),
        searchSort = List(SearchSort(field, SortDirection.ASC)),
        grouping = Some(SearchGrouping(GroupBy.DateTaken, direction)),
        cursor = cursor
      )
      val statement = SearchQueries.grouped(dialect, query, "repo-1")
      val text = statement.toString.replaceAll("\\s+", " ").trim
      // Where this engine puts nulls for the grouping direction: leading nulls need no second slice
      val leads = if (engine == "sqlite") direction == SortDirection.ASC else direction == SortDirection.DESC

      withClue(s"$engine/$direction/$position/$field: $text") {
        text.contains("undated (id, day, sort_value, second_sort_value) AS MATERIALIZED") shouldBe (position == "dated" && !leads)
        text.contains(
          "LIMIT CASE WHEN (SELECT count(*) FROM dated) > 50 THEN 0 ELSE 51 END") shouldBe (position == "dated" && !leads)
        text.contains("FROM page WHERE day IS NOT NULL") shouldBe true
        text.contains("FROM page WHERE day IS NULL") shouldBe true
        text.contains("OR (d.day IS NULL AND p.day IS NULL)") shouldBe true
        text.contains("NULLS FIRST") shouldBe false
        text.contains("NULLS LAST") shouldBe false
        text.contains("total AS MATERIALIZED") shouldBe (position == "first")
        text.contains("LIMIT 10001) AS m)") shouldBe (position == "first")
        text.count(_ == '?') shouldBe binds(statement)

        if (position == "undated" && field == "original_created_at") {
          val after = if (leads) s"($day IS NOT NULL OR asset0.id > ?)" else s"$day IS NULL AND asset0.id > ?"
          text.contains(after) shouldBe true
        }
      }
    }
  }

  test("A grouped slice uses day-index order and hints SQLite away from an unrelated sort index") {

    /**
     * Setup:
     *
     * A 50-row page grouped by Date Taken descending, sorted by file name or by capture time.
     *
     * Assertions:
     *
     * The slice orders by the engine's day index expression, then the sort, then the ID. On SQLite a file name sort term carries
     * the unary `+` that keeps the planner off its index; a capture time sort does not.
     */
    def slice(dialect: SearchDialect, field: String): String =
      val query = new SearchQuery(
        rpp = 50,
        searchSort = List(SearchSort(field, SortDirection.ASC)),
        grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC)))
      SearchQueries.grouped(dialect, query, "repo-1").toString.replaceAll("\\s+", " ")

    // The ID is always the last, deterministic term
    slice(PostgresSearchDialect, "filename").contains(
      "ORDER BY asset0.original_created_at::date DESC, asset0.filename_sort ASC, asset0.id ASC LIMIT 51") shouldBe true

    // Kept off a non-grouping sort term's index, SQLite stays on the day index
    slice(SqliteSearchDialect, "filename").contains(
      "ORDER BY date(asset0.original_created_at) DESC, +asset0.filename_sort ASC, asset0.id ASC LIMIT 51") shouldBe true
    slice(SqliteSearchDialect, "original_created_at").contains(
      "ORDER BY date(asset0.original_created_at) DESC, asset0.original_created_at ASC, asset0.id ASC LIMIT 51") shouldBe true
  }

  test("The cursor's day has an additional inclusive bound so the day index can seek to it") {

    /**
     * Setup:
     *
     * A PostgreSQL continuation of a page grouped by Date Taken descending and sorted by file name, from an anchor on 2026-09-06.
     *
     * Assertions:
     *
     * Besides the comparison that continues after the anchor, the day carries an inclusive upper bound the day index can seek to.
     */
    val query = new SearchQuery(
      rpp = 50,
      searchSort = List(SearchSort("filename", SortDirection.ASC)),
      grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC)),
      cursor = Some(SearchCursor(Some("2026-09-06"), None, SortValue.Text("image.jpg"), "id-1", "scope"))
    )
    val text = SearchQueries.grouped(PostgresSearchDialect, query, "repo-1").toString.replaceAll("\\s+", " ")

    withClue(text) {
      text.contains("asset0.original_created_at::date <= ?") shouldBe true
      text.contains(
        "(asset0.original_created_at::date < ? OR (asset0.filename_sort > ? OR (asset0.filename_sort = ? AND asset0.id > ?)))") shouldBe true
    }
  }

  test("Every branch of a grouped page uses the same matching relation for rows and counts") {

    /**
     * Setup:
     *
     * A first SQLite page for "beach" with a recycled flag, grouped by Date Taken and sorted by file name.
     *
     * Assertions:
     *
     * The text is matched once, and the candidate slice, both day-count probes and the overall count apply the same predicates
     * through the one CTE of the term's document source, each to the asset and to the primary of the Stack that hides it.
     */
    val query = new SearchQuery(
      params = Map("is_recycled" -> false),
      rpp = 50,
      text = Some("beach"),
      resolvedText = resolved("beach"),
      searchSort = List(SearchSort("filename", SortDirection.ASC)),
      grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC))
    )
    val text = SearchQueries.grouped(SqliteSearchDialect, query, "repo-1").toString.replaceAll("\\s+", " ")

    withClue(text) {
      "search_document_fts MATCH \\?".r.findAllIn(text).size shouldBe 1
      "IN \\(SELECT asset_id FROM text_0_0_document\\)".r.findAllIn(text).size shouldBe 8
      "asset0\\.is_recycled = \\?".r.findAllIn(text).size shouldBe 4
    }
  }

  test("A page with picks reads its matches once where the engine would read them all more than once") {

    /**
     * Setup:
     *
     * First pages without picks, with one in a single field and with one in each of two fields, in a list sorted by file name and
     * grouped by Date Taken.
     *
     * Assertions:
     *
     * Without picks, the rows, the total and the counts of the days each read the matches. With picks they are read once, on
     * PostgreSQL only from two fields on. The values of the picks are read once wherever the matches are.
     *
     * Edge cases:
     *
     * A list whose total is not counted, as on a later page, reads the matches for its rows alone and does not hold them all.
     */
    val byName = new SearchQuery(rpp = 50, searchSort = List(SearchSort("filename", SortDirection.ASC)))
    val oneField = Map("field-1" -> Set("preset-1"))
    val twoFields = oneField + ("field-2" -> Set("preset-2"))
    for ((engine, dialect) <- engines; picks <- List(Map.empty, oneField, twoFields)) {
      val flat = byName.copy(fieldValues = picks)
      val byDay = flat.copy(grouping = Some(SearchGrouping(GroupBy.DateTaken)))
      val readsOnce = picks.size > (if (engine == "postgres") 1 else 0)
      for ((sql, reads) <- List(flatSql(dialect, flat) -> 2, SearchQueries.grouped(dialect, byDay, "repo-1").toString -> 4))
        withClue(s"$engine, ${picks.size} fields: $sql") {
          "FROM asset asset0".r.findAllIn(sql).size shouldBe (if (readsOnce) 1 else reads)
          if (readsOnce) "FROM custom_field_value".r.findAllIn(sql).size shouldBe picks.size
        }
      (flatSql(dialect, flat.withoutTotal) should not).include("scored")
    }
  }

  test("The grouped statement selects the asset columns in row-class order") {

    /**
     * Setup:
     *
     * A PostgreSQL page grouped by Date Taken and sorted by file name.
     *
     * Assertions:
     *
     * The select list is the asset row's columns in declaration order, followed by the day, the sort values and the day total.
     */
    val query = new SearchQuery(
      rpp = 50,
      searchSort = List(SearchSort("filename", SortDirection.ASC)),
      grouping = Some(SearchGrouping(GroupBy.DateTaken, SortDirection.DESC)))
    val text = SearchQueries.grouped(PostgresSearchDialect, query, "repo-1").toString.replaceAll("\\s+", " ")

    val declared = Table.labels(AssetRow).map(Db.config.columnNameMapper).map(name => s"asset.$name").mkString(", ")
    text.contains(
      s"SELECT $declared, p.day AS day, p.sort_value AS sort_value, p.second_sort_value AS second_sort_value, " +
        "d.n AS day_total") shouldBe true
  }

  test("A Location page uses slices for located and unlocated assets, guards the unlocated slice, and binds all parameters") {

    /**
     * Setup:
     *
     * A 50-row page for "beach" grouped by Location with a recycled flag and a folder, over both engines, a first page and
     * continuations from a Location anchor or from the trailing "No location" group, sorted by a nullable timestamp or a text
     * column.
     *
     * Assertions:
     *
     * Until the anchor is in the trailing group, the page has a located slice joining the memberships, the Location and its
     * category, and a guarded unlocated slice. Located rows come first in path order on either engine, group counts are joined
     * null-safely, only a first page counts the total, every branch reads the one text CTE, for the asset and for the primary of
     * its Stack, and every placeholder is bound.
     *
     * Edge cases:
     *
     * A continuation from a located anchor compares its path key, then its Location ID, then the sort.
     */
    for {
      (engine, dialect) <- engines
      position <- List("first", "located", "unlocated")
      field <- List("original_created_at", "filename")
    } {
      val cursor = Option.when(position != "first")(
        SearchCursor(
          key = Option.when(position == "located")("italy\u0001rome"),
          groupId = Option.when(position == "located")("location-1"),
          sortValue = if (field == "original_created_at") SortValue.Null else SortValue.Text("image.jpg"),
          id = "id",
          scope = "scope"
        ))
      val query = new SearchQuery(
        params = Map("is_recycled" -> false),
        rpp = 50,
        folderIds = Set("folder"),
        text = Some("beach"),
        resolvedText = resolved("beach"),
        searchSort = List(SearchSort(field, SortDirection.ASC)),
        grouping = Some(SearchGrouping(GroupBy.Location)),
        cursor = cursor
      )
      val statement = SearchQueries.groupedByLocation(dialect, query, "repo-1")
      val text = statement.toString.replaceAll("\\s+", " ").trim
      val columns = "(id, location_id, path_key, location_name, category_name, sort_value, second_sort_value)"

      withClue(s"$engine/$position/$field: $text") {
        text.contains(s"located $columns AS MATERIALIZED") shouldBe (position != "unlocated")
        text.contains(s"unlocated $columns AS MATERIALIZED") shouldBe (position != "unlocated")
        text.contains("LIMIT CASE WHEN (SELECT count(*) FROM located) > 50 THEN 0 ELSE 51 END") shouldBe (position != "unlocated")
        text.contains(s"candidates $columns AS MATERIALIZED") shouldBe true
        // The group counts join the memberships alone
        text.contains("JOIN location_asset location_asset1 ON") shouldBe true
        text.contains("JOIN location location2 ON") shouldBe (position != "unlocated")
        text.contains("LEFT JOIN location location3 ON") shouldBe (position != "unlocated")
        // The unlocated relation is the matching set less every asset in a Location
        text.contains("(NOT EXISTS (SELECT location_asset1.asset_id") shouldBe true
        // Located rows first, whatever the engine puts nulls, then path order
        text.contains("CASE WHEN c.location_id IS NULL THEN 1 ELSE 0 END, c.path_key ASC, c.location_id ASC") shouldBe true
        text.contains("FROM page WHERE location_id IS NOT NULL") shouldBe true
        text.contains("FROM page WHERE location_id IS NULL") shouldBe true
        text.contains("OR (g.location_id IS NULL AND p.location_id IS NULL)") shouldBe true
        text.contains("NULLS FIRST") shouldBe false
        text.contains("NULLS LAST") shouldBe false
        // The total counts assets, not memberships
        text.contains("total AS MATERIALIZED") shouldBe (position == "first")
        text.count(_ == '?') shouldBe binds(statement)
        "search_document_fts MATCH \\?|tsv @@ to_tsquery\\('simple', \\?\\)".r.findAllIn(text).size shouldBe 1
        "IN \\(SELECT asset_id FROM text_0_0_document\\)".r.findAllIn(text).size shouldBe
          (if (position == "unlocated") 6 else if (position == "first") 10 else 8)

        if (position == "located") {
          val pathKey = java.util.regex.Pattern.quote(pathKeyOf(dialect))
          s"\\($pathKey > \\? OR \\($pathKey = \\? AND \\(location2\\.id > \\? OR \\(location2\\.id = \\? AND ".r
            .findFirstIn(text)
            .isDefined shouldBe true
        }
      }
    }
  }

  test("A located slice orders by path, Location ID, sort value, and asset ID") {

    /**
     * Setup:
     *
     * A 50-row page grouped by Location and sorted by file name descending.
     *
     * Assertions:
     *
     * The located slice orders by the path key, the Location ID, the sort and the ID, and the trailing group by the sort alone.
     * SQLite puts its planner hint on every sort term, since there is no grouping index to protect.
     */
    def slice(dialect: SearchDialect): String =
      val query = new SearchQuery(
        rpp = 50,
        searchSort = List(SearchSort("filename", SortDirection.DESC)),
        grouping = Some(SearchGrouping(GroupBy.Location)))
      SearchQueries.groupedByLocation(dialect, query, "repo-1").toString.replaceAll("\\s+", " ")

    slice(PostgresSearchDialect).contains(
      s"ORDER BY ${pathKeyOf(PostgresSearchDialect)} ASC, location2.id ASC, asset0.filename_sort DESC, asset0.id ASC LIMIT 51") shouldBe
      true
    slice(PostgresSearchDialect).contains("ORDER BY asset0.filename_sort DESC, asset0.id ASC LIMIT CASE") shouldBe true
    slice(SqliteSearchDialect).contains(
      s"ORDER BY ${pathKeyOf(SqliteSearchDialect)} ASC, location2.id ASC, +asset0.filename_sort DESC, asset0.id ASC LIMIT 51") shouldBe
      true
  }

  test("The Location statement selects asset columns in row-class order followed by group columns") {

    /**
     * Setup:
     *
     * A PostgreSQL page grouped by Location and sorted by file name.
     *
     * Assertions:
     *
     * The select list is the asset row's columns in declaration order, followed by the Location, its path, name and category, the
     * sort values and the group total.
     */
    val query = new SearchQuery(
      rpp = 50,
      searchSort = List(SearchSort("filename", SortDirection.ASC)),
      grouping = Some(SearchGrouping(GroupBy.Location)))
    val text = SearchQueries.groupedByLocation(PostgresSearchDialect, query, "repo-1").toString.replaceAll("\\s+", " ")

    val declared = Table.labels(AssetRow).map(Db.config.columnNameMapper).map(name => s"asset.$name").mkString(", ")
    text.contains(
      s"SELECT $declared, p.location_id AS location_id, p.path_key AS path_key, p.location_name AS location_name, " +
        "p.category_name AS category_name, p.sort_value AS sort_value, p.second_sort_value AS second_sort_value, " +
        "g.n AS group_total") shouldBe true
  }

  test("A flat Relevance page scores once with one CASE per scoring group and tests the highest-scoring source first") {

    /**
     * Setup:
     *
     * The text `alice OR bob paris -lake` resolved to a folder and a person, as a flat page sorted by Relevance and by file name.
     *
     * Assertions:
     *
     * Under Relevance each scoring group is one `CASE` (alternatives share it, the exclusion has none) testing its best-scoring
     * source first. The matches are scored once, in `scored`, and the candidates and the page order by the Relevance and capture
     * time it carries.
     *
     * Edge cases:
     *
     * A column sort renders no Relevance.
     */
    val ids = Map(SearchSource.Folder -> Set("f1"), SearchSource.Person -> Set("p1"))
    val text = "alice OR bob paris -lake"

    for ((engine, dialect) <- engines) {
      val sql = flatSql(dialect, textQuery(text, ids, searchSort = List(SearchSort.Relevance), rpp = 50))

      withClue(s"$engine: $sql") {
        "CASE WHEN".r.findAllIn(sql).size shouldBe 2
        "THEN (\\d)".r.findAllMatchIn(sql).map(_.group(1)).mkString shouldBe "552211521"
        "scored \\(id, day, sort_value, second_sort_value\\) AS MATERIALIZED \\(SELECT .*\\(CASE WHEN .* ELSE 0 END \\+ CASE WHEN .* ELSE 0 END\\) AS \\w+, asset0\\.original_created_at AS".r
          .findFirstIn(sql)
          .isDefined shouldBe true
        sql.contains(
          "FROM scored scored0 ORDER BY scored0.sort_value DESC, scored0.second_sort_value DESC NULLS LAST, scored0.id ASC LIMIT 51") shouldBe true
        sql.contains("FROM candidates ORDER BY sort_value DESC, second_sort_value DESC NULLS LAST, id ASC LIMIT 50") shouldBe true
        sql.trim.endsWith("ORDER BY p.sort_value DESC, p.second_sort_value DESC NULLS LAST, p.id ASC") shouldBe true
      }

      val byFilename = List(SearchSort("filename", SortDirection.ASC))
      flatSql(dialect, textQuery(text, ids, searchSort = byFilename, rpp = 50)).contains("CASE WHEN") shouldBe false
    }
  }

  test("A grouped Relevance page scores each match once and uses those scores for sorting and pagination") {

    /**
     * Setup:
     *
     * Continuations of a "beach" page sorted by Relevance and grouped by Date Taken, Location or Sequence, from an anchor with a
     * capture time and from one without.
     *
     * Assertions:
     *
     * The Relevance is computed once per match into a `scored` CTE. The continuation compares the Relevance, then the capture
     * time with undated assets last, then the ID; the slice, the candidates and the page order by the scores. Every placeholder
     * is bound.
     *
     * Edge cases:
     *
     * An anchor without a capture time continues among the undated assets, and a cursor without the capture time is refused.
     */
    for {
      (engine, dialect) <- engines
      by <- GroupBy.values.toList
      second <- List(Some("2026-09-06T10:00:00"), None)
    } {
      // A capture time as the engine reads one: stored text on SQLite, a wall-clock timestamp on PostgreSQL
      val taken = second.fold(SortValue.Null) {
        iso =>
          if (dialect == PostgresSearchDialect) SortValue.LocalTimestamp(LocalDateTime.parse(iso))
          else SortValue.Text(iso.replace('T', ' '))
      }
      // A day's anchor, or one in the trailing "No location" or "No sequence" group
      val cursor = SearchCursor(
        key = Option.when(by == GroupBy.DateTaken)("2026-09-06"),
        groupId = None,
        sortValue = SortValue.Num(1),
        id = "id",
        scope = "scope",
        secondSortValue = Some(taken))
      def page(cursor: SearchCursor): SqlStr =
        val query = new SearchQuery(
          rpp = 50,
          text = Some("beach"),
          resolvedText = resolved("beach"),
          searchSort = List(SearchSort.Relevance),
          grouping = Some(SearchGrouping(by)),
          cursor = Some(cursor)
        )
        by match
          case GroupBy.DateTaken => SearchQueries.grouped(dialect, query, "repo-1")
          case GroupBy.Location => SearchQueries.groupedByLocation(dialect, query, "repo-1")
          case GroupBy.Sequence => SearchQueries.groupedBySequence(dialect, query, "repo-1")
      val statement = page(cursor)
      val text = statement.toString.replaceAll("\\s+", " ").trim
      val scored = "scored\\d+"

      withClue(s"$engine/$by/$second: $text") {
        text.contains("scored (id, day, sort_value, second_sort_value) AS MATERIALIZED (SELECT asset0.id AS ") shouldBe true
        "CASE WHEN \\(asset0".r.findAllIn(text).size shouldBe 1
        // Among the anchor's Relevance an older capture follows it, and so does every asset with none: they are last
        val afterTie =
          if (taken == SortValue.Null) s"\\($scored\\.second_sort_value IS NULL AND $scored\\.id > \\?\\)"
          else
            s"\\($scored\\.second_sort_value < \\? OR $scored\\.second_sort_value IS NULL OR " +
              s"\\($scored\\.second_sort_value = \\? AND $scored\\.id > \\?\\)\\)"
        s"\\($scored\\.sort_value < \\? OR \\($scored\\.sort_value = \\? AND $afterTie\\)\\)".r
          .findFirstIn(text)
          .isDefined shouldBe true
        // The slice orders by the scores; the page orders its candidates by the columns they carry
        s"$scored\\.sort_value DESC, $scored\\.second_sort_value DESC NULLS LAST, $scored\\.id ASC LIMIT".r
          .findFirstIn(text)
          .isDefined shouldBe true
        "(c\\.)?sort_value DESC, (c\\.)?second_sort_value DESC NULLS LAST, (c\\.)?id ASC LIMIT 50".r
          .findFirstIn(text)
          .isDefined shouldBe true
        text.contains("p.sort_value DESC, p.second_sort_value DESC NULLS LAST, p.id ASC") shouldBe true
        text.count(_ == '?') shouldBe binds(statement)
      }

      intercept[SearchCursorException](page(cursor.copy(secondSortValue = None)))
    }
  }

  test("Map cells count plotted points in one window pass and select the newest asset per cell") {

    /**
     * Setup:
     *
     * A query with a recycled flag and a Location filter, rendered as the 0.25-degree cells of a box around Paris.
     *
     * Assertions:
     *
     * The plotted points are the union of the assets' own points in the box and, for an asset without one, the pins in the box of
     * its Locations, both branches carrying the search's filters, for the asset and for the primary of its Stack. One window pass
     * over the gridded points counts and averages each cell and picks its newest asset, undated last, read with its Edit
     * revision. No null ordering is spelled out and every placeholder is bound.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val query = new SearchQuery(params = Map("is_recycled" -> false), locationIds = Set("l1"))
      val statement = SearchQueries.mapCells(dialect, query, "repo-1", BoundingBox(48.0, 2.0, 49.0, 3.0), 0.25)
      val text = statement.toString.replaceAll("\\s+", " ")

      withClue(text) {
        text.contains("WITH points (asset_id, latitude, longitude, taken) AS (") shouldBe true
        text.contains("UNION ALL") shouldBe true
        text.contains(
          "(asset0.latitude IS NOT NULL) AND (asset0.latitude BETWEEN ? AND ? AND asset0.longitude BETWEEN ? AND ?)") shouldBe true
        text.contains("JOIN location_asset location_asset1 ON") shouldBe true
        text.contains("JOIN location location2 ON") shouldBe true
        text.contains("(location2.latitude BETWEEN ? AND ? AND location2.longitude BETWEEN ? AND ?)") shouldBe true
        raw"location_asset\S*\.location_id (= ANY\(\?\)|IN \(SELECT value FROM json_each\(\?\)\))".r
          .findAllIn(text)
          .size shouldBe 4
        text.contains("floor(longitude / ?) AS cell_x, floor(latitude / ?) AS cell_y") shouldBe true
        text.contains("COUNT(*) OVER w AS n, AVG(latitude) OVER w AS latitude, AVG(longitude) OVER w AS longitude") shouldBe true
        text.contains(
          "ROW_NUMBER() OVER (PARTITION BY cell_x, cell_y ORDER BY CASE WHEN taken IS NULL THEN 1 ELSE 0 END, taken DESC, asset_id ASC) AS rn") shouldBe true
        text.contains("WINDOW w AS (PARTITION BY cell_x, cell_y)") shouldBe true
        // The cell's asset is read within the repository
        text.contains(
          "SELECT cells.n, cells.latitude, cells.longitude, cells.asset_id, asset.edit_rev, CASE WHEN asset.external_folder_id IS NOT NULL THEN asset.checksum END FROM cells JOIN asset ON asset.id = cells.asset_id AND asset.repository_id = ? WHERE cells.rn = 1") shouldBe true
        text.contains("NULLS FIRST") shouldBe false
        text.contains("NULLS LAST") shouldBe false
        text.count(_ == '?') shouldBe binds(statement)
      }
    }
  }

  test("Map bounds aggregate the same plotted points over the entire search") {

    /**
     * Setup:
     *
     * The text "beach" with a recycled flag, rendered as the map bounds on both engines.
     *
     * Assertions:
     *
     * The bounds are one min, max and count aggregate over the same plotted points, with no box; both point sources apply the
     * text through the one text CTE, to the asset and to the primary of its Stack.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val query = textQuery("beach", params = Map("is_recycled" -> false))
      val statement = SearchQueries.mapBounds(dialect, query, "repo-1")
      val text = statement.toString.replaceAll("\\s+", " ")

      withClue(text) {
        text.contains(", points (asset_id, latitude, longitude, taken) AS (") shouldBe true
        text.contains("UNION ALL") shouldBe true
        text.contains("SELECT min(latitude), max(latitude), min(longitude), max(longitude), count(*) FROM points") shouldBe true
        text.contains("BETWEEN") shouldBe false
        "FROM search_document ".r.findAllIn(text).size shouldBe 1
        "IN \\(SELECT asset_id FROM text_0_0_document\\)".r.findAllIn(text).size shouldBe 4
        text.count(_ == '?') shouldBe binds(statement)
      }
    }
  }

  test("A single map Locations query joins pins in the map area to assets matching the search") {

    /**
     * Setup:
     *
     * A query with a recycled flag and a folder filter, rendered as the map's Locations in a box across the antimeridian.
     *
     * Assertions:
     *
     * The matching relation is materialized once, and the repository's pinned Locations in the box are joined to their matching
     * members and category and grouped per Location, every placeholder bound.
     *
     * Edge cases:
     *
     * The box across the antimeridian covers the longitudes on both sides of it.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val query = new SearchQuery(params = Map("is_recycled" -> false), folderIds = Set("f1"))
      val statement = SearchQueries.mapLocations(dialect, query, "repo-1", BoundingBox(-1.0, 179.0, 1.0, -179.0))
      val text = statement.toString.replaceAll("\\s+", " ").trim

      withClue(text) {
        // The matching relation is evaluated once, not once per Location
        text.startsWith("WITH matched (id) AS MATERIALIZED (SELECT asset0.id AS ") shouldBe true
        "FROM asset ".r.findAllIn(text).size shouldBe 1
        (text.contains("folder_id = ANY(?)") || text.contains("folder_id IN (SELECT value FROM json_each(?))")) shouldBe true
        text.contains(
          "FROM location JOIN location_asset ON location_asset.location_id = location.id " +
            "JOIN matched ON matched.id = location_asset.asset_id " +
            "LEFT JOIN location AS category ON category.id = location.category_id") shouldBe true
        text.contains("WHERE location.repository_id = ? AND location.kind = ?") shouldBe true
        text.contains("(location.longitude >= ? OR location.longitude <= ?)") shouldBe true
        text.contains("GROUP BY location.id, location.name, category.name, location.latitude, location.longitude") shouldBe true
        text.count(_ == '?') shouldBe binds(statement)
      }
    }
  }

  test("A Location group count starts from the Location's memberships") {

    /**
     * Setup:
     *
     * A 50-row page with a recycled flag, grouped by Location and sorted by file name.
     *
     * Assertions:
     *
     * The group count joins the page Location's own memberships to the asset under the search's predicates, rather than testing
     * every asset's membership with an `IN` subquery.
     */
    for ((engine, dialect) <- engines) withClue(engine) {
      val query = new SearchQuery(
        params = Map("is_recycled" -> false),
        rpp = 50,
        searchSort = List(SearchSort("filename", SortDirection.ASC)),
        grouping = Some(SearchGrouping(GroupBy.Location)))
      val text = SearchQueries.groupedByLocation(dialect, query, "repo-1").toString.replaceAll("\\s+", " ").trim
      val counts = text.substring(text.indexOf("group_counts AS MATERIALIZED"), text.indexOf("UNION ALL SELECT p.location_id"))

      withClue(counts) {
        "FROM asset asset\\d+ JOIN location_asset location_asset\\d+ ON \\(?asset\\d+\\.id = location_asset\\d+\\.asset_id".r
          .findFirstIn(counts)
          .isDefined shouldBe true
        "location_asset\\d+\\.location_id = p\\.location_id".r.findFirstIn(counts).isDefined shouldBe true
        counts.contains("asset0.is_recycled = ?") shouldBe true
        counts.contains("IN (SELECT location_asset") shouldBe false
      }
    }
  }

  /** The matching relation alone, which every statement of a search is a shell over */
  private def matchingSql(engine: SearchDialect, query: SearchQuery): String =
    DbApi.renderSql(SearchQueries.matching(engine, query, "repo-1"), Db.config, engine.dialect)

  /** The exact count's statement, whitespace collapsed: the matching relation with the text's CTEs at its head */
  private def countSql(engine: SearchDialect, query: SearchQuery): String =
    SearchQueries.count(engine, query, "repo-1").toString.replaceAll("\\s+", " ").trim

  /** A flat page's statement, whitespace collapsed */
  private def flatSql(engine: SearchDialect, query: SearchQuery): String =
    SearchQueries.flat(engine, query, "repo-1").toString.replaceAll("\\s+", " ").trim

  /** The engine query strings a Search text binds, in term order: every text value bound other than the repository */
  private def textBinds(engine: SearchDialect, text: String): List[String] =
    bound(SearchQueries.count(engine, textQuery(text), "repo-1")).collect { case value: String if value != "repo-1" => value }

  /** Every value a statement binds, in order */
  /** A Location group's path key as the engine renders it over the located slice's Location and its category */
  private def pathKeyOf(dialect: SearchDialect): String =
    if (dialect == PostgresSearchDialect)
      """((COALESCE(encode(location3.name_sort, 'hex'), '') || encode(location2.name_sort, 'hex')) COLLATE "C")"""
    else "(COALESCE(hex(location3.name_sort), '') || hex(location2.name_sort))"

  private def bound(statement: SqlStr): List[Any] = SqlStr.flatten(statement).interpsIterator.map(_.value).toList

  /** Every value the search's matching relation binds, in order */
  private def bound(engine: SearchDialect, query: SearchQuery): List[Any] =
    def values[Q, R](query: Q)(using queryable: Queryable[Q, R]): List[Any] =
      DbApi.unpackQueryable(query, queryable, Db.config, engine.dialect).interpsIterator.map(_.value).toList

    values(SearchQueries.matching(engine, query, "repo-1"))

  /** A query whose Search text is resolved as a service would hand it to the DAO, every term having matched the given names */
  private def textQuery(
      text: String,
      ids: Map[SearchSource, Set[String]] = Map(),
      params: Map[String, Any] = Map(),
      locationIds: Set[String] = Set(),
      exceptIds: Set[String] = Set(),
      searchSort: List[SearchSort] = Nil,
      rpp: Int = 0,
      totalCap: Int = Const.Search.TOTAL_CAP): SearchQuery =
    new SearchQuery(
      text = Some(text),
      params = params,
      locationIds = locationIds,
      exceptIds = exceptIds,
      searchSort = searchSort,
      rpp = rpp,
      totalCap = totalCap,
      resolvedText = resolved(text, ids)
    )

  /** The Search text with every one of its terms resolved to the given names */
  private def resolved(text: String, ids: Map[SearchSource, Set[String]] = Map()): Option[ResolvedSearchText] =
    SearchText.parse(text).map {
      expression =>
        ResolvedSearchText(
          expression.groups.map(group => ResolvedSearchGroup(group.alternatives.map(ResolvedSearchTerm(_, ids)))))
    }

  private def placeholders(sql: String): Int = sql.count(_ == '?')

  /** How many values the statement actually binds, which has to be exactly how many placeholders it renders */
  private def binds(statement: SqlStr): Int = SqlStr.flatten(statement).interpsIterator.size
}
