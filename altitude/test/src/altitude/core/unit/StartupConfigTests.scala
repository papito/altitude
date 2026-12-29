package altitude.core.unit

import altitude.test.TestFocus
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigFactory
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.*
import org.slf4j.LoggerFactory

import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.Environment
import altitude.core.Look
import altitude.core.service.filestore.ObjectStore
import altitude.core.util.ImportParallelism

/**
 * The config a dev or prod start reads (`Altitude.loadConfig`: the `ALTITUDE_` variables over the config file over
 * `reference.conf`) and what the start makes of it before anything opens: the Data directory, the PostgreSQL password, the Object
 * stores, and the disk SQLite is on. No test reads the process's own environment: each passes the variables it means.
 */
@DoNotDiscover class StartupConfigTests extends funsuite.AnyFunSuite with TestFocus {

  private val PROD = Environment.Name.PROD
  private val DEV = Environment.Name.DEV
  private val noVariables = Map.empty[String, String]

  /** Runs `f` over a scratch folder standing for the jar's folder, deleted afterwards */
  private def withRoot[T](f: Path => T): T = {
    val root = Files.createTempDirectory("altitude-config-test")
    try f(root)
    finally FileUtils.deleteDirectory(root.toFile)
  }

  private def write(file: Path, text: String): Path = Files.writeString(file, text)

  private val ACCESS_KEY = "AKIAEXAMPLE"
  private val SECRET_KEY = "wJalrEXAMPLEKEY"

  /** The keys of an Object store that can work, each with its value as the config file has it */
  private val WORKING = Map(
    "endpoint" -> "\"https://s3.example.com\"",
    "region" -> "eu-central-1",
    "bucket" -> "my-photos",
    "access_key" -> ACCESS_KEY,
    "secret_key" -> SECRET_KEY
  )

  /** An Object store as the config file has it */
  private def objectStore(name: String, keys: Map[String, String]): String =
    keys.map((key, value) => s"  $key = $value").mkString(s"${Const.Conf.OBJECT_STORES}.$name {\n", "\n", "\n}\n")

  /** The messages of the failure and of its causes: what a failed start logs of it */
  private def messagesOf(failure: Throwable): String =
    Iterator.iterate(failure)(_.getCause).takeWhile(_ != null).map(_.getMessage).mkString("\n")

  /** The WARN messages `ImportParallelism` logs while the block runs */
  private def parallelismWarnings(block: => Unit): Seq[String] = {
    val logger = LoggerFactory.getLogger(ImportParallelism.getClass).asInstanceOf[Logger]
    val appender = ListAppender[ILoggingEvent]()
    val level = logger.getLevel
    appender.start()
    logger.addAppender(appender)
    logger.setLevel(Level.WARN)
    logger.setAdditive(false)
    try block
    finally {
      logger.setAdditive(true)
      logger.detachAppender(appender)
      logger.setLevel(level)
    }
    appender.list.asScala.toSeq.filter(_.getLevel == Level.WARN).map(_.getFormattedMessage)
  }

  test("Production reads the config file specified by ALTITUDE_CONFIG") {

    /**
     * Setup:
     *
     * The jar's folder with an `application.conf` setting one port, and a file elsewhere setting another, which `ALTITUDE_CONFIG`
     * names by its absolute path.
     *
     * Assertions:
     *
     * The named file's port is read and the folder's own `application.conf` is not.
     *
     * Edge cases:
     *
     * A relative `ALTITUDE_CONFIG` is under the jar's folder, as every relative path of the config is. An empty one counts as
     * unset, so the folder's `application.conf` is read.
     */
    withRoot {
      root =>
        write(root.resolve("application.conf"), "server.port=9001")
        val elsewhere = Files.createDirectory(root.resolve("elsewhere"))
        val named = write(elsewhere.resolve("mine.conf"), "server.port=9002")

        val absolute = Altitude.loadConfig(PROD, Map(Environment.Variable.CONFIG -> named.toString), root.toString)
        absolute.getInt(Const.Conf.SERVER_PORT) shouldBe 9002

        val relative = Altitude.loadConfig(PROD, Map(Environment.Variable.CONFIG -> "elsewhere/mine.conf"), root.toString)
        relative.getInt(Const.Conf.SERVER_PORT) shouldBe 9002

        val empty = Altitude.loadConfig(PROD, Map(Environment.Variable.CONFIG -> ""), root.toString)
        empty.getInt(Const.Conf.SERVER_PORT) shouldBe 9001
    }
  }

