package altitude.core.util

import java.nio.file.InvalidPathException
import java.nio.file.Path

object UserCache:

  def folder(env: String => Option[String], home: String): Option[Path] =
    env("XDG_CACHE_HOME")
      .flatMap(absolute)
      .orElse(absolute(home).map(_.resolve(".cache")))
      .map(_.resolve("altitude"))

  // XDG says to ignore a relative `XDG_CACHE_HOME`, and `user.home` is `?` for a user with no passwd entry, as in some containers
  def absolute(path: String): Option[Path] =
    Option(path)
      .flatMap(
        value =>
          try Some(Path.of(value))
          catch case _: InvalidPathException => None)
      .filter(_.isAbsolute)
