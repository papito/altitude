package altitude.core.models

import altitude.core.ValidationException
import altitude.core.util.JsonCodec
import altitude.core.util.JsonCodec.given
import altitude.core.util.NameKey

object Folder:
  given JsonCodec.ReadWriter[Folder] = JsonCodec.macroRW
  given Conversion[ujson.Value, Folder] = json => JsonCodec.read[Folder](json)

case class Folder(
    id: Option[String] = None,
    parentId: String,
    name: String,
    children: List[Folder] = List(),
    isRecycled: Boolean = false,
    // Whether it is a Triaged folder (`CONTEXT.md`)
    isTriaged: Boolean = false,
    // The External folder it is in, as its top folder or a mirrored one (`CONTEXT.md`); none for a folder of the Library's own
    externalFolderId: Option[String] = None,
    numOfChildren: Int = 0,
    numOfAssets: Int = 0)
  extends BaseModel
  with NoDates:

  if name.isEmpty then throw ValidationException("Folder name cannot be empty")

  /** Whether it is in an External folder, which no write but that External folder's own may change (`requireManaged`) */
  def isExternal: Boolean = externalFolderId.isDefined

  /** The key `folder_02` keeps unique among a folder's siblings */
  val nameKey: String = NameKey.of(name)

  lazy val toJson: ujson.Obj = JsonCodec.writeJs(this).asInstanceOf[ujson.Obj]

  override def canEqual(other: Any): Boolean = other.isInstanceOf[Folder]

  private def equalityKey = (id, parentId, nameKey)

  override def equals(that: Any): Boolean = that match
    case that: Folder => that.canEqual(this) && equalityKey == that.equalityKey
    case _ => false

  override def hashCode: Int = equalityKey.hashCode
