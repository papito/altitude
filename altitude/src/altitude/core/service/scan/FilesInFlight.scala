package altitude.core.service.scan

import java.util.concurrent.ConcurrentHashMap

import scala.jdk.CollectionConverters._

import altitude.core.models.ImportOrigin

class FilesInFlight extends ConcurrentHashMap[String, ImportOrigin.Source.External]:
  /** To be read before the remembered files: in the other order, a file settled in between could be offered twice. */
  def pathsIn(externalFolderId: String): Set[String] =
    values.asScala.filter(_.externalFolderId == externalFolderId).map(_.relPath).toSet
