package altitude.core.service.scan

import java.util.concurrent.ConcurrentHashMap

import scala.jdk.CollectionConverters._

import altitude.core.models.ImportOrigin

/**
 * The files of External folders that a queue has: one offered to the import pipeline, by the ID of its Import file, and an
 * original offered to the refresh queue, by its asset's. No scan offers one again until what became of it is recorded
 * ([[ExternalScan.settled]], [[ExternalRefreshes.ended]]). In memory, as the queues are, so nothing is in flight at startup.
 */
class FilesInFlight extends ConcurrentHashMap[String, ImportOrigin.Source.External]:
  /**
   * The paths of those of the External folder. Whoever compares them with what is remembered asks this first: a file leaves only
   * once its row is written, so one that is settled in between still counts as in flight. The other order could offer it twice.
   */
  def pathsIn(externalFolderId: String): Set[String] =
    values.asScala.filter(_.externalFolderId == externalFolderId).map(_.relPath).toSet
