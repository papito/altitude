package altitude.core.service

case class Added[Row](row: Row, adopted: Boolean = false, inTrash: Option[Row] = None, intoBrowse: Set[String] = Set.empty)
