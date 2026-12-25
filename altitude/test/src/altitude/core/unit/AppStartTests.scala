package altitude.core.unit

import altitude.test.ChildJvm
import altitude.test.IntegrationTestUtil
import altitude.test.TestAltitudeApp
import altitude.test.TestContext
import altitude.test.TestFocus
import com.typesafe.config.ConfigValueFactory
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.concurrent.Eventually.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Seconds
import org.scalatest.time.Span

import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.Altitude
import altitude.core.Const
import altitude.core.Environment
import altitude.core.RequestContext
import altitude.core.TempFolder
import altitude.core.models.AssetImage
import altitude.core.models.BackupFormat
import altitude.core.service.backup.BackupWriter

/**
 * A start that fails, and a Server restore, as a process: `altitude.core.App` run in a second JVM as prod, on SQLite in a scratch
 * Data directory, with the test run's model files and the prod logging configuration.
 */
@DoNotDiscover class AppStartTests extends AnyFunSuite with TestFocus {

  /** The exit code and output of `App`, started with `variables` over a scratch Data directory that `f` then inspects */
  private def startOf[T](variables: (String, String)*)(f: (Int, String, Path) => T): T =
    startWith(Seq.empty, Seq.empty, variables*)(f)

  /** [[startOf]], the second JVM given `jvmOptions` of its own and `App` its `arguments` too */
  private def startWith[T](jvmOptions: Seq[String], arguments: Seq[String], variables: (String, String)*)(
      f: (Int, String, Path) => T): T = {
    val data = Files.createTempDirectory("app-start")
    try {
      val (exitCode, output) = ChildJvm.run(
        "altitude.core.App",
        arguments,
        ChildJvm.prodOver(data, variables*),
        jvmOptions = ChildJvm.PROD_LOGGING +: jvmOptions
      )
      withClue(output) {
        f(exitCode, output, data)
      }
    } finally FileUtils.deleteDirectory(data.toFile)
  }

  /** A config file with an Object store named `archive`, whose keys are substitutions of two `ALTITUDE_ARCHIVE_` variables */
  private def withObjectStore[T](f: Path => T): T = {
    val file = Files.createTempFile("object-store", ".conf")
    try {
      Files.writeString(
        file,
        s"""${Const.Conf.OBJECT_STORES}.archive {
           |  region = eu-central-1
           |  bucket = my-photos
           |  access_key = $${ALTITUDE_ARCHIVE_ACCESS_KEY}
           |  secret_key = $${ALTITUDE_ARCHIVE_SECRET_KEY}
           |}""".stripMargin
      )
      f(file)
    } finally Files.delete(file)
  }

  private def filesIn(dir: Path): List[Path] = Using.resource(Files.list(dir))(_.iterator().asScala.toList)

  test("Startup exits with status 1 and logs the reason when the port is in use") {

    /**
     * Setup:
     *
     * A port of the loopback address that the test itself listens on, and a second JVM started as the server on that port. Its
     * start gets as far as a start can: the database, the models, the actor system, the queues and the startup tasks are all
     * running when the HTTP server fails to bind.
     *
     * Assertions:
     *
     * The process ends by itself, with status 1, and its log holds one ERROR line that says Altitude could not start and why. It
     * does not stay up with no server, kept alive by the actor system's threads.
     *
     * Edge cases:
     *
     * The instance the start had built is cleaned up on the way out: the exit runs the stop's cleanup.
     */
    Using.resource(new ServerSocket(0, 1, InetAddress.getLoopbackAddress)) {
      taken =>
        startOf("ALTITUDE_HOST" -> "127.0.0.1", "ALTITUDE_PORT" -> taken.getLocalPort.toString) {
          (exitCode, output, _) =>
            exitCode shouldBe 1
            output should include("ERROR")
            output should include("Altitude could not start: ")
            output should include("Address already in use")
            output should include("Cleaned up")
            (output should not).include("Altitude is listening")
        }
    }
  }

