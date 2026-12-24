package altitude.core.models

import altitude.core.{ Const => C }

/**
 * One version of an image that the store keeps of an asset. `kind` is the directory it is in (`Const.DataStore.PREVIEW` or
 * `DISPLAY`), and `suffix` what its file has after the asset's ID, in every kind of store.
 */
enum AssetImage(val kind: String, val suffix: String):
  /** The unedited Preview; that of an External asset is of the content with the key (`Asset.contentKey`) */
  case Preview(contentKey: Option[String])
    extends AssetImage(C.DataStore.PREVIEW, contentKey.fold("")(key => s"-c$key") + AssetImage.EXTENSION)

  /** The edited Preview, or with the kind `DISPLAY` the Display image, of a revision (`Asset.editRev`) */
  case Edited(directory: String, rev: Int) extends AssetImage(directory, s"-r$rev${AssetImage.EXTENSION}")

object AssetImage:
  private val EXTENSION = s".${MimedPreviewData.FILE_EXTENSION}"

  /** The edited Preview and the Display image of a revision */
  def editedAt(rev: Int): List[AssetImage] = List(C.DataStore.PREVIEW, C.DataStore.DISPLAY).map(Edited(_, rev))

/** Which versions of an asset's images are current: what its row says of them. A revision of 0 is of none. */
case class CurrentImages(contentKey: Option[String], editRev: Int):
  def has(image: AssetImage): Boolean = image match
    case AssetImage.Preview(key) => key == contentKey
    case AssetImage.Edited(_, rev) => rev == editRev