  test("Startup fails when ALTITUDE_CONFIG specifies a missing file") {

    /**
     * Setup:
     *
     * The jar's folder with an `application.conf`, and `ALTITUDE_CONFIG` naming a file that does not exist, then a folder.
     *
     * Assertions:
     *
     * Loading the config throws, naming the variable and the missing file, rather than falling back to the folder's own file or
     * to the defaults.
     */
    withRoot {
      root =>
        write(root.resolve("application.conf"), "server.port=9001")
        val missing = root.resolve("missing.conf")

        val failure = the[IllegalStateException] thrownBy
          Altitude.loadConfig(PROD, Map(Environment.Variable.CONFIG -> missing.toString), root.toString)
        failure.getMessage should include(Environment.Variable.CONFIG)
        failure.getMessage should include(missing.toString)

        an[IllegalStateException] should be thrownBy
          Altitude.loadConfig(PROD, Map(Environment.Variable.CONFIG -> root.toString), root.toString)
    }
  }

  test("Without ALTITUDE_CONFIG, production reads application.conf next to the jar or falls back to defaults") {

    /**
     * Setup:
     *
     * Two folders standing for the jar's: one with an `application.conf` that sets the host, one empty. Neither is the working
     * directory.
     *
     * Assertions:
     *
     * The first folder's file is read wherever the process was started from. The empty folder gives the defaults of
     * `reference.conf`, with no failure.
     *
     * Edge cases:
     *
     * Prod does not read `application-dev.conf`.
     */
    withRoot {
      root =>
        write(root.resolve("application.conf"), "server.host=10.0.0.5")
        write(root.resolve("application-dev.conf"), "server.host=dev.example\nserver.port=9003")

        root.toAbsolutePath should not be Path.of("").toAbsolutePath
        val config = Altitude.loadConfig(PROD, noVariables, root.toString)
        config.getString(Const.Conf.SERVER_HOST) shouldBe "10.0.0.5"
        config.getInt(Const.Conf.SERVER_PORT) shouldBe 8080
    }

    withRoot {
      root =>
        val defaults = Altitude.loadConfig(PROD, noVariables, root.toString)
        val reference = ConfigFactory.defaultReference()
        Seq(Const.Conf.SERVER_HOST, Const.Conf.FS_DATA_DIR, Const.Conf.DB_ENGINE, Const.Conf.POSTGRES_URL).foreach {
          key => defaults.getString(key) shouldBe reference.getString(key)
        }
        defaults.getString(Const.Conf.SERVER_HOST) shouldBe "localhost"
        defaults.getInt(Const.Conf.SERVER_PORT) shouldBe 8080
        defaults.getBoolean(Const.Conf.SERVER_SECURE_COOKIES) shouldBe true
    }
  }

  test("Development reads application-dev.conf from its root regardless of ALTITUDE_CONFIG") {

    /**
     * Setup:
     *
     * A root folder with an `application-dev.conf`, an `application.conf` and a third file that `ALTITUDE_CONFIG` names, each
     * setting another port.
     *
     * Assertions:
     *
     * Dev reads `application-dev.conf` alone.
     *
     * Edge cases:
     *
     * With no `application-dev.conf`, dev runs on the defaults.
     */
    withRoot {
      root =>
        write(root.resolve("application.conf"), "server.port=9001")
        val named = write(root.resolve("mine.conf"), "server.port=9002")
        val variables = Map(Environment.Variable.CONFIG -> named.toString)

        Altitude.loadConfig(DEV, variables, root.toString).getInt(Const.Conf.SERVER_PORT) shouldBe 8080

        write(root.resolve("application-dev.conf"), "server.port=9003")
        Altitude.loadConfig(DEV, variables, root.toString).getInt(Const.Conf.SERVER_PORT) shouldBe 9003
    }
  }