  test("An invalid value in the config stops startup before the database or models open") {

    /**
     * Setup:
     *
     * A second JVM started as the server with `ALTITUDE_PORT` set to a word, then to an empty value, then to a number out of
     * range, then with a cap on the import threads below the minimum, and then with a word for the Secure cookies flag. Each is
     * over an empty scratch Data directory.
     *
     * Assertions:
     *
     * Each process ends with status 1 and an ERROR line that says Altitude could not start and names what is wrong: the variable
     * and its value for the port, else the key. The Data directory is still empty: the whole config is checked before a database
     * is made or migrated, a model is opened or the actor system exists.
     */
    val refused = Seq(
      ("ALTITUDE_PORT", "eighty-eighty", Seq("ALTITUDE_PORT", "\"eighty-eighty\"")),
      ("ALTITUDE_PORT", "", Seq("ALTITUDE_PORT", "\"\"")),
      ("ALTITUDE_PORT", "70000", Seq("ALTITUDE_PORT", "\"70000\"")),
      ("ALTITUDE_IMPORT_PARALLELISM_MAX", "1", Seq(Const.Conf.IMPORT_PARALLELISM_MAX)),
      ("ALTITUDE_SECURE_COOKIES", "maybe", Seq(Const.Conf.SERVER_SECURE_COOKIES))
    )
    refused.foreach {
      (variable, value, named) =>
        withClue(s"$variable [$value]: ") {
          startOf(variable -> value) {
            (exitCode, output, data) =>
              exitCode shouldBe 1
              output should include("Altitude could not start: ")
              named.foreach(output should include(_))
              filesIn(data) shouldBe empty
          }
        }
    }
  }

  test("Startup exits and names the environment variable when the host or Data directory is empty") {

    /**
     * Setup:
     *
     * A second JVM started as the server with `ALTITUDE_HOST` set but empty, over an empty scratch Data directory, and another
     * with `ALTITUDE_DATA_DIR` set but empty.
     *
     * Assertions:
     *
     * Each process ends with status 1 and an ERROR line that says Altitude could not start and names the variable. The first
     * never binds the loopback address, which the JDK takes an empty host for, and its Data directory is still empty; the second
     * never uses the jar's own folder as its Data directory.
     */
    startOf("ALTITUDE_HOST" -> "") {
      (exitCode, output, data) =>
        exitCode shouldBe 1
        output should include("Altitude could not start: ")
        output should include("ALTITUDE_HOST")
        (output should not).include("Altitude is listening")
        filesIn(data) shouldBe empty
    }

    startOf("ALTITUDE_DATA_DIR" -> "") {
      (exitCode, output, _) =>
        exitCode shouldBe 1
        output should include("Altitude could not start: ")
        output should include("ALTITUDE_DATA_DIR")
        (output should not).include("Altitude is listening")
    }
  }

  test("An Object store with an unset variable stops startup before the database or models open") {

    /**
     * Setup:
     *
     * A second JVM started as the server with a config file whose one Object store takes both its keys from `ALTITUDE_`
     * variables, of which the process has the access key's alone.
     *
     * Assertions:
     *
     * The process ends with status 1 and an ERROR line that names the secret key's full key and not the access key's. The value
     * of the access key is not in the log, and the Data directory is still empty.
     */
    withObjectStore {
      file =>
        startOf(Environment.Variable.CONFIG -> file.toString, "ALTITUDE_ARCHIVE_ACCESS_KEY" -> "AKIAEXAMPLE") {
          (exitCode, output, data) =>
            exitCode shouldBe 1
            output should include("Altitude could not start: ")
            output should include(s"${Const.Conf.OBJECT_STORES}.archive.secret_key")
            (output should not).include("archive.access_key")
            (output should not).include("AKIAEXAMPLE")
            filesIn(data) shouldBe empty
        }
    }
  }

