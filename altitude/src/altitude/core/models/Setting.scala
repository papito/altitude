package altitude.core.models

case class Setting(name: String, value: String, defaultValue: String) extends BaseModel with NoId with NoDates:
  override def toString: String = s"<setting> $name=$value (default $defaultValue)"
