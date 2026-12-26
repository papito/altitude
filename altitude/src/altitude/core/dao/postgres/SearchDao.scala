package altitude.core.dao.postgres

import com.typesafe.config.Config

import altitude.core.RequestContext
import altitude.core.dao.sql.Db
import altitude.core.dao.sql.search.PostgresSearchDialect
import altitude.core.dao.sql.search.SearchDialect
import altitude.core.dao.sql.search.SearchQueries
import altitude.core.util.DescribeRanking
import altitude.core.util.SearchQuery

class SearchDao(override val config: Config) extends altitude.core.dao.jdbc.SearchDao(config) with PostgresOverrides:
  override protected val searchDialect: SearchDialect = PostgresSearchDialect

  override def rankingFor(query: SearchQuery, ranking: DescribeRanking): DescribeRanking =
    ranking.copy(throughIndex = !ranksExactly(query))

  // The vector index holds the embeddings of every Library, so a search with few matches, even one with no filter, would read
  // nearly all of it to find them
  private def ranksExactly(query: SearchQuery): Boolean =
    import dialect.*

    val limit = query.describeExactLimit
    val statement = SearchQueries.embeddedCount(searchDialect, query, RequestContext.getRepository.persistedId, limit)
    val embedded = Db.read(dialect)(_.runSql[Int](statement)).head
    val exactly = embedded <= limit
    logger.debug(
      s"A description over ${if exactly then embedded else s"more than $limit"} matching assets with an embedding is ranked " +
        (if exactly then "exactly" else "through the vector index"))
    exactly