  test("A start that logs its whole config leaves out the keys of the Object stores") {

    /**
     * Setup:
     *
     * A second JVM started as the server with an Object store whose keys are in `ALTITUDE_` variables, and with Pekko set to log
     * the config it is given. The start gets as far as the HTTP server, whose port the test itself listens on.
     *
     * Assertions:
     *
     * The log has the config and names the Object store. The value of neither key is in it.
     */
    Using.resource(new ServerSocket(0, 1, InetAddress.getLoopbackAddress)) {
      taken =>
        withObjectStore {
          file =>
            Files.writeString(file, "\npekko.log-config-on-start = on", StandardOpenOption.APPEND)
            startOf(
              Environment.Variable.CONFIG -> file.toString,
              "ALTITUDE_ARCHIVE_ACCESS_KEY" -> "AKIAEXAMPLE",
              "ALTITUDE_ARCHIVE_SECRET_KEY" -> "wJalrEXAMPLEKEY",
              "ALTITUDE_HOST" -> "127.0.0.1",
              "ALTITUDE_PORT" -> taken.getLocalPort.toString
            ) {
              (_, output, _) =>
                output should include("\"log-config-on-start\"")
                output should include("Object store [archive]")
                output shouldNot (include("AKIAEXAMPLE").or(include("wJalrEXAMPLEKEY")))
            }
        }
    }
  }

  test("Startup empties only the server's own temporary directory") {

    /**
     * Setup:
     *
     * Two scratch folders, each holding a file left by a killed run and each the temp folder of a second JVM started as the
     * server: the first with the property that says the folder is the server's own, as the Docker image passes it, the second
     * without. Each start then fails on an invalid port number.
     *
     * Assertions:
     *
     * The first start removed the leftover and kept the folder; the second, whose temp folder may be the system's shared one,
     * removed nothing.
     */
    def leftoverAfterStart(own: Boolean): Boolean = {
      val tmp = Files.createTempDirectory("app-start-tmp")
      try {
        val leftover = Files.writeString(tmp.resolve("undertow123upload"), "a spooled upload")
        val options = Seq(s"-Djava.io.tmpdir=$tmp") ++ Option.when(own)(s"-D${TempFolder.OWN}=true")
        startWith(options, Seq.empty, "ALTITUDE_PORT" -> "no-port") {
          (exitCode, _, _) =>
            exitCode shouldBe 1
            Files.isDirectory(tmp) shouldBe true
            Files.exists(leftover)
        }
      } finally FileUtils.deleteDirectory(tmp.toFile)
    }

    leftoverAfterStart(own = true) shouldBe false
    leftoverAfterStart(own = false) shouldBe true
  }

  test("An invalid environment stops startup and is reported in the log") {

    /**
     * Setup:
     *
     * A second JVM started as the server with no `altitude.env` property and an `ALTITUDE_ENV` that names no environment.
     *
     * Assertions:
     *
     * The process ends with status 1, and the refusal, which is thrown while `Environment` initializes, is in an ERROR line of
     * the log with the accepted values, not only in the stack trace of an `ExceptionInInitializerError` on stderr.
     */
    startOf(Environment.Variable.ENV -> "dve") {
      (exitCode, output, data) =>
        exitCode shouldBe 1
        output should include(
          """Altitude could not start: The ALTITUDE_ENV environment variable is "dve", which names no environment""")
        output should include(Environment.ACCEPTED.mkString(", "))
        filesIn(data) shouldBe empty
    }
  }

  test("An unknown database engine stops startup and is named in the log") {

    /**
     * Setup:
     *
     * A second JVM started as the server with `ALTITUDE_DB_ENGINE` set to an engine that Altitude does not support.
     *
     * Assertions:
     *
     * The process ends with status 1 and an ERROR line that says Altitude could not start and names the engine.
     */
    startOf("ALTITUDE_DB_ENGINE" -> "oracle") {
      (exitCode, output, _) =>
        exitCode shouldBe 1
        output should include("Altitude could not start: Unknown datasource [oracle]")
    }
  }

