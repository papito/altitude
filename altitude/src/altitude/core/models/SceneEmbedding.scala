package altitude.core.models

import java.util.Arrays

import altitude.core.FieldConst
import altitude.core.util.JsonCodec
import altitude.core.util.ModelFile

enum SceneFit:
  case CenterCrop

  case Squash

enum SceneModel(
    val name: String,
    val dimensions: Int,
    val column: String,
    val file: ModelFile,
    val inputSize: Int,
    val fit: SceneFit,
    val mean: IArray[Float],
    val std: IArray[Float]):

  case Dinov2
    extends SceneModel(
      "dinov2",
      768,
      FieldConst.Asset.DINOV2_EMBEDDING,
      ModelFile.Dinov2,
      224,
      SceneFit.CenterCrop,
      IArray(0.485f, 0.456f, 0.406f),
      IArray(0.229f, 0.224f, 0.225f)
    )

  case Siglip2
    extends SceneModel(
      "siglip2",
      768,
      FieldConst.Asset.SIGLIP2_EMBEDDING,
      ModelFile.Siglip2Image,
      256,
      SceneFit.Squash,
      IArray(0.5f, 0.5f, 0.5f),
      IArray(0.5f, 0.5f, 0.5f)
    )

object SceneModel:

  val SIGLIP2_LOGIT_SCALE = 112.90117645263672
  val SIGLIP2_LOGIT_BIAS = -16.77180290222168

  def siglip2Cosine(probability: Double): Double =
    require(probability > 0 && probability < 1, s"A probability is between 0 and 1, not $probability")
    (math.log(probability / (1 - probability)) - SIGLIP2_LOGIT_BIAS) / SIGLIP2_LOGIT_SCALE

object SceneEmbedding:
  given JsonCodec.ReadWriter[SceneEmbedding] =
    JsonCodec.readwriter[Array[Float]].bimap(_.array, values => SceneEmbedding(IArray.unsafeFromArray(values)))

  private val SHOWN_VALUES = 3

case class SceneEmbedding(values: IArray[Float]):

  private def array: Array[Float] = values.asInstanceOf[Array[Float]]

  override def equals(other: Any): Boolean = other match
    case that: SceneEmbedding => Arrays.equals(array, that.array)
    case _ => false

  override def hashCode: Int = Arrays.hashCode(array)

  override def toString: String =
    s"SceneEmbedding(${values.length}: ${values.take(SceneEmbedding.SHOWN_VALUES).mkString(", ")}, ...)"

  def similarity(other: SceneEmbedding): Double =
    if values.length != other.values.length then
      throw IllegalArgumentException(
        s"Embeddings of ${values.length} and ${other.values.length} dimensions are of different models and never compare")
    var dot = 0.0
    var i = 0
    while i < values.length do
      dot += values(i).toDouble * other.values(i)
      i += 1
    dot

object SceneEmbeddings:
  given JsonCodec.ReadWriter[SceneEmbeddings] = JsonCodec.macroRW

case class SceneEmbeddings(dinov2: Option[SceneEmbedding] = None, siglip2: Option[SceneEmbedding] = None):

  def of(model: SceneModel): Option[SceneEmbedding] = model match
    case SceneModel.Dinov2 => dinov2
    case SceneModel.Siglip2 => siglip2
