package altitude.core.service.filestore

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigUtil
import com.typesafe.config.ConfigValue
import java.net.URI
import java.util.Locale

import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters._
import scala.util.Try

import altitude.core.Const
import altitude.core.util.NameKey

// Not a case class, whose `toString` would put the keys into logs and errors
final class ObjectStore(
    val name: String,
    val endpoint: Option[URI],
    val region: String,
    val bucket: String,
    val accessKey: String,
    val secretKey: String,
    val isPathStyle: Boolean)

object ObjectStore:

  private object Key:
    val ENDPOINT = "endpoint"
    val REGION = "region"
    val BUCKET = "bucket"
    val ACCESS_KEY = "access_key"
    val SECRET_KEY = "secret_key"
    val PATH_STYLE = "path_style"
    val ALL: Set[String] = Set(ENDPOINT, REGION, BUCKET, ACCESS_KEY, SECRET_KEY, PATH_STYLE)

  private val SHOWN_WITH_BUCKET = List("digitaloceanspaces.com", "amazonaws.com")

  // No dots, as HOCON splits an unquoted name at each
  private val NAME = """[\p{L}\p{M}\p{N}]+([ _-][\p{L}\p{M}\p{N}]+)*""".r

  def allOf(config: Config): Map[String, ObjectStore] =
    val entries = valuesOf(config.getObject(Const.Conf.OBJECT_STORES)).getOrElse {
      throw IllegalStateException(
        s"${Const.Conf.OBJECT_STORES} in the config file takes its value from a variable that is not set")
    }
    val problems = ListBuffer[String]()

    entries.keys.filterNot(NAME.matches).foreach {
      name => problems += s"${pathOf(name)} must have a name of letters or digits only, with a single space, - or _ between words"
    }
    entries.keys.groupBy(NameKey.of).values.filter(_.size > 1).foreach {
      alike => problems += s"${alike.map(pathOf(_)).mkString(" and ")} must have names that differ in more than case"
    }

    entries.keys.filter(name => NameKey.of(name) == NameKey.of(Const.UI.THIS_SERVER)).foreach {
      name => problems += s"${pathOf(name)} must have another name, because the app uses this one for the server's own disk"
    }

    val stores = entries.toList.flatMap {
      case (name, entry: ConfigObject) => Some(read(name, entry, problems))
      case (name, _) =>
        problems += s"${pathOf(name)} must be a group of keys in braces"
        None
    }

    if problems.nonEmpty then
      throw IllegalStateException(
        s"The Object stores in the config file cannot be used: ${problems.mkString("; ")}. Any environment " +
          "variable that the file uses must be set, and its name must start with ALTITUDE_")
    stores.map(store => store.name -> store).toMap

  private def read(name: String, entry: ConfigObject, problems: ListBuffer[String]): ObjectStore =
    val config = entry.toConfig
    val keys = valuesOf(entry).fold(Set.empty)(_.keySet)

    def refuse(key: String, problem: String): Unit = problems += s"${pathOf(name, key)} $problem"

    def text(key: String): String =
      val value =
        try config.getString(key)
        catch case _: ConfigException => ""
      if value.isBlank then refuse(key, "is missing, empty or not text")
      value

    val bucket = text(Key.BUCKET)

    def endpoint: Option[URI] =
      val value = text(Key.ENDPOINT)
      val address = Try(URI(value)).toOption
        .filter(uri => Set("http", "https").contains(uri.getScheme) && uri.getHost != null && uri.getUserInfo == null)
      if !value.isBlank && address.isEmpty then
        refuse(Key.ENDPOINT, "must be an http or https URL without a user name, such as https://s3.example.com")
      if address.exists(uri => isBucketsOwn(uri.getHost, bucket)) then
        refuse(
          Key.ENDPOINT,
          "must leave out the bucket's name. For a bucket named my-photos, use https://nyc3.digitaloceanspaces.com, not " +
            "https://my-photos.nyc3.digitaloceanspaces.com"
        )
      address

    def pathStyle: Boolean =
      try config.getBoolean(Key.PATH_STYLE)
      catch
        case _: ConfigException =>
          refuse(Key.PATH_STYLE, "must be true or false")
          false

    keys.diff(Key.ALL).foreach(refuse(_, "is not a key of an Object store"))

    ObjectStore(
      name = NameKey.normalized(name),
      endpoint = if keys(Key.ENDPOINT) then endpoint else None,
      region = text(Key.REGION),
      bucket = bucket,
      accessKey = text(Key.ACCESS_KEY),
      secretKey = text(Key.SECRET_KEY),
      isPathStyle = if keys(Key.PATH_STYLE) then pathStyle else keys(Key.ENDPOINT)
    )

  private def isBucketsOwn(host: String, bucket: String): Boolean =
    val shown = host.toLowerCase(Locale.ROOT)
    val rest = shown.stripPrefix(s"${bucket.toLowerCase(Locale.ROOT)}.")
    rest != shown && SHOWN_WITH_BUCKET.exists(service => rest.endsWith(s".$service"))

  private def pathOf(keys: String*): String = s"${Const.Conf.OBJECT_STORES}.${ConfigUtil.joinPath(keys*)}"

  private def valuesOf(read: => ConfigObject): Option[Map[String, ConfigValue]] =
    try Some(read.asScala.toMap)
    // The exception is dropped, as it quotes the values beside the substitution, which can be secrets
    catch case _: ConfigException.NotResolved => None