  test("Environment variables override the config file, which overrides reference.conf") {

    /**
     * Setup:
     *
     * A config file that sets the host, the port and the database engine, and the variables `ALTITUDE_HOST` and
     * `ALTITUDE_DB_ENGINE`.
     *
     * Assertions:
     *
     * The host and the engine are the variables', the port is the file's, and a key neither sets keeps the value of
     * `reference.conf`.
     *
     * Edge cases:
     *
     * Without the variables the file's host and engine are read. The variables themselves are no keys of the config.
     */
    withRoot {
      root =>
        write(root.resolve("application.conf"), "server.host=localhost\nserver.port=9001\ndb.engine=sqlite")
        val variables = Map("ALTITUDE_HOST" -> "0.0.0.0", "ALTITUDE_DB_ENGINE" -> "postgres")

        val config = Altitude.loadConfig(PROD, variables, root.toString)
        config.getString(Const.Conf.SERVER_HOST) shouldBe "0.0.0.0"
        config.getString(Const.Conf.DB_ENGINE) shouldBe "postgres"
        config.getInt(Const.Conf.SERVER_PORT) shouldBe 9001
        config.getString(Const.Conf.FS_DATA_DIR) shouldBe ConfigFactory.defaultReference().getString(Const.Conf.FS_DATA_DIR)
        config.getBoolean(Const.Conf.SERVER_SECURE_COOKIES) shouldBe true

        val ofFile = Altitude.loadConfig(PROD, noVariables, root.toString)
        ofFile.getString(Const.Conf.SERVER_HOST) shouldBe "localhost"
        ofFile.getString(Const.Conf.DB_ENGINE) shouldBe "sqlite"

        variables.keys.foreach(name => config.hasPath(name) shouldBe false)
    }
  }

  test("Each configuration variable sets its corresponding key") {

    /**
     * Setup:
     *
     * The twelve variables that set a config key, each given a value unlike the key's default, with no config file.
     *
     * Assertions:
     *
     * Each key reads its variable's value, the port, the flags and the cap in their own types.
     *
     * Edge cases:
     *
     * `ALTITUDE_ENV` and `ALTITUDE_CONFIG`, which are read in code, set no key, and neither does a variable the configuration
     * does not name.
     */
    val variables = Map(
      "ALTITUDE_HOST" -> "0.0.0.0",
      "ALTITUDE_PORT" -> "9090",
      "ALTITUDE_SECURE_COOKIES" -> "false",
      "ALTITUDE_DATA_DIR" -> "/data",
      "ALTITUDE_DB_ENGINE" -> "postgres",
      "ALTITUDE_DB_POSTGRES_URL" -> "jdbc:postgresql://postgres/photos",
      "ALTITUDE_DB_POSTGRES_USER" -> "photos",
      "ALTITUDE_DB_POSTGRES_PASSWORD" -> "s3cret",
      "ALTITUDE_IMPORT_ENABLED" -> "false",
      "ALTITUDE_IMPORT_PARALLELISM_MAX" -> "3",
      "ALTITUDE_MODELS_DIR" -> "/models",
      "ALTITUDE_UI_LOOK" -> "darkroom",
      "ALTITUDE_ENV" -> "prod",
      "ALTITUDE_UNKNOWN" -> "ignored"
    )

    withRoot {
      root =>
        val config = Altitude.loadConfig(PROD, variables, root.toString)

        config.getString(Const.Conf.SERVER_HOST) shouldBe "0.0.0.0"
        config.getInt(Const.Conf.SERVER_PORT) shouldBe 9090
        config.getBoolean(Const.Conf.SERVER_SECURE_COOKIES) shouldBe false
        config.getString(Const.Conf.FS_DATA_DIR) shouldBe "/data"
        config.getString(Const.Conf.DB_ENGINE) shouldBe "postgres"
        config.getString(Const.Conf.POSTGRES_URL) shouldBe "jdbc:postgresql://postgres/photos"
        config.getString(Const.Conf.POSTGRES_USER) shouldBe "photos"
        config.getString(Const.Conf.POSTGRES_PASSWORD) shouldBe "s3cret"
        config.getBoolean(Const.Conf.IMPORT_ENABLED) shouldBe false
        config.getInt(Const.Conf.IMPORT_PARALLELISM_MAX) shouldBe 3
        ImportParallelism.configuredCap(config) shouldBe 3
        config.getString(Const.Conf.MODELS_DIR) shouldBe "/models"
        config.getString(Const.Conf.UI_LOOK) shouldBe "darkroom"

        // Nothing but the keys above differs from a start with no variable at all. The Models directory is left out of the
        // comparison: reference.conf reads its variable from the process itself, which may set it for the test run.
        val plain = Altitude.loadConfig(PROD, noVariables, root.toString)
        val changed = config.entrySet.asScala.filterNot(entry => plain.getValue(entry.getKey) == entry.getValue).map(_.getKey)
        changed.toSet - Const.Conf.MODELS_DIR shouldBe Set(
          Const.Conf.SERVER_HOST,
          Const.Conf.SERVER_PORT,
          Const.Conf.SERVER_SECURE_COOKIES,
          Const.Conf.FS_DATA_DIR,
          Const.Conf.DB_ENGINE,
          Const.Conf.POSTGRES_URL,
          Const.Conf.POSTGRES_USER,
          Const.Conf.POSTGRES_PASSWORD,
          Const.Conf.IMPORT_ENABLED,
          Const.Conf.IMPORT_PARALLELISM_MAX,
          Const.Conf.UI_LOOK
        )
        config.entrySet.size shouldBe plain.entrySet.size
    }
  }

