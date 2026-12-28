package altitude.core.models

import altitude.core.{ Const => C }

enum AssetImage(val kind: String, val suffix: String, val mimeType: String = MimedPreviewData.MIME_TYPE):
  case Preview(contentKey: Option[String])
    extends AssetImage(C.DataStore.PREVIEW, AssetImage.keyed(contentKey) + AssetImage.EXTENSION)

  case Camera(contentKey: Option[String])
    extends AssetImage(C.DataStore.CAMERA, AssetImage.keyed(contentKey) + ".jpg", "image/jpeg")

  case Edited(directory: String, rev: Int) extends AssetImage(directory, s"-r$rev${AssetImage.EXTENSION}")

object AssetImage:
  private val EXTENSION = s".${MimedPreviewData.FILE_EXTENSION}"

  private def keyed(contentKey: Option[String]): String = contentKey.fold("")(key => s"-c$key")

  def uneditedAt(contentKey: Option[String]): List[AssetImage] = List(Preview(contentKey), Camera(contentKey))

  def editedAt(rev: Int): List[AssetImage] = List(C.DataStore.PREVIEW, C.DataStore.DISPLAY).map(Edited(_, rev))

case class CurrentImages(contentKey: Option[String], editRev: Int):
  def has(image: AssetImage): Boolean = image match
    case AssetImage.Preview(key) => key == contentKey
    case AssetImage.Camera(key) => key == contentKey
    case AssetImage.Edited(_, rev) => rev == editRev
