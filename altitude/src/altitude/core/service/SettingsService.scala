package altitude.core.service

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.RepositoryDao
import altitude.core.dao.SettingDao
import altitude.core.dao.SettingOverrideDao
import altitude.core.models.Bound
import altitude.core.models.CrossRule
import altitude.core.models.Feature
import altitude.core.models.HistoryAction
import altitude.core.models.HistoryChange
import altitude.core.models.HistoryProperty
import altitude.core.models.HistoryValue
import altitude.core.models.HistoryValues
import altitude.core.models.LibrarySettings
import altitude.core.models.ServerSettings
import altitude.core.models.SettingDef
import altitude.core.models.SettingKind
import altitude.core.models.Settings
import altitude.core.models.SettingScope
import altitude.core.transactions.TransactionManager

case class PendingRestart(setting: SettingDef, saved: String, running: String)

class SettingsService(app: Altitude):
  import SettingsService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  protected lazy val txManager: TransactionManager = app.txManager
  private lazy val settingDao: SettingDao = app.DAO.setting
  private lazy val settingOverrideDao: SettingOverrideDao = app.DAO.settingOverride
  private lazy val repositoryDao: RepositoryDao = app.DAO.repository

  val applicable: List[SettingDef] = Settings.all.filter(_.engine.forall(_ == app.dataSourceType))

  val overridable: List[SettingDef] = applicable.filter(_.scope == SettingScope.Library)

  private val rules = Settings.crossRules.filter(rule => applicable.exists(_.name == rule.field))

  private val listeners = CopyOnWriteArrayList[(String, Set[Feature]) => Unit]()

  private val state = new AtomicReference[Option[State]](None)
  private val startup = new AtomicReference[Option[Settings]](None)

  def defaults: Settings = loaded.defaults

  def atStartup: Settings = startup.get.getOrElse(throw IllegalStateException("The settings are not loaded"))

  def serverIfLoaded: Option[ServerSettings] = state.get.map(_.defaults.server)

  def server: ServerSettings = defaults.server

  def library: LibrarySettings = loaded.library(RequestContext.getRepository.persistedId)

  def overrides: Map[String, String] = loaded.overridesOf(RequestContext.getRepository.persistedId)

  def onFeatures(listener: (String, Set[Feature]) => Unit): Unit = listeners.add(listener): Unit

  private def tellingFeatures(save: => Unit): Unit =
    val (before, after) = synchronized {
      val before = loaded
      save
      (before, loaded)
    }
    if before ne after then
      for
        library <- app.service.repository.getAll.map(_.persistedId)
        changed = Feature.values.filter(f => before.library(library).has(f) != after.library(library).has(f)).toSet
        if changed.nonEmpty
      do
        listeners.forEach {
          listener =>
            try listener(library, changed)
            catch case NonFatal(e) => logger.error(s"A listener failed on the changed Features of Library [$library]", e)
        }

  def load(): Unit = synchronized {
    val (rows, storedOverrides) = txManager.asReadOnly {
      val overrides = repositoryDao.getAll.map {
        repo => repo.persistedId -> RequestContext.repository.withValue(Some(repo))(settingOverrideDao.getAll)
      }
      (settingDao.getAll, overrides)
    }
    val (known, unknown) = rows.partition(row => Settings.byName.contains(row.name))
    unknown.foreach(row => logger.warn(s"Ignoring a stored setting the registry does not know: ${row.name}"))

    val values = known.map(row => row.name -> row.value).toMap
    val missing = Settings.all.map(_.name).filterNot(values.contains)
    if missing.nonEmpty then throw IllegalStateException(s"Settings missing from the database: ${missing.mkString(", ")}")
    val errors = Settings.validate(values, app.dataSourceType)
    if errors.nonEmpty then throw IllegalStateException(s"Settings stored with invalid values: $errors")

    val overrides = storedOverrides.flatMap {
      (repositoryId, stored) =>
        val (kept, ignored) = stored.partition((name, _) => isOverridable(name))
        ignored.keys.foreach {
          name => logger.warn(s"Ignoring a stored override in Library [$repositoryId] that names no Library setting: $name")
        }
        val errors = Settings.validate(values ++ kept, app.dataSourceType)
        if errors.nonEmpty then
          throw IllegalStateException(s"Library [$repositoryId] settings stored with invalid values: $errors")
        Option.when(kept.nonEmpty)(repositoryId -> kept)
    }.toMap

    val defaults = Settings(values, known.map(row => row.name -> row.defaultValue).toMap)
    state.set(Some(State(defaults, overrides)))
    startup.compareAndSet(None, Some(defaults))
    logger.info("Settings loaded")
  }

  def validate(values: Map[String, String]): Map[String, String] =
    val before = loaded
    val submitted = trimmed(values)
    defaultsErrors(before, merged(before.defaults, submitted), changedOf(before.defaults, submitted).keySet)

  def save(values: Map[String, String]): Unit = tellingFeatures {
    val before = loaded
    val submitted = trimmed(values)
    val merged = this.merged(before.defaults, submitted)
    val changed = changedOf(before.defaults, submitted)
    refuse(defaultsErrors(before, merged, changed.keySet))

    if changed.nonEmpty then
      txManager.withTransaction {
        settingDao.updateValues(changed)
      }
      changed.foreach((name, value) => logger.info(s"Setting [$name] changed from [${before.defaults.value(name)}] to [$value]"))
      state.set(Some(before.copy(defaults = before.defaults.copy(text = merged))))
  }

  def saveOverrides(edited: Map[String, Option[String]]): Unit = tellingFeatures {
    val repositoryId = RequestContext.getRepository.persistedId
    val before = loaded
    val own = before.overridesOf(repositoryId)
    val (known, refused) = edited.partition((name, _) => isOverridable(name))
    val accepted = trimmed(known.map((name, value) => name -> value.getOrElse(before.defaults.value(name))))
    val previous = merged(before.defaults, own)
    val changed = accepted.filterNot((name, value) => same(name, previous(name), value))
    val values = previous ++ accepted
    refuse(
      refused.map((name, _) => name -> "Not a Library setting") ++
        onLibrarySide(Settings.validate(values, app.dataSourceType, changed.keySet), values))

    val reverted = accepted.filter((name, value) => same(name, before.defaults.value(name), value)).keySet
    val removed = reverted.intersect(own.keySet)
    val written = changed -- reverted

    if removed.nonEmpty || written.nonEmpty then
      val after = own -- removed ++ written
      def heldIn(overrides: Map[String, String], name: String): HistoryValues =
        val value = overrides.getOrElse(name, before.defaults.value(name))
        HistoryValues(List(HistoryValue(Some(value), isDefault = !overrides.contains(name))))
      val changes = overridable.map(_.name).filter(removed ++ written.keySet).map {
        name => HistoryChange(HistoryProperty.Setting, Some(name), heldIn(own, name), heldIn(after, name))
      }
      val history = app.service.libraryHistory

      history.recording[Unit](_ => Some(history.entryChanging(HistoryAction.SettingsChanged, Nil, changes))) {
        if removed.nonEmpty then settingOverrideDao.deleteByNames(removed)
        if written.nonEmpty then settingOverrideDao.setValues(written)
        txManager.afterCommit {
          written.foreach {
            (name, value) => logger.info(s"Library [$repositoryId] setting [$name] overridden: [${previous(name)}] → [$value]")
          }
          removed.foreach(name => logger.info(s"Library [$repositoryId] setting [$name] returned to the Default"))
        }
      }
      val overrides = if after.isEmpty then before.overrides - repositoryId else before.overrides + (repositoryId -> after)
      state.set(Some(before.copy(overrides = overrides)))
  }

  def chooseFeatures(chosen: Map[Feature, Boolean]): Unit =
    val repositoryId = RequestContext.getRepository.persistedId
    val own = chosen.collect { case (feature, isOn) if library.has(feature) != isOn => feature.setting -> isOn.toString }
    if own.nonEmpty then
      txManager.withTransaction {
        settingOverrideDao.setValues(own)
        txManager.afterCommit {
          synchronized(state.set(Some(loaded.copy(overrides = loaded.overrides + (repositoryId -> own)))))
          logger.info(s"Library [$repositoryId] was added with Features of its own: $own")
        }
      }

  def forgetOverrides(repositoryId: String): Unit =
    synchronized(state.set(Some(loaded.copy(overrides = loaded.overrides - repositoryId))))

  def pendingRestart: List[PendingRestart] =
    Settings.all
      .filter(_.kind == SettingKind.Restart)
      .flatMap {
        setting =>
          val saved = defaults.value(setting.name)
          val running = atStartup.value(setting.name)
          Option.unless(setting.valueType.same(saved, running))(PendingRestart(setting, saved, running))
      }

  private def loaded: State = state.get.getOrElse(throw IllegalStateException("The settings are not loaded"))

  private def refuse(errors: Map[String, String]): Unit =
    if errors.nonEmpty then
      val ex = ValidationException()
      ex.errors ++= errors
      throw ex

  private def defaultsErrors(before: State, merged: Map[String, String], changed: Set[String]): Map[String, String] =
    val own = Settings.validate(merged, app.dataSourceType, changed)
    val breaks = libraryBreaks(before.overrides, merged, changed).filter {
      (side, tightest) => !own.contains(side) || brokenBound(tightest.rule, side, merged).exists(tightest.bound.implies)
    }
    own ++ breaks.map {
      (side, tightest) =>
        val library = app.service.repository.getById(tightest.repositoryId).name
        side -> (s"“$library” overrides ${Settings.byName(tightest.overridden).label} with ${tightest.value}. " +
          s"Use ${tightest.bound.words} here, or change that override.")
    }

  private def libraryBreaks(
      overrides: Map[String, Map[String, String]],
      defaults: Map[String, String],
      changed: Set[String]): Map[String, Break] =
    val breaks = for
      (repositoryId, own) <- overrides.toList
      rule <- rules
      (side, overridden) <- List(rule.field -> rule.other, rule.other -> rule.field)
      if changed.contains(side) && !own.contains(side) && own.contains(overridden)
      bound <- brokenBound(rule, side, defaults ++ own)
    yield Break(side, rule, repositoryId, overridden, own(overridden), bound)

    breaks.groupBy(_.side).map((side, all) => side -> all.reduce((a, b) => if a.bound.implies(b.bound) then a else b))

  private def brokenBound(rule: CrossRule, side: String, values: Map[String, String]): Option[Bound] =
    for
      fieldValue <- number(rule.field, values)
      otherValue <- number(rule.other, values)
      if !rule.holds(fieldValue, otherValue)
    yield if side == rule.field then rule.fieldBound(otherValue) else rule.otherBound(fieldValue)

  private def onLibrarySide(errors: Map[String, String], values: Map[String, String]): Map[String, String] =
    errors.map {
      (name, message) =>
        rules.find(rule => rule.field == name && Settings.byName(name).scope == SettingScope.Server) match
          case Some(rule) =>
            val bound = rule.otherBound(number(name, values).get)
            rule.other -> s"${Settings.byName(name).label} is ${values(name)} for every Library. Use ${bound.words}."
          case None => name -> message
    }

  private def number(name: String, values: Map[String, String]): Option[Double] =
    val valueType = Settings.byName(name).valueType
    valueType.number(values(name)).filter(_ => valueType.error(values(name)).isEmpty)

  private def same(name: String, a: String, b: String): Boolean = Settings.byName(name).valueType.same(a, b)

  private def isOverridable(name: String): Boolean = overridable.exists(_.name == name)

  private def trimmed(values: Map[String, String]): Map[String, String] = values.map((name, value) => name -> value.trim)

  private def changedOf(defaults: Settings, values: Map[String, String]): Map[String, String] =
    values.filter((name, value) => Settings.byName.get(name).forall(!_.valueType.same(defaults.value(name), value)))

  private def merged(defaults: Settings, values: Map[String, String]): Map[String, String] =
    Settings.all.map(d => d.name -> defaults.value(d.name)).toMap ++ values

object SettingsService:
  private case class State(defaults: Settings, overrides: Map[String, Map[String, String]]):
    private val libraries: Map[String, LibrarySettings] = overrides.map((id, own) => id -> defaults.libraryWith(own))
    private val noOverrides: LibrarySettings = defaults.libraryWith(Map.empty)

    def library(repositoryId: String): LibrarySettings = libraries.getOrElse(repositoryId, noOverrides)

    def overridesOf(repositoryId: String): Map[String, String] = overrides.getOrElse(repositoryId, Map.empty)

  private case class Break(side: String, rule: CrossRule, repositoryId: String, overridden: String, value: String, bound: Bound)