  test("An unset environment variable preserves the config file value") {

    /**
     * Setup:
     *
     * A config file with a leftover number at `import.parallelism`, the path the cap's own key lies under, first with no variable
     * and then with `ALTITUDE_IMPORT_PARALLELISM_MAX` set.
     *
     * Assertions:
     *
     * With no variable the leftover is still seen as one: no cap applies and the WARN about it is logged, as with no environment
     * layer at all. With the variable the cap is the variable's.
     *
     * Edge cases:
     *
     * A substitution in the file is resolved with the rest of the config, a key's own earlier value included.
     */
    withRoot {
      root =>
        write(
          root.resolve("application.conf"),
          """import.parallelism=4
            |db.postgres.options=${db.postgres.options}" -c statement_timeout=0"
            |""".stripMargin
        )

        val config = Altitude.loadConfig(PROD, noVariables, root.toString)
        var cap = -1
        val warned = parallelismWarnings { cap = ImportParallelism.configuredCap(config) }
        cap shouldBe 0
        warned should have size 1
        warned.head should include(Const.Conf.IMPORT_PARALLELISM_MAX)

        val capped = Altitude.loadConfig(PROD, Map("ALTITUDE_IMPORT_PARALLELISM_MAX" -> "6"), root.toString)
        ImportParallelism.configuredCap(capped) shouldBe 6

        val options = ConfigFactory.defaultReference().getString(Const.Conf.POSTGRES_OPTIONS)
        config.getString(Const.Conf.POSTGRES_OPTIONS) shouldBe s"$options -c statement_timeout=0"
    }
  }

  test("An invalid config file stops startup") {

    /**
     * Setup:
     *
     * An `application.conf` in the jar's folder that is not HOCON, and one with a substitution that no variable sets.
     *
     * Assertions:
     *
     * Loading the config throws, naming the file, rather than running on the defaults.
     *
     * Edge cases:
     *
     * A secret key whose `=` was forgotten is not quoted in the failure, which is logged.
     */
    withRoot {
      root =>
        val file = root.resolve("application.conf")
        Seq("server.port=[", s"secret_key $SECRET_KEY\nserver.port=1", "server.host=${ALTITUDE_UNSET}").foreach {
          text =>
            withClue(s"[$text]: ") {
              write(file, text)
              val failure = the[ConfigException] thrownBy Altitude.loadConfig(PROD, noVariables, root.toString)
              failure.getMessage should include(file.getFileName.toString)
              messagesOf(failure) shouldNot include(SECRET_KEY)
            }
        }
    }
  }

