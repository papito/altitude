package altitude.core.util

import com.typesafe.config.Config
import com.typesafe.config.ConfigValueType
import java.lang.management.ManagementFactory
import org.slf4j.LoggerFactory

import altitude.core.Const
import altitude.core.models.Settings

object ImportParallelism:
  private val logger = LoggerFactory.getLogger(getClass)

  private val MB: Long = 1024L * 1024

  val MIN_THREADS = 2

  val ARCFACE_NETS = 1
  val POOL_COST: Long = ARCFACE_NETS * 384 * MB

  val SCENE_MODELS_COST: Long = 1216 * MB

  val FIXED_COST: Long = POOL_COST + SCENE_MODELS_COST
  val THREAD_COST: Long = 512 * MB

  final case class Resolution(value: Int, reason: String):
    def summary: String = s"${counted(value, "thread")}: $reason"

  private def counted(count: Int, noun: String): String = if count == 1 then s"$count $noun" else s"$count ${noun}s"

  def resolve(setting: Int, cores: Int, totalMemoryBytes: Long, cap: Int): Resolution =
    val uncapped = if setting > 0 then Resolution(setting, "the Setting") else automatic(cores, totalMemoryBytes)
    if cap > 0 && cap < uncapped.value then Resolution(cap, s"capped by ${Const.Conf.IMPORT_PARALLELISM_MAX}") else uncapped

  def onThisServer(setting: Int, config: Config): Resolution =
    val system = ManagementFactory.getOperatingSystemMXBean.asInstanceOf[com.sun.management.OperatingSystemMXBean]
    resolve(setting, Runtime.getRuntime.availableProcessors, system.getTotalMemorySize, configuredCap(config))

  private def automatic(cores: Int, totalMemoryBytes: Long): Resolution =
    val memoryBudget = totalMemoryBytes / 2
    val affordable = math.min(cores / 2, (memoryBudget - FIXED_COST) / THREAD_COST).toInt
    val floor = if affordable < MIN_THREADS then s", with a minimum of $MIN_THREADS" else ""
    val reason = s"chosen automatically from half the CPU cores or half the memory, whichever allows fewer$floor"
    Resolution(math.max(affordable, MIN_THREADS), reason)

  def requireValidCap(config: Config): Unit =
    capIn(config).filter(cap => cap != 0 && cap < MIN_THREADS).foreach {
      cap =>
        throw IllegalStateException(
          s"${Const.Conf.IMPORT_PARALLELISM_MAX} is $cap. It must be 0 (no cap) or at least $MIN_THREADS")
    }

  private def capIn(config: Config): Option[Int] =
    Option.when(config.hasPath(Const.Conf.IMPORT_PARALLELISM_MAX))(config.getInt(Const.Conf.IMPORT_PARALLELISM_MAX))

  def configuredCap(config: Config): Int =
    capIn(config).getOrElse {
      val isLeftover = config.hasPath(Settings.IMPORT_PARALLELISM) &&
        config.getValue(Settings.IMPORT_PARALLELISM).valueType != ConfigValueType.OBJECT
      if isLeftover then
        logger.warn(
          s"Ignoring ${Settings.IMPORT_PARALLELISM} in the server config, it is a Setting: " +
            s"the key also hides any ${Const.Conf.IMPORT_PARALLELISM_MAX}, so no cap applies. Remove it.")
      0
    }
