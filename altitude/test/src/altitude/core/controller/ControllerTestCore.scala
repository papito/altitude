package altitude.core.controller

import altitude.test.{ IntegrationTestUtil, SwitchableFileStores, TestAltitudeApp, TestContext, TestFocus }
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.undertow.Undertow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.IOException
import java.net.HttpCookie
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.scalatest.{ funsuite, BeforeAndAfterAll, BeforeAndAfterEach }
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.*
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import org.slf4j.LoggerFactory

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Try
import scala.util.Using

import altitude.core.{ Altitude, Api, App, RequestContext }
import altitude.core.Const as C
import altitude.core.models.{
  AccountType,
  Asset,
  ExternalFolder,
  ExternalFolderSpec,
  Permissions,
  Repository,
  SceneEmbedding,
  SceneEmbeddings,
  Storage,
  User
}
import altitude.core.models.Feature
import altitude.core.service.filestore.StorageState
import altitude.core.suites.SqliteSuiteBundle
import altitude.core.util.BatchOp
import altitude.core.util.Util

class ControllerTestCore extends funsuite.AnyFunSuite with BeforeAndAfterAll with BeforeAndAfterEach with TestFocus {

  App.newInstance = () => TestAltitudeApp.buildServed()

  val testApp: Altitude = SqliteSuiteBundle.testApp

  var testContext: TestContext = new TestContext(testApp)

  override def beforeEach(): Unit = {
    testContext = new TestContext(testApp)
    // The fixtures the test builds through the suite's instance act with every Permission; the server's requests have those of
    // their login
    RequestContext.permissions.value = Permissions.all

    // The server's requests write to the shared database, so it is reset before each test; this also marks it initialized
    SqliteSuiteBundle.setup()
    // The server's own instance shares the database; its snapshot must see the reseeded rows, not an earlier test's saves
    App.altitude.settings.load()
  }

  def uninitializeInstance(): Any = {
    testApp.isInitialized = false
    testApp.txManager.withTransaction {
      testApp.DAO.systemMetadata.setUninitialized()
    }
  }

  /**
   * A User or Guest without a grant gets one on the context Library before login. Set a narrower grant beforehand or use
   * [[loginAs]].
   */
  def login(): Unit = {
    val account = testContext.user
    for (repository <- testContext.repositories.headOption if account.accountType != AccountType.Admin) {
      if (testContext.grantOf(account, repository.persistedId).isEmpty) {
        val permissions = if (account.accountType == AccountType.Guest) Permissions.none else Permissions.all
        testContext.grant(account, repository, permissions)
      }
    }

    withServer(App)(host => testContext.cookies = cookiesOf(host, account))
  }

  /** The session cookies of `account` logged in, with the test password, to the server at `host` */
  def cookiesOf(host: String, account: User): Map[String, HttpCookie] = {
    val loginResponse = requests.post(
      s"$host/login",
      maxRedirects = 0,
      check = false,
      data = Map(
        "login" -> account.email,
        "password" -> TestContext.USER_PASSWORD
      ))

    loginResponse.statusCode shouldBe 302
    loginResponse.cookies
  }

  /** The session of a new account of `accountType` holding `permissions` in `library` */
  def sessionOf(
      host: String,
      library: Repository,
      accountType: AccountType,
      permissions: Permissions): Map[String, HttpCookie] = {
    val account = testContext.persistUser(Some(testContext.makeUser().copy(accountType = accountType)))
    testContext.grant(account, library, permissions)
    cookiesOf(host, account)
  }

  /**
   * Logs in a new account of `accountType` holding `permissions` in a new Library, and answers the Library's ID. An Admin holds
   * every Permission by type and a Guest none, so for them `permissions` must be all or none.
   */
  def loginAs(accountType: AccountType, permissions: Permissions): String = {
    require(accountType != AccountType.Admin || permissions == Permissions.all, "An Admin holds every Permission")
    require(accountType != AccountType.Guest || permissions.isEmpty, "A Guest holds no Permission")
    val account: User = testContext.persistUser(Some(testContext.makeUser().copy(accountType = accountType)))
    val repository = testContext.persistRepository()
    if (accountType != AccountType.Admin) testContext.grant(account, repository, permissions)
    login()
    repository.persistedId
  }

