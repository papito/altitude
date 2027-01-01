package altitude.core.service

import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

import altitude.core.models.Repository
import altitude.core.service.filestore.FileStores

abstract class BackgroundCheck(
    name: String,
    repositoryService: => RepositoryService,
    settings: => SettingsService,
    fileStores: => FileStores):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  @volatile private var stopping = false

  private val underWay = ConcurrentHashMap[String, java.lang.Boolean]()

  @volatile private[core] var beforeStore: String => Unit = _ => ()

  private[core] def isIdle: Boolean = underWay.isEmpty

  protected def isOn: Boolean

  protected def checkWaiting(library: Repository): Unit

  final protected def goesOn(library: Repository): Boolean = !stopping && isOn && fileStores.isReachable(library)

  def startAll(): Unit =
    repositoryService.forEachRepositoryOrLog(s"Starting the $name")(library => start(library.persistedId))

  def start(repositoryId: String): Unit =
    if !stopping && Option(underWay.put(repositoryId, true)).isEmpty then
      Thread.ofVirtual().name(s"${name.replace(' ', '-')}-$repositoryId").start(() => checkAsAsked(repositoryId)): Unit

  def shutdown(): Unit =
    stopping = true
    val timeout = settings.server.pipelineShutdownTimeout.seconds
    val deadline = timeout.fromNow
    while !isIdle && deadline.hasTimeLeft() do Thread.sleep(50)
    if !isIdle then
      logger.warn(
        s"The $name is still under way after $timeout and is left as it is. Libraries: ${underWay.keySet.asScala.mkString(", ")}")

  private def checkAsAsked(repositoryId: String): Unit =
    while
      underWay.put(repositoryId, false)
      try repositoryService.inRepository(repositoryId)(checkWaiting)
      catch case NonFatal(e) => logger.error(s"The $name of Library [$repositoryId] failed", e)
      !underWay.remove(repositoryId, false)
    do ()
