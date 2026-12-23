package altitude.core.service.filestore

import altitude.core.{ Const => C }
import altitude.core.Altitude
import altitude.core.FieldConst
import altitude.core.ObjectStoreException
import altitude.core.ObjectStoreException.Reason
import altitude.core.models.Repository

/** The store on the server's disk, and one for each Object store of the config */
class FileStores(app: Altitude) extends AutoCloseable:
  private val disk = FileSystemStoreService(app)

  // Each thread uses one connection at a time: Undertow's request threads, 8 a core, then the import's threads with those that
  // store Face images for an import and a refresh, and 4 a core for purges, Edit renders, scans and after-commit actions
  private val connections =
    12 * Math.max(2, Runtime.getRuntime.availableProcessors) + app.importParallelism + 2 * ObjectStoreService.FACE_IMAGE_WRITERS

  private val objectStores: Map[String, ObjectStoreService] =
    app.objectStores.map((name, store) => name -> ObjectStoreService(app, store, ObjectStoreService.http(connections)))

  /** The store that has the Library's files. An `ObjectStoreException`, and never another store, when its Storage names none. */
  def of(library: Repository): FileStoreService =
    val (storage, config) = (library.fileStoreType, library.fileStoreConfig)
    val store = storage match
      case C.StorageEngineName.FS => Some(disk)
      case C.StorageEngineName.S3 => config.get(FieldConst.Repository.OBJECT_STORE).flatMap(objectStores.get)
      case _ => None
    store.getOrElse {
      throw ObjectStoreException(
        Reason.NotConfigured,
        s"Library [${library.persistedId}] keeps its files where the config file has no Object store: [$storage] $config")
    }

  override def close(): Unit = objectStores.values.foreach(_.close())
