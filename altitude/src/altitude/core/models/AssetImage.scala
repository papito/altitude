package altitude.core.models

import altitude.core.{ Const => C }

enum AssetImage(val kind: String, val suffix: String, val mimeType: String = MimedPreviewData.MIME_TYPE):
  case Preview(fileKey: String) extends AssetImage(C.DataStore.PREVIEW, Asset.keySuffix(fileKey) + AssetImage.EXTENSION)

  case Camera(fileKey: String) extends AssetImage(C.DataStore.CAMERA, Asset.keySuffix(fileKey) + ".jpg", "image/jpeg")

  case Edited(directory: String, rev: Int) extends AssetImage(directory, s"-r$rev${AssetImage.EXTENSION}")

object AssetImage:
  private val EXTENSION = s".${MimedPreviewData.FILE_EXTENSION}"

  def uneditedAt(fileKey: String): List[AssetImage] = List(Preview(fileKey), Camera(fileKey))

  def madeOf(fileKey: String, assetType: AssetType): List[AssetImage] =
    Preview(fileKey) :: Option.when(assetType.isRaw)(Camera(fileKey)).toList

  def editedAt(rev: Int): List[AssetImage] = List(C.DataStore.PREVIEW, C.DataStore.DISPLAY).map(Edited(_, rev))

case class CurrentImages(fileKey: String, editRev: Int):
  def has(image: AssetImage): Boolean = image match
    case AssetImage.Preview(key) => key == fileKey
    case AssetImage.Camera(key) => key == fileKey
    case AssetImage.Edited(_, rev) => rev == editRev
