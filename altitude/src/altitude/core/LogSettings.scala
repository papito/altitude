package altitude.core

import ch.qos.logback.core.PropertyDefinerBase

// logback calls this while it configures itself, so nothing here may log or touch an object that does, such as `Environment`.
object LogSettings:

  final case class Setting(variable: String, what: String, accepted: Seq[String], default: String):

    def resolve(properties: Map[String, String], variables: Map[String, String]): Either[String, String] =
      def named(values: Map[String, String], source: String): Option[(String, String)] =
        values.get(variable).map(_.trim).filter(_.nonEmpty).map(_ -> source)

      named(properties, "system property").orElse(named(variables, "environment variable")) match
        case None => Right(default)
        case Some((value, source)) =>
          accepted
            .find(_.equalsIgnoreCase(value))
            .toRight(s"""The $variable $source is "$value", which is no $what. Accepted values: ${accepted.mkString(", ")}""")

    def valueOrDefault(properties: Map[String, String], variables: Map[String, String]): String =
      resolve(properties, variables).getOrElse(default)

  val FORMAT: Setting = Setting("ALTITUDE_LOG_FORMAT", "log format", Seq("text", "json"), "text")

  val LEVEL: Setting = Setting("ALTITUDE_LOG_LEVEL", "log level", Seq("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF"), "INFO")

  def requireValid(properties: Map[String, String], variables: Map[String, String]): Unit =
    val refusals = Seq(FORMAT, LEVEL).flatMap(_.resolve(properties, variables).left.toOption)
    if refusals.nonEmpty then throw IllegalArgumentException(refusals.mkString(". "))

abstract class LogSettingDefiner(setting: LogSettings.Setting) extends PropertyDefinerBase:
  override def getPropertyValue: String = setting.valueOrDefault(sys.props.toMap, sys.env)

class LogFormatDefiner extends LogSettingDefiner(LogSettings.FORMAT)

class LogLevelDefiner extends LogSettingDefiner(LogSettings.LEVEL)

class ClientLogLevelDefiner extends LogLevelDefiner:
  override def getPropertyValue: String =
    val level = super.getPropertyValue
    if Set("ERROR", "OFF")(level) then level else "WARN"
