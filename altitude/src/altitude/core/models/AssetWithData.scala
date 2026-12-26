package altitude.core.models

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

import altitude.core.UnreadableFileException

case class AssetWithData(
    asset: Asset,
    path: Path,
    detectedFaces: Option[DetectedFaces] = None,
    origin: Option[ImportOrigin] = None,
    refresh: Option[AssetRefresh] = None):
  def external: Option[ImportOrigin.Source.External] = refresh.map(_.file).orElse(origin.flatMap(_.external))

  def bytes: Array[Byte] =
    try Files.readAllBytes(path)
    catch case failure: IOException => throw UnreadableFileException(failure)

  def ownFile: Option[Path] = Option.when(external.isEmpty)(path)

  override def toString: String =
    s"Asset with data: [${asset.id}] at [$path]"