  /** The body field of a form that says which flags it showed as on, so that one of them left out is turned off */
  def flagsShown(on: Feature*): (String, ujson.Value) = Api.Field.FLAGS_SHOWN -> ujson.Str(on.map(_.setting).mkString(","))

  /** The body fields of a form that shows a checkbox for each Feature, as a browser sends it with those of `on` checked */
  def featureFields(on: Feature*): Map[String, ujson.Value] =
    (flagsShown(Feature.values*) :: on.toList.map(_.setting -> ujson.Str("true"))).toMap

  /** The Features whose checkbox the form has, each with whether it is checked */
  def featuresAsked(html: String): Map[Feature, Boolean] =
    Feature.values.flatMap {
      feature =>
        s"""<input type="checkbox"[^>]*name="${feature.setting}"[^>]*>""".r
          .findFirstIn(html)
          .map(box => feature -> box.contains(" checked"))
    }.toMap

  /** The Features that the server has on in a Library */
  def featuresOn(library: Repository): Set[Feature] =
    RequestContext.repository.withValue(Some(library))(App.altitude.settings.library.features)

  /** A new Library under `name` that `account` can see: a User with every Permission, a Guest with none */
  def addLibrary(name: String, account: User): Repository = {
    val library = testApp.service.repository.addRepository(name = name, storage = Storage.ThisServer)
    account.accountType match {
      case AccountType.Admin =>
      case AccountType.User => testContext.grant(account, library)
      case AccountType.Guest => testContext.grant(account, library, Permissions.none)
    }
    library
  }

  /** The server's own file stores, by which a test answers for its Object store */
  def serverFileStores: SwitchableFileStores = TestAltitudeApp.fileStoresOf(App.altitude)

  /**
   * Has the server look for the Library's files on an Object store where nothing listens, so that the Library is Unreachable,
   * unless the test answers for it: [[serverFileStores]] with its `markerFor` makes it Reachable. The fixtures come first, as
   * their files stay on the disk. Answers the Library as it is then.
   */
  def keepOnObjectStore(library: Repository): Repository = {
    val changed = testContext.keepOnObjectStore(library, isMarked = false)
    // A login may have cached the Library
    App.altitude.clearState()
    changed
  }

  /** [[keepOnObjectStore]], once the server has found the Library Unreachable */
  def cutOff(library: Repository): Repository = {
    val changed = keepOnObjectStore(library)
    eventually(serverFileStores.stateOf(changed) shouldBe a[StorageState.Unreachable])
    changed
  }

  protected def eventually[T](f: => T): T =
    Eventually.eventually(Eventually.timeout(Span(60, Seconds)), Eventually.interval(Span(100, Millis)))(f)

  /**
   * An External folder of the context Library on a fresh, empty directory, deleted when the tests end. Its owner is the context
   * account, or a new Admin if that account is not one, since only an Admin may own one.
   */
  def addExternalFolder(name: String): ExternalFolder = {
    val directory = Files.createTempDirectory("altitude-external-folder")
    directory.toFile.deleteOnExit()
    // Added without the test context, which can return its account only while it has just one
    val owner =
      if (RequestContext.getAccount.accountType == AccountType.Admin) RequestContext.getAccount
      else testApp.service.user.add(testContext.makeAdminUser(), TestContext.USER_PASSWORD)
    RequestContext.account.withValue(Some(owner)) {
      testApp.service.externalFolder.add(ExternalFolderSpec(name, directory.toString))
    }
  }

  /** This many assets of the External folder, each from a random image in its directory, deleted when the tests end */
  def addExternalAssets(externalFolder: ExternalFolder, count: Int): List[Asset] =
    importImages(externalFolder, List.fill(count)(s"${UUID.randomUUID}.png"))

