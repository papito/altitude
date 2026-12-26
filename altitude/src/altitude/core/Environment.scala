package altitude.core

import com.typesafe.config.Config
import java.net.URL
import java.nio.file.Path
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object Environment:
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  object Name:
    val TEST = "test"
    val PROD = "prod"
    val DEV = "dev"

  val PROPERTY = "altitude.env"

  object Variable:
    val PREFIX = "ALTITUDE_"
    val ENV = "ALTITUDE_ENV"
    val CONFIG = "ALTITUDE_CONFIG"

  private val SPELLINGS: Seq[(String, String)] = Seq(
    "dev" -> Name.DEV,
    "development" -> Name.DEV,
    "DEV" -> Name.DEV,
    "DEVELOPMENT" -> Name.DEV,
    "test" -> Name.TEST,
    "TEST" -> Name.TEST,
    "prod" -> Name.PROD,
    "production" -> Name.PROD,
    "PROD" -> Name.PROD,
    "PRODUCTION" -> Name.PROD
  )

  val ACCEPTED: Seq[String] = SPELLINGS.map(_._1)

  def variables: Map[String, String] = sys.env.filter((name, _) => name.startsWith(Variable.PREFIX))

  def resolve(property: Option[String], variables: Map[String, String]): String =
    def named(value: String, source: String): String =
      SPELLINGS.collectFirst { case (spelling, name) if spelling == value => name }.getOrElse {
        throw IllegalArgumentException(
          s"""$source is "$value", which names no environment. Accepted values: ${ACCEPTED.mkString(", ")}""")
      }

    val ofProperty = property.filter(_.nonEmpty).map(named(_, s"The $PROPERTY system property"))
    val ofVariable = variables.get(Variable.ENV).filter(_.nonEmpty).map(named(_, s"The ${Variable.ENV} environment variable"))
    ofProperty.orElse(ofVariable).getOrElse(Name.PROD)

  var CURRENT: String = resolve(Option(System.getProperty(PROPERTY)), variables)

  def codeLocation: Option[Path] =
    Option(Environment.getClass.getProtectionDomain.getCodeSource).map(source => pathOf(source.getLocation))

  // `URL.getPath` keeps a space as `%20` and gives `/C:/...` on Windows, and `File(URI)` refuses a jar on a Windows share.
  def pathOf(location: URL): Path = Path.of(location.toURI)

  val ROOT_PATH: String = CURRENT match {
    case Name.PROD =>
      val jar = codeLocation.getOrElse(throw IllegalStateException("The application's jar is unknown: no location is named"))
      jar.toAbsolutePath.getParent.toString
    case _ => System.getProperty("user.dir")
  }
  logger.debug(s"Root path: $ROOT_PATH")

  def isDev: Boolean = CURRENT == Name.DEV

  def devSetting(config: Config, key: String, environment: String = CURRENT): String =
    val value = config.getString(key)
    if value.isEmpty then ""
    else if environment != Name.DEV then
      logger.warn(s"$key is for the dev environment only: ignored")
      ""
    else value

  def devSwitch(config: Config, key: String, environment: String = CURRENT): Boolean =
    if !config.getBoolean(key) then false
    else if environment != Name.DEV then
      logger.warn(s"$key is for the dev environment only: ignored")
      false
    else true
