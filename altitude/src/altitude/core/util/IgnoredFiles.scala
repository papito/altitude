package altitude.core.util

import java.util.Locale

object IgnoredFiles:
  private val NAMES: Set[String] = Set("thumbs.db", "desktop.ini", "@eadir", "#recycle", "$recycle.bin")
  private val PREFIXES: List[String] = List(".")
  private val SUFFIXES: List[String] = List(".part", ".tmp", ".crdownload")

  def ignores(name: String): Boolean =
    val folded = name.toLowerCase(Locale.ROOT)
    NAMES.contains(folded) || PREFIXES.exists(folded.startsWith) || SUFFIXES.exists(folded.endsWith)

  val toJson: ujson.Obj = ujson.Obj("names" -> NAMES.toSeq.sorted, "prefixes" -> PREFIXES, "suffixes" -> SUFFIXES)