  test("Object stores are read from the config file") {

    /**
     * Setup:
     *
     * A config file with five Object stores: one at an endpoint, whose keys are substitutions of two `ALTITUDE_` variables; one
     * at AWS, with no endpoint, under a name with a space and accents; one with the endpoint and the bucket of the first, which
     * turns path-style off; and two at a host that begins with the bucket's name and is no address of the bucket: a server of the
     * operator's own, and a region of a service that shows a bucket's name in front.
     *
     * Assertions:
     *
     * Each is found by its name and has the values of the file, and the keys are the variables'. Path-style is on where there is
     * an endpoint, unless the file says otherwise, and off for AWS.
     *
     * Edge cases:
     *
     * With no config file there is no Object store.
     */
    withRoot {
      root =>
        write(
          root.resolve("application.conf"),
          objectStore("archive", WORKING + ("access_key" -> "${ALTITUDE_A}") + ("secret_key" -> "${?ALTITUDE_S}")) +
            objectStore("\"Été 2\"", WORKING - "endpoint") +
            objectStore("second", WORKING + ("path_style" -> "false")) +
            objectStore("own", WORKING + ("endpoint" -> "\"https://my-photos.example.com\"")) +
            objectStore("region", WORKING + ("bucket" -> "nyc3") + ("endpoint" -> "\"https://nyc3.digitaloceanspaces.com\""))
        )
        val variables = Map("ALTITUDE_A" -> "key of a variable", "ALTITUDE_S" -> "secret of a variable")
        val stores = ObjectStore.allOf(Altitude.loadConfig(PROD, variables, root.toString))

        stores.keySet shouldBe Set("archive", "Été 2", "second", "own", "region")
        val archive = stores("archive")
        archive.name shouldBe "archive"
        archive.endpoint shouldBe Some(URI.create("https://s3.example.com"))
        archive.region shouldBe "eu-central-1"
        archive.bucket shouldBe "my-photos"
        archive.accessKey shouldBe "key of a variable"
        archive.secretKey shouldBe "secret of a variable"
        archive.isPathStyle shouldBe true

        stores("Été 2").endpoint shouldBe None
        stores("Été 2").isPathStyle shouldBe false
        stores("Été 2").secretKey shouldBe SECRET_KEY
        stores("second").isPathStyle shouldBe false
        stores("own").endpoint shouldBe Some(URI.create("https://my-photos.example.com"))
        stores("region").endpoint shouldBe Some(URI.create("https://nyc3.digitaloceanspaces.com"))
    }

    withRoot(root => ObjectStore.allOf(Altitude.loadConfig(PROD, noVariables, root.toString)) shouldBe empty)
  }