  /** One such asset, from an image in the new directory `below` the External folder's, or directly in the folder's if empty */
  def addExternalAsset(externalFolder: ExternalFolder, below: String = ""): Asset = {
    val directory = Files.createDirectories(Path.of(externalFolder.path, below))
    if (below.nonEmpty) directory.toFile.deleteOnExit()
    importImages(externalFolder, List(Path.of(below, s"${UUID.randomUUID}.png").toString.replace('\\', '/'))).head
  }

  private def importImages(externalFolder: ExternalFolder, relPaths: List[String]): List[Asset] = {
    for (relPath <- relPaths) {
      val file = Files.write(Path.of(externalFolder.path, relPath), IntegrationTestUtil.generateRandomImagBytesBgr(30))
      file.toFile.deleteOnExit()
    }
    testContext.importExternal(externalFolder, relPaths*).map(_.left.toOption.get)
  }

  /**
   * How many lines starting with `prefix` the logger of `source` writes at DEBUG while the block runs, the server's requests
   * included. Tests count a service's calls with it. Meanwhile its lines are only counted, not printed to the console.
   */
  def debugLinesDuring(source: Class[?], prefix: String)(block: => Unit): Int = {
    val logger = LoggerFactory.getLogger(source).asInstanceOf[Logger]
    val appender = ListAppender[ILoggingEvent]()
    val level = logger.getLevel
    val additive = logger.isAdditive
    appender.start()
    logger.addAppender(appender)
    logger.setLevel(Level.DEBUG)
    logger.setAdditive(false)
    try block
    finally {
      logger.detachAppender(appender)
      logger.setLevel(level)
      logger.setAdditive(additive)
    }
    appender.list.asScala.count(_.getFormattedMessage.startsWith(prefix))
  }

  /** A request to `url` for rows of cells with `body`, sent as `contentType`, by the session of `cookies` */
  def postRows(
      url: String,
      body: String,
      cookies: Map[String, HttpCookie] = testContext.cookies,
      contentType: String = "application/json"): requests.Response =
    requests.post(url, headers = Map("Content-Type" -> contentType), data = body, cookies = cookies, check = false)

  /** The rows of the assets from `url`, as the client asks for them: their IDs in one JSON array */
  def rowsOf(url: String, assetIds: Seq[String], cookies: Map[String, HttpCookie] = testContext.cookies): requests.Response =
    postRows(url, ujson.write(ujson.Obj(Api.Field.ASSET_IDS -> assetIds)), cookies)

  private val rowEntry = """(?s)<template data-app-asset-id="([^"]*)">(.*?)</template>""".r

  /** The entries of an answer with rows of cells, in order, each as its asset's ID and content; the answer must hold nothing else */
  def rowEntriesOf(answer: requests.Response): List[(String, String)] = {
    answer.statusCode shouldBe 200
    answer.headers("content-type").head should include("text/html")
    val text = answer.text()
    withClue(s"Only entries in: $text\n")(rowEntry.replaceAllIn(text, "").replace("<!doctype html>", "").trim shouldBe "")
    rowEntry.findAllMatchIn(text).map(entry => entry.group(1) -> entry.group(2)).toList
  }

  /** The server's embedding of a description, which a Describe search's fixtures are placed around */
  def embeddingOf(description: String): SceneEmbedding = App.altitude.describeEmbedder.embed(description).get

  /**
   * An asset with no file whose SigLIP 2 Scene embedding is at `cosine` to the description's. The default Describe match
   * threshold is a cosine of 0.066.
   */
  def lookingLike(description: String, cosine: Double, seed: Int, isTriaged: Boolean = false): Asset =
    testContext.insertAsset(
      testContext
        .makeAsset(isTriaged = isTriaged)
        .copy(sceneEmbeddings = SceneEmbeddings(siglip2 = Some(TestContext.atCosine(embeddingOf(description), cosine, seed)))))

  /** The method of a Batch op's submit route. The adds' is the one their dialogs for picked assets submit to, a PUT. */
  def submitMethodOf(op: BatchOp): String = op match {
    case BatchOp.AddToAlbum | BatchOp.AddToLocation => "PUT"
    case _ => "POST"
  }

