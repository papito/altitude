package altitude.core.service

import java.util.concurrent.atomic.AtomicReference

import altitude.core.models.Repository

class LibraryCache:
  final private class Loaded(val byId: Map[String, Repository])

  private val loaded = AtomicReference(Loaded(Map.empty))

  def contains(id: String): Boolean = loaded.get.byId.contains(id)

  def getOrLoad(id: String)(load: => Repository): Repository =
    val before = loaded.get
    before.byId.getOrElse(
      id, {
        val library = load
        loaded.compareAndSet(before, Loaded(before.byId + (id -> library))): Unit
        library
      })

  def clear(): Unit = loaded.set(Loaded(Map.empty))
