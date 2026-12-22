package altitude.core.util

import java.nio.charset.StandardCharsets

import altitude.core.Const

/** A path on the server as the database keeps it: a directory's that the app scans, or a file's under one */
object ServerPath:
  /**
   * Whether the path passes `Const.ScannedDirectory.MAX_PATH_BYTES` in UTF-8, past what its unique index takes on PostgreSQL. A
   * UTF-16 unit is at most 3 bytes, so a short path is not encoded to tell.
   */
  def isTooLong(path: String): Boolean =
    path.length * 3 > Const.ScannedDirectory.MAX_PATH_BYTES &&
      path.getBytes(StandardCharsets.UTF_8).length > Const.ScannedDirectory.MAX_PATH_BYTES