  // On Windows a process still has the second JVM's log open when it is deleted
  test("The restore command loads a Backup and ends, and the server then starts and makes the Previews", Flaky) {

    /**
     * Setup:
     *
     * A Backup, without Previews, of an instance on SQLite that is set up and has a photo. `App` in a second JVM with `--restore`
     * and the Backup's path, relative to the directory that it runs in, over a Data directory that does not exist. Then `App`
     * with no arguments over the same one.
     *
     * Assertions:
     *
     * The first process ends by itself with status 0 and never listens, and there is no Preview yet. The second listens, is set
     * up, as the original is, and makes the photo's Preview with the bytes that it had.
     */
    val scratch = Files.createTempDirectory("app-restore")
    try {
      val destination = Files.createDirectory(scratch.resolve("backups"))
      val config = Altitude
        .testConfig(Some(Const.DbEngineName.SQLITE))
        .withValue(Const.Conf.TEST_DIR, ConfigValueFactory.fromAnyRef(scratch.resolve("original").toString))
        .withValue(Const.Conf.FS_DATA_DIR, ConfigValueFactory.fromAnyRef(scratch.resolve("original/data").toString))
      val data = scratch.resolve("restored")
      val original = TestAltitudeApp.build(config)
      val (backup, preview, previewBytes) =
        try {
          original.txManager.withTransaction(original.DAO.systemMetadata.setInitialized())
          val context = new TestContext(original)
          val library = context.persistRepository()
          val staged = original.service.staging.stage(IntegrationTestUtil.generateRandomImagBytesBgr(150))
          val photo = original.service.library.addAsset(original.service.library.fileToAsset("beach.png", staged))
          val preview = context.storedImage(photo.persistedId, AssetImage.Preview(None))
          val backup = new BackupWriter(original, destination)
            .write(
              BackupWriter.Options(BackupFormat.Incremental, leavesOutPreviews = true),
              Map(library.persistedId -> original.service.asset.getOriginals),
              (_, _) => ())
            .backup
          (backup, data.resolve(Path.of(original.dataPath).relativize(preview)), Files.readAllBytes(preview))
        } finally {
          TestAltitudeApp.shutDown(original)
          RequestContext.clear()
        }

      val (exitCode, output) = ChildJvm.run(
        "altitude.core.App",
        Seq("--restore", backup.name),
        ChildJvm.prodOver(data),
        directory = Some(destination),
        jvmOptions = Seq(ChildJvm.PROD_LOGGING))
      withClue(output) {
        exitCode shouldBe 0
        (output should not).include("Altitude is listening")
        Files.exists(preview) shouldBe false
      }

      Using.resource(
        ChildJvm.start("altitude.core.App", Seq.empty, ChildJvm.prodOver(data), jvmOptions = Seq(ChildJvm.PROD_LOGGING))) {
        server =>
          eventually(timeout(Span(60, Seconds)), interval(Span(1, Seconds))) {
            server.output should include("Altitude is listening")
            Files.exists(preview) shouldBe true
          }
          Files.readAllBytes(preview) shouldBe previewBytes
          (server.output should not).include("Altitude is not set up yet")
      }
    } finally FileUtils.deleteDirectory(scratch.toFile)
  }

  test("Arguments that are not understood, and a restore that is refused, end with status 1") {

    /**
     * Setup:
     *
     * `App` in a second JVM over an empty Data directory, with arguments that it does not know, with too few or too many, and
     * with paths that lead to no Backup, one of them with the option to skip damaged files.
     *
     * Assertions:
     *
     * Each process ends with status 1 and leaves the Data directory empty. Its log has the accepted arguments, or the path that
     * is wrong, and no stack trace.
     */
    val usage = "--restore <path> [--skip-damaged]"
    Seq(
      Seq("--restor", "backup") -> usage,
      Seq("--restore") -> usage,
      Seq("--restore", "") -> usage,
      Seq("--restore", "backup", "another") -> usage,
      Seq("--skip-damaged") -> usage,
      Seq("--restore", "--skip-damaged") -> usage,
      Seq("--restore", "~/backup") -> "~/backup",
      Seq("--restore", "no-such-backup") -> Path.of("no-such-backup").toAbsolutePath.toString,
      Seq("--skip-damaged", "--restore", "no-such-backup") -> Path.of("no-such-backup").toAbsolutePath.toString
    ).foreach {
      (arguments, expected) =>
        withClue(s"$arguments: ") {
          startWith(Seq.empty, arguments) {
            (exitCode, output, data) =>
              exitCode shouldBe 1
              output should include(expected)
              (output should not).include("\tat ")
              filesIn(data) shouldBe empty
          }
        }
    }
  }
}