  def lastActiveRepoIdOf(user: User): Option[String] =
    testApp.service.user.getById(user.persistedId).lastActiveRepoId

  /** Use a trigger to detect each account-row update. Two writes within one millisecond can leave the same `updated_at`. */
  def writesAccount(user: User)(f: => Unit): Boolean = {
    assume(testApp.dataSourceType == C.DbEngineName.SQLITE, "The trigger is SQLite's")
    def run(sql: String): Unit = testApp.txManager.withTransaction(testApp.DAO.user.updateByBySql(sql, Nil): Unit)
    val written = s"account_written_${Util.randomStr().toLowerCase}"

    run(s"CREATE TABLE $written (id TEXT NOT NULL)")
    try {
      run(s"CREATE TRIGGER ${written}_note AFTER UPDATE ON account BEGIN INSERT INTO $written (id) VALUES (new.id); END")
      try f
      finally run(s"DROP TRIGGER ${written}_note")

      testApp.txManager.asReadOnly {
        testApp.DAO.user.manyBySqlQuery(s"SELECT id FROM $written WHERE id = ?", List(user.persistedId)).nonEmpty
      }
    } finally run(s"DROP TABLE $written")
  }

  /**
   * Loads `path`, a full page of `repo`, with `other` recorded as the user's last active Library beforehand: the page answers 200
   * and records `repo` by writing the account, and a reload writes nothing
   */
  def assertPageRecords(host: String, user: User, path: String, repo: Repository, other: Repository): Unit =
    withClue(s"[$path]: ") {
      def load(): Unit = requests.get(s"$host/$path", cookies = testContext.cookies, check = false).statusCode shouldBe 200

      testApp.service.user.rememberLastActiveRepository(user, other.persistedId)
      writesAccount(user)(load()) shouldBe true
      lastActiveRepoIdOf(user) shouldBe Some(repo.persistedId)

      writesAccount(user)(load()) shouldBe false
      lastActiveRepoIdOf(user) shouldBe Some(repo.persistedId)
    }

  /**
   * Posts over a socket of the test's own and answers the status the server sends, if it sends one, read while the body is still
   * going out. A server that refuses a body it has not read answers and closes before the client is done, which an HTTP client
   * reports as a broken connection, not as the answer.
   *
   * @param declaredLength
   *   the `Content-Length` the request states, which need not match what is sent; without one the body is chunked
   * @param body
   *   what is sent of the body, in pieces of 8 KB, a chunk each when the body is chunked
   */
  def rawPostStatus(
      host: String,
      path: String,
      contentType: String,
      body: Array[Byte],
      declaredLength: Option[Long]): Option[Int] = {
    val address = URI.create(host)
    Using.resource(new Socket(address.getHost, address.getPort)) {
      socket =>
        socket.setSoTimeout(30000)
        val status = Future {
          val line = new BufferedReader(new InputStreamReader(socket.getInputStream, StandardCharsets.US_ASCII)).readLine()
          Option(line).flatMap(_.split(" ").lift(1)).flatMap(_.toIntOption)
        }(using ExecutionContext.global)

        def ascii(text: String): Array[Byte] = text.getBytes(StandardCharsets.US_ASCII)
        val framing = declaredLength.fold("Transfer-Encoding: chunked")(length => s"Content-Length: $length")
        val out = socket.getOutputStream
        try {
          out.write(
            ascii(s"POST $path HTTP/1.1\r\nHost: ${address.getAuthority}\r\nContent-Type: $contentType\r\n$framing\r\n\r\n"))
          body.grouped(8192).foreach {
            piece =>
              if (declaredLength.isEmpty) out.write(ascii(s"${piece.length.toHexString}\r\n"))
              out.write(piece)
              if (declaredLength.isEmpty) out.write(ascii("\r\n"))
              out.flush()
          }
          if (declaredLength.isEmpty) out.write(ascii("0\r\n\r\n"))
          out.flush()
        } catch {
          case _: IOException => ()
        }
        Try(Await.result(status, 30.seconds)).toOption.flatten
    }
  }