  test("An Object store that cannot work stops startup and names its key") {

    /**
     * Setup:
     *
     * Config files whose Object stores are each wrong in one way: a value that is missing, empty or a substitution of an unset
     * variable, one of the wrong type, an endpoint that is no web address or is a bucket's own address at a service that shows it
     * with the bucket's name in front, an unknown key, a name that is not allowed or is the one of This server, two names that
     * differ in case alone, and a section or an entry that is none.
     *
     * Assertions:
     *
     * Reading the Object stores throws, and the message has the full key of all that is wrong. No secret key or access key is in
     * it, or in the failure behind it.
     *
     * Edge cases:
     *
     * Loading the config alone passes: `make clear-db` does so with no variable.
     */
    val section = Const.Conf.OBJECT_STORES
    def archive(keys: (String, String)*) = objectStore("archive", WORKING ++ keys)

    val refused: Seq[(String, Seq[String])] = Seq(
      objectStore("archive", WORKING - "region" - "bucket") -> Seq("archive.region", "archive.bucket"),
      archive("bucket" -> "\" \"") -> Seq("archive.bucket"),
      archive("endpoint" -> "\"\"") -> Seq("archive.endpoint"),
      archive("access_key" -> "${ALTITUDE_UNSET}") -> Seq("archive.access_key"),
      archive("secret_key" -> "${?ALTITUDE_UNSET}") -> Seq("archive.secret_key"),
      archive("endpoint" -> "${ALTITUDE_UNSET}") -> Seq("archive.endpoint"),
      archive("path_style" -> "${ALTITUDE_UNSET}") -> Seq("archive.path_style"),
      archive("region" -> "[eu]") -> Seq("archive.region"),
      archive("secret_key" -> s"{ a = $SECRET_KEY }") -> Seq("archive.secret_key"),
      archive("path_style" -> SECRET_KEY) -> Seq("archive.path_style"),
      archive("endpoint" -> "s3.example.com") -> Seq("archive.endpoint"),
      archive("endpoint" -> "\"ftp://s3.example.com\"") -> Seq("archive.endpoint"),
      archive("endpoint" -> s"\"https://me:$SECRET_KEY@s3.example.com\"") -> Seq("archive.endpoint"),
      archive("endpoint" -> "\"https://my-photos.nyc3.digitaloceanspaces.com\"") -> Seq("archive.endpoint"),
      archive("endpoint" -> "\"https://My-Photos.s3.amazonaws.com\"", "path_style" -> "false") -> Seq("archive.endpoint"),
      archive("regoin" -> "eu") -> Seq("archive.regoin"),
      objectStore("s3.example", WORKING) -> Seq("s3.example", "s3.region"),
      objectStore("\"s3.example\"", WORKING) -> Seq("\"s3.example\""),
      objectStore("\"\"", WORKING) -> Seq("\"\""),
      objectStore("\"archive \"", WORKING) -> Seq("\"archive \""),
      objectStore("\"this server\"", WORKING) -> Seq("\"this server\""),
      objectStore("archive", WORKING) + objectStore("Archive", WORKING) -> Seq("archive", "Archive"),
      s"$section.archive = $SECRET_KEY" -> Seq("archive"),
      s"$section.archive = $${ALTITUDE_UNSET} { secret_key = $SECRET_KEY }" -> Seq("archive"),
      s"$section = $${ALTITUDE_UNSET} { archive { secret_key = $SECRET_KEY } }" -> Seq(""),
      s"$section = $SECRET_KEY" -> Seq("")
    )

    refused.foreach {
      (text, keys) =>
        withClue(s"[$text]: ") {
          withRoot {
            root =>
              write(root.resolve("application.conf"), text)
              val config = Altitude.loadConfig(PROD, noVariables, root.toString)

              val failure = the[Exception] thrownBy ObjectStore.allOf(config)
              keys.foreach(key => failure.getMessage should include(s"$section.$key".stripSuffix(".")))
              messagesOf(failure) shouldNot (include(SECRET_KEY).or(include(ACCESS_KEY)))
          }
        }
    }
  }

  test("Relative Data directory paths resolve beside the jar and absolute paths are used as given") {

    /**
     * Setup:
     *
     * A root path standing for the jar's folder, and the Data directory configured as a relative path, as the default, and as an
     * absolute path, the last also through `ALTITUDE_DATA_DIR`.
     *
     * Assertions:
     *
     * The relative paths resolve under the root path; the absolute one is used unchanged, wherever the root path is.
     */
    val root = new File(File.separator + "opt", "altitude").getAbsolutePath
    val absolute = new File(File.separator + "srv", "photos").getAbsolutePath
    def configOf(dir: String) = ConfigFactory.parseMap(Map(Const.Conf.FS_DATA_DIR -> dir).asJava)

    Altitude.dataPathOf(configOf("data"), root) shouldBe new File(root, "data").getPath
    Altitude.dataPathOf(configOf("var/altitude"), root) shouldBe new File(new File(root, "var"), "altitude").getPath
    Altitude.dataPathOf(ConfigFactory.defaultReference(), root) shouldBe new File(root, "data").getPath

    Altitude.dataPathOf(configOf(absolute), root) shouldBe absolute

    withRoot {
      jarFolder =>
        val config = Altitude.loadConfig(PROD, Map("ALTITUDE_DATA_DIR" -> absolute), jarFolder.toString)
        Altitude.dataPathOf(config, jarFolder.toString) shouldBe absolute
    }
  }

