package altitude.test

import java.net.ConnectException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import org.apache.pekko.actor.Cancellable
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers.shouldBe
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import software.amazon.awssdk.http.HttpExecuteResponse
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest

import scala.concurrent.duration.Deadline
import scala.concurrent.duration.DurationLong
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

import altitude.core.Altitude
import altitude.core.models.Repository
import altitude.core.service.filestore.FileStores
import altitude.core.service.filestore.StorageState
import altitude.core.service.scan.ScanRounds

/**
 * The test instances' file stores: a test cuts the Object stores off ([[whileOut]], [[whileOutFrom]], [[answering]]) and has the
 * Unreachable Libraries checked again when it chooses ([[checkAgain]], [[comeBack]]), as none is by itself. The time that they go
 * by stands still until the test moves it ([[letPass]]), so a slow machine ends no wait.
 */
class SwitchableFileStores(app: Altitude) extends FileStores(app) {
  // Lazy, as the constructor of `FileStores` uses them, before the fields of this class are set
  private lazy val intercepted = new ConcurrentLinkedQueue[InterceptedHttp]()
  private lazy val putOff = new ConcurrentLinkedQueue[() => Unit]()
  private lazy val began = Deadline.now
  private val told = new ConcurrentHashMap[String, StorageState]()
  @volatile private var answer: Option[SdkHttpRequest => Option[HttpExecuteResponse]] = None
  @volatile private var passedMillis = 0L

  override protected def http(connections: Int): SdkHttpClient = {
    val http = new InterceptedHttp(super.http(connections))(request => answer.flatMap(_(request)))
    intercepted.add(http)
    http
  }

  override protected def schedule: ScanRounds.Schedule = (_, check) => {
    putOff.add(check)
    new Cancellable {
      override def cancel(): Boolean = putOff.remove(check)
      override def isCancelled: Boolean = !putOff.contains(check)
    }
  }

  override protected def now(): Deadline = began + passedMillis.millis

  override protected def retryPause: FiniteDuration = 50.millis

  /** Every attempt at a request so far, answered by the test or sent on */
  def requests: List[SdkHttpRequest] = intercepted.asScala.toList.flatMap(_.requests)

  /** Runs `f` while `answer` stands between the server and every Object store ([[InterceptedHttp]]) */
  def answering[A](answer: SdkHttpRequest => Option[HttpExecuteResponse])(f: => A): A = {
    this.answer = Some(answer)
    try f
    finally this.answer = None
  }

  /** Runs `f` while no Object store can be connected to */
  def whileOut[A](f: => A): A = answering(_ => cutOff())(f)

  /**
   * Runs `f` with an outage as [[whileOut]] has one, but from the first upload on to a name that has `part` in it, until `f`
   * calls what it is given
   */
  def whileOutFrom[A](part: String)(f: (() => Unit) => A): A = {
    val isOut = new AtomicReference[Option[Boolean]](None)
    answering {
      request =>
        if (request.method == SdkHttpMethod.PUT && request.encodedPath.contains(part)) isOut.compareAndSet(None, Some(true))
        if (isOut.get.contains(true)) cutOff() else None
    }(f(() => isOut.set(Some(false))))
  }

  private def cutOff(): Nothing = throw new ConnectException("Cut off by the test")

  /** Has every Library checked whose next check was put off, as the interval would */
  def checkAgain(): Unit = Iterator.continually(putOff.poll()).takeWhile(_ != null).toList.foreach(_())

  /** Remembers what the app was told last of each Library, once it has queued what waited for that */
  override def onChange(listener: (String, StorageState) => Unit): Unit = super.onChange {
    (libraryId, state) =>
      listener(libraryId, state)
      told.put(libraryId, state): Unit
  }

  /**
   * Has the Library, whose Object store works again, found Reachable, and what waited for it queued. One that has just become
   * Unreachable has no check put off yet, so a single [[checkAgain]] could miss it.
   */
  def comeBack(library: Repository): Unit =
    Eventually.eventually(Eventually.timeout(Span(30, Seconds)), Eventually.interval(Span(20, Millis))) {
      checkAgain()
      List(stateOf(library), told.get(library.persistedId)) shouldBe List.fill(2)(StorageState.Reachable)
    }: Unit

  /** Runs `f` as if so much time had passed for the states of the Libraries */
  def letPass[A](time: FiniteDuration)(f: => A): A = {
    passedMillis = time.toMillis
    try f
    finally passedMillis = 0
  }

  /** The marker of the Library that it is asked for, which makes that one Reachable; none for any other request */
  def markerFor(request: SdkHttpRequest): Option[HttpExecuteResponse] =
    request.encodedPath.split('/').takeRight(2) match {
      case Array(libraryId, "library.json") =>
        val marker = ujson.Obj("id" -> libraryId, "server_id" -> app.service.system.serverId)
        Some(InterceptedHttp.response(200, ujson.write(marker).getBytes))
      case _ => None
    }
}
