package altitude.core.models

import altitude.core.{ Const => C }
import altitude.core.FieldConst

/**
 * Where a Library keeps its files, chosen as it is created and fixed after that
 *
 * @param name
 *   What people see, and what a form sends: no Object store of the config may be called [[ThisServer]]'s
 */
enum Storage(val name: String):
  case ThisServer extends Storage(C.UI.THIS_SERVER)
  case OnObjectStore(objectStore: String) extends Storage(objectStore)

  def fileStoreType: String = this match
    case ThisServer => C.StorageEngineName.FS
    case OnObjectStore(_) => C.StorageEngineName.S3

  def fileStoreConfig: Map[String, String] = this match
    case ThisServer => Map.empty
    case OnObjectStore(objectStore) => Map(FieldConst.Repository.OBJECT_STORE -> objectStore)

object Storage:
  /** The Storage as a Library's row has it, or None where the row names none */
  def of(fileStoreType: String, fileStoreConfig: Map[String, String]): Option[Storage] =
    fileStoreType match
      case C.StorageEngineName.FS => Some(ThisServer)
      case C.StorageEngineName.S3 => fileStoreConfig.get(FieldConst.Repository.OBJECT_STORE).map(OnObjectStore(_))
      case _ => None