  test("An empty PostgreSQL password stops startup and names ALTITUDE_DB_POSTGRES_PASSWORD") {

    /**
     * Setup:
     *
     * The config of a start on PostgreSQL whose password variable is set but empty, as compose passes it when the `.env` file
     * sets none.
     *
     * Assertions:
     *
     * The check throws, and its message names the variable and the config key.
     *
     * Edge cases:
     *
     * A password that is set passes. On SQLite an empty PostgreSQL password is no failure: it is never used.
     */
    withRoot {
      root =>
        val onPostgres = Map("ALTITUDE_DB_ENGINE" -> "postgres")

        val empty = Altitude.loadConfig(PROD, onPostgres + ("ALTITUDE_DB_POSTGRES_PASSWORD" -> ""), root.toString)
        val failure = the[IllegalStateException] thrownBy Altitude.requirePostgresPassword(empty)
        failure.getMessage should include("ALTITUDE_DB_POSTGRES_PASSWORD")
        failure.getMessage should include(Const.Conf.POSTGRES_PASSWORD)

        val set = Altitude.loadConfig(PROD, onPostgres + ("ALTITUDE_DB_POSTGRES_PASSWORD" -> "s3cret"), root.toString)
        noException should be thrownBy Altitude.requirePostgresPassword(set)

        val onSqlite =
          Altitude.loadConfig(PROD, Map("ALTITUDE_DB_ENGINE" -> "sqlite", "ALTITUDE_DB_POSTGRES_PASSWORD" -> ""), root.toString)
        noException should be thrownBy Altitude.requirePostgresPassword(onSqlite)
    }
  }

  test("An invalid server port stops startup and names ALTITUDE_PORT") {

    /**
     * Setup:
     *
     * The config of a start whose `ALTITUDE_PORT` is a port number, and of starts where it is a word, an empty value, a fraction
     * and a number outside the range of ports.
     *
     * Assertions:
     *
     * A number from 0 to 65535 is the port, the variable's text read as a number. Every other value throws, naming the config
     * key, the value as it was given and the variable to set.
     *
     * Edge cases:
     *
     * The ends of the range pass: 0 asks the system for any free port. -1 and 65536 are refused.
     */
    withRoot {
      root =>
        def portOf(value: String): Int =
          Altitude.serverPortOf(Altitude.loadConfig(PROD, Map("ALTITUDE_PORT" -> value), root.toString))

        portOf("9090") shouldBe 9090
        portOf("0") shouldBe 0
        portOf("65535") shouldBe 65535
        Altitude.serverPortOf(Altitude.loadConfig(PROD, noVariables, root.toString)) shouldBe 8080

        Seq("eighty-eighty", "", "80.5", "-1", "65536").foreach {
          value =>
            withClue(s"[$value]: ") {
              val failure = the[IllegalStateException] thrownBy portOf(value)
              failure.getMessage should include(Const.Conf.SERVER_PORT)
              failure.getMessage should include(s"\"$value\"")
              failure.getMessage should include("ALTITUDE_PORT")
            }
        }
    }
  }

  test("An unknown look stops startup and names ALTITUDE_UI_LOOK") {

    /**
     * Setup:
     *
     * The config of a start with no `ALTITUDE_UI_LOOK`, of starts where it names each look, and of starts where it is a word that
     * names none, a look's name in capitals and an empty value.
     *
     * Assertions:
     *
     * With no variable the look is the default one. A look's name is that look. Every other value throws, naming the config key,
     * the value as it was given, the variable to set and the names it may take.
     *
     * Edge cases:
     *
     * `prepareConfig`, which a start runs before it opens anything, refuses the unknown name too.
     */
    withRoot {
      root =>
        def configOf(value: String) = Altitude.loadConfig(PROD, Map("ALTITUDE_UI_LOOK" -> value), root.toString)

        Altitude.lookOf(Altitude.loadConfig(PROD, noVariables, root.toString)) shouldBe Look.Default
        Look.values.foreach(look => Altitude.lookOf(configOf(look.name)) shouldBe look)

        Seq("neon", "DARKROOM", "").foreach {
          value =>
            withClue(s"[$value]: ") {
              val failure = the[IllegalStateException] thrownBy Altitude.lookOf(configOf(value))
              failure.getMessage should include(Const.Conf.UI_LOOK)
              failure.getMessage should include(s"\"$value\"")
              failure.getMessage should include("ALTITUDE_UI_LOOK")
              Look.values.foreach(look => failure.getMessage should include(look.name))
            }
        }

        an[IllegalStateException] should be thrownBy Altitude.prepareConfig(configOf("neon"))
    }
  }

