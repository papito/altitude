package altitude.core.models

import altitude.core.{ Const => C }

enum AssetImage(val kind: String, val suffix: String):
  case Preview(contentKey: Option[String])
    extends AssetImage(C.DataStore.PREVIEW, contentKey.fold("")(key => s"-c$key") + AssetImage.EXTENSION)

  case Edited(directory: String, rev: Int) extends AssetImage(directory, s"-r$rev${AssetImage.EXTENSION}")

object AssetImage:
  private val EXTENSION = s".${MimedPreviewData.FILE_EXTENSION}"

  def editedAt(rev: Int): List[AssetImage] = List(C.DataStore.PREVIEW, C.DataStore.DISPLAY).map(Edited(_, rev))

case class CurrentImages(contentKey: Option[String], editRev: Int):
  def has(image: AssetImage): Boolean = image match
    case AssetImage.Preview(key) => key == contentKey
    case AssetImage.Edited(_, rev) => rev == editRev