  /** An open WebSocket: the messages it was sent, in order, and the status code it closes with */
  final case class OpenSocket(socket: WebSocket, messages: LinkedBlockingQueue[String], closedWith: CompletableFuture[Int]) {

    /** The next message, waiting up to a minute for it */
    def next(): String =
      Option(messages.poll(60, TimeUnit.SECONDS)).getOrElse(throw new AssertionError("The socket was sent no message"))
  }

  /** Opens the WebSocket at `path` with `cookies` and an optional Origin: the open socket, or the response refusing it */
  def openSocket(
      host: String,
      cookies: Map[String, HttpCookie],
      path: String,
      origin: Option[String] = None): Either[HttpResponse[?], OpenSocket] = {
    val messages = new LinkedBlockingQueue[String]()
    val closedWith = new CompletableFuture[Int]()
    val listener = new WebSocket.Listener {
      // A message can come in parts
      private val parts = new StringBuilder

      override def onText(socket: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] = {
        parts.append(data)
        if (last) {
          messages.add(parts.toString)
          parts.clear()
        }
        // A WebSocket client receives one message per request, the closing one included
        socket.request(1)
        null
      }

      override def onClose(socket: WebSocket, statusCode: Int, reason: String): CompletionStage[?] = {
        closedWith.complete(statusCode)
        null
      }
    }
    val builder = HttpClient.newHttpClient().newWebSocketBuilder()
    if (cookies.nonEmpty) builder.header("Cookie", cookies.values.map(c => s"${c.getName}=${c.getValue}").mkString("; "))
    origin.foreach(builder.header("Origin", _))

    try {
      val socket = builder.buildAsync(URI.create(s"${host.replace("http://", "ws://")}$path"), listener).get(10, TimeUnit.SECONDS)
      Right(OpenSocket(socket, messages, closedWith))
    } catch {
      case e: ExecutionException =>
        e.getCause match {
          case refused: WebSocketHandshakeException => Left(refused.getResponse)
          case other => throw other
        }
    }
  }

  /** The first message of the WebSocket at `path`, or the status its handshake was refused with */
  def handshake(
      host: String,
      cookies: Map[String, HttpCookie],
      path: String,
      origin: Option[String] = None): Either[Int, String] =
    openSocket(host, cookies, path, origin) match {
      case Left(response) => Left(response.statusCode())
      case Right(open) =>
        try Right(open.next())
        finally open.socket.abort()
    }

  /**
   * Opens two sockets of the context account at `path` and logs it out of another session, which must close both with 1013 (try
   * again later). Then opens a third and sets the account's password, which must close it with 1008 (policy violation).
   */
  def assertSocketsCloseWithAccount(host: String, path: String): Unit = {
    val account = testContext.user
    val users = testApp.service.user
    val (_, otherToken, _) = users.loginAndSetUser(account.username, TestContext.USER_PASSWORD).get

    def open(): OpenSocket = {
      val socket = openSocket(host, testContext.cookies, path).toOption.get
      // Its first message means the feed's actor has the socket
      socket.next()
      socket
    }

    val sockets = List(open(), open())
    users.logout(otherToken)
    for (socket <- sockets) socket.closedWith.get(10, TimeUnit.SECONDS) shouldBe 1013

    val third = open()
    users.setPassword(testContext.persistAdmin().persistedId, account.persistedId, "password 2")
    third.closedWith.get(10, TimeUnit.SECONDS) shouldBe 1008
  }

  /**
   * Runs `f` against `app` served at the address it is given. With `requestThreads`, the server answers on that many threads:
   * with one, every request runs on the thread the request before it ran on.
   *
   * The system picks the port, so test runs in several worktrees do not collide.
   */
  def withServer[T](app: cask.main.Main, requestThreads: Option[Int] = None)(f: String => T): T = {
    val builder = Undertow.builder
      .addHttpListener(0, "localhost")
      .setHandler(app.defaultHandler)
    requestThreads.foreach(builder.setWorkerThreads)
    val server = builder.build

    server.start()

    try f(IntegrationTestUtil.addressOf(server))
    finally server.stop()
  }

}
