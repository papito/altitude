package altitude.core.util

import altitude.core.Const
import altitude.core.ValidationException

object RelPath:
  val SEPARATOR = "/"

  def nameOf(relPath: String): String = relPath.drop(relPath.lastIndexOf(SEPARATOR) + 1)

  def segments(relPath: String): List[String] =
    // Without a negative limit, `split` drops the empty names at the end
    val names = relPath.split(SEPARATOR, -1).toList

    if names.exists(_.isEmpty) then throw ValidationException(Const.Msg.Err.PATH_EMPTY_NAME)
    if names.contains("..") then throw ValidationException(Const.Msg.Err.PATH_PARENT)
    names.find(IgnoredFiles.ignores).foreach(name => throw ValidationException(Const.Msg.Err.PATH_IGNORED.format(name)))
    names
