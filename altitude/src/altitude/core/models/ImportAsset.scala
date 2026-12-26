package altitude.core.models

import java.nio.file.Files
import java.nio.file.Path

class ImportAsset(val fileName: String, val path: Path) extends BaseModel with NoId with NoDates:

  def bytes: Array[Byte] = Files.readAllBytes(path)

  lazy val toJson: ujson.Obj = ujson.Obj("fileName" -> ujson.Str(fileName))
