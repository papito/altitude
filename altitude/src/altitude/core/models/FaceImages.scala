package altitude.core.models

/**
 * One of the four images that the store keeps of a Face. `suffix` is what its file has after the Face's ID, in every kind of
 * store.
 */
enum FaceImage(name: String):
  val suffix: String = s"-$name.${MimedFaceData.FILE_EXTENSION}"

  case Display extends FaceImage("display")
  case Detected extends FaceImage("detected")
  case Aligned extends FaceImage("aligned")
  case AlignedGreyscale extends FaceImage("aligned-gs")

case class FaceImages(image: Array[Byte], displayImage: Array[Byte], alignedImage: Array[Byte], alignedImageGs: Array[Byte]):
  def of(kind: FaceImage): Array[Byte] = kind match
    case FaceImage.Display => displayImage
    case FaceImage.Detected => image
    case FaceImage.Aligned => alignedImage
    case FaceImage.AlignedGreyscale => alignedImageGs
