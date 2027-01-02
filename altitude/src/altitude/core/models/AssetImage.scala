package altitude.core.models

import altitude.core.{ Const => C }

enum AssetImage(val kind: String, extension: String, val mimeType: String):
  case Preview(fileKey: String)
    extends AssetImage(C.DataStore.PREVIEW, MimedPreviewData.FILE_EXTENSION, MimedPreviewData.MIME_TYPE)

  case LargePreview(fileKey: String)
    extends AssetImage(C.DataStore.LARGE_PREVIEW, MimedPreviewData.FILE_EXTENSION, MimedPreviewData.MIME_TYPE)

  case Camera(fileKey: String) extends AssetImage(C.DataStore.CAMERA, "jpg", "image/jpeg")

  def fileKey: String

  def suffix: String = s"${Asset.keySuffix(fileKey)}.$extension"

object AssetImage:
  def allOf(fileKey: String): List[AssetImage] = List(Preview(fileKey), LargePreview(fileKey), Camera(fileKey))

  def madeOf(fileKey: String, assetType: AssetType): List[AssetImage] =
    List(Preview(fileKey), LargePreview(fileKey)) ++ Option.when(assetType.isRaw)(Camera(fileKey))
