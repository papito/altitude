package altitude.core.util

import java.nio.charset.StandardCharsets

import altitude.core.Const

object ServerPath:
  def isTooLong(path: String): Boolean =
    path.length * 3 > Const.ScannedDirectory.MAX_PATH_BYTES &&
      path.getBytes(StandardCharsets.UTF_8).length > Const.ScannedDirectory.MAX_PATH_BYTES