  test("An empty host or Data directory stops startup and names the environment variable") {

    /**
     * Setup:
     *
     * The config of starts whose `ALTITUDE_HOST` or `ALTITUDE_DATA_DIR` is set but empty, or blank, as a compose file passes a
     * variable whose own substitution names nothing, and of starts whose config file sets the key to an empty value.
     *
     * Assertions:
     *
     * Each throws, naming the config key and the variable to set. An empty value does not pass for a setting: an empty host would
     * be the loopback address to the JDK, so a container would answer its own health check and nobody else, and an empty Data
     * directory would be the jar's own folder.
     *
     * Edge cases:
     *
     * With neither variable set, the defaults pass: `localhost`, and `data` under the jar's folder.
     */
    withRoot {
      root =>
        def configOf(variables: (String, String)*) = Altitude.loadConfig(PROD, variables.toMap, root.toString)

        Altitude.serverHostOf(configOf()) shouldBe "localhost"
        Altitude.serverHostOf(configOf("ALTITUDE_HOST" -> "0.0.0.0")) shouldBe "0.0.0.0"
        Altitude.dataPathOf(configOf(), root.toString) shouldBe root.resolve("data").toString

        Seq("", "  ").foreach {
          value =>
            withClue(s"[$value]: ") {
              val noHost = the[IllegalStateException] thrownBy Altitude.serverHostOf(configOf("ALTITUDE_HOST" -> value))
              noHost.getMessage should include(Const.Conf.SERVER_HOST)
              noHost.getMessage should include("ALTITUDE_HOST")

              val noData = the[IllegalStateException] thrownBy
                Altitude.dataPathOf(configOf("ALTITUDE_DATA_DIR" -> value), root.toString)
              noData.getMessage should include(Const.Conf.FS_DATA_DIR)
              noData.getMessage should include("ALTITUDE_DATA_DIR")
            }
        }

        write(root.resolve("application.conf"), s"""${Const.Conf.SERVER_HOST}=""\n${Const.Conf.FS_DATA_DIR}=""\n""")
        an[IllegalStateException] should be thrownBy Altitude.serverHostOf(configOf())
        an[IllegalStateException] should be thrownBy Altitude.dataPathOf(configOf(), root.toString)
    }
  }

  test("SQLite warns about network shares, host directories mounted into containers, and FUSE mounts") {

    /**
     * Setup:
     *
     * The file store types of NFS, SMB, 9p, virtiofs and FUSE mounts, the `fakeowner` type of a host folder under Docker Desktop
     * for Mac, and those of local disks, each as the type of the SQLite database's folder.
     *
     * Assertions:
     *
     * Each of the former has a warning that names the folder and the type; a local disk has none. The warning says the same of
     * every type, and what it says holds for each: the type is not a local disk's own, be it a network share, a host folder
     * shared into a container or a mount through FUSE.
     *
     * Edge cases:
     *
     * Every `fuse` type warns, whatever follows the prefix: `fuseblk`, a local NTFS or exFAT disk mounted through FUSE, is no
     * network share, and the warning does not call it one. A type is recognised in any case. A type that merely contains one of
     * the names does not warn.
     */
    val dir = Path.of(File.separator + "data", "db")

    Seq(
      "nfs",
      "nfs4",
      "cifs",
      "smb3",
      "9p",
      "virtiofs",
      "fakeowner",
      "fuse",
      "fuse.sshfs",
      "fuse.grpcfuse",
      "fuseblk",
      "NFS4",
      "Fuse.osxfs",
      "FakeOwner")
      .foreach {
        fileStoreType =>
          withClue(s"[$fileStoreType]: ") {
            val warning = Altitude.sqliteDiskWarning(dir, fileStoreType)
            warning should not be empty
            warning.get should include(dir.toString)
            warning.get should include(fileStoreType)
            warning.get should include(
              "which is not a local disk's own: a network share, a host folder shared into a container, or a mount through FUSE")
          }
      }

    Seq("ext4", "xfs", "btrfs", "zfs", "overlay", "tmpfs", "apfs", "NTFS", "nfsd", "ext4-nfs", "fakeowners", "").foreach {
      fileStoreType =>
        withClue(s"[$fileStoreType]: ") {
          Altitude.sqliteDiskWarning(dir, fileStoreType) shouldBe None
        }
    }
  }
}
