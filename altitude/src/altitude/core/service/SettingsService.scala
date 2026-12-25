package altitude.core.service

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import scala.util.control.NonFatal

import altitude.core.Altitude
import altitude.core.FeatureOffException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.dao.RepositoryDao
import altitude.core.dao.SettingDao
import altitude.core.dao.SettingOverrideDao
import altitude.core.models.Bound
import altitude.core.models.CrossRule
import altitude.core.models.Feature
import altitude.core.models.LibrarySettings
import altitude.core.models.ServerSettings
import altitude.core.models.SettingDef
import altitude.core.models.SettingKind
import altitude.core.models.Settings
import altitude.core.models.SettingScope
import altitude.core.transactions.TransactionManager

/** A Restart setting whose saved value is not the one the server runs with */
case class PendingRestart(setting: SettingDef, saved: String, running: String)

/**
 * The Defaults ([[Settings]]) and every Library's overrides, held as one immutable state with the values of each Library that has
 * overrides, replaced whole on every load and save, so a reader never sees a half-written set. The Defaults loaded first, at
 * startup, hold the running value of a Restart setting. Loads and saves take turns, so the tables and the state agree; readers
 * never wait.
 */
class SettingsService(app: Altitude):
  import SettingsService.*

  final protected val logger: Logger = LoggerFactory.getLogger(getClass)

  // Lazy: this service is constructed before the transaction manager, which reads the loaded Settings for its transactions
  protected lazy val txManager: TransactionManager = app.txManager
  private lazy val settingDao: SettingDao = app.DAO.setting
  private lazy val settingOverrideDao: SettingOverrideDao = app.DAO.settingOverride
  private lazy val repositoryDao: RepositoryDao = app.DAO.repository

  /** The Settings this database engine has; the others are neither shown nor saved, and their rules are not judged */
  val applicable: List[SettingDef] = Settings.all.filter(_.engine.forall(_ == app.dataSourceType))

  /** The Settings a Library may override: this engine's Library settings */
  val overridable: List[SettingDef] = applicable.filter(_.scope == SettingScope.Library)

  private val rules = Settings.crossRules.filter(rule => applicable.exists(_.name == rule.field))

  private val listeners = CopyOnWriteArrayList[(String, Set[Feature]) => Unit]()

  private val state = new AtomicReference[Option[State]](None)
  private val startup = new AtomicReference[Option[Settings]](None)

  def defaults: Settings = loaded.defaults

  def atStartup: Settings = startup.get.getOrElse(throw IllegalStateException("The settings are not loaded"))

  /** The Server settings, or nothing before the first load, which the migration of a fresh database runs ahead of */
  def serverIfLoaded: Option[ServerSettings] = state.get.map(_.defaults.server)

  def server: ServerSettings = defaults.server

  /** The values of the context Library: the Defaults, with its overrides over them */
  def library: LibrarySettings = loaded.library(RequestContext.getRepository.persistedId)

  /** Whether any Library of the server has the Feature on; before Setup there is none */
  def isOnAnywhere(feature: Feature): Boolean =
    txManager.asReadOnly(repositoryDao.getAll).exists(library => loaded.library(library.persistedId).has(feature))

  /** Refuses work of a Feature that the context Library has turned off, with a `FeatureOffException` */
  def requireFeature(feature: Feature): Unit = if !library.has(feature) then throw FeatureOffException(feature)

  /** The context Library's overrides, by name */
  def overrides: Map[String, String] = loaded.overridesOf(RequestContext.getRepository.persistedId)

  /**
   * Has `listener` told, from now on, which Features each Library was given or has lost by a save, its own or one of the
   * Defaults. It is told once the save has committed and readers see it, on the thread of the save, which answers when it is
   * done. If it throws, that is logged and the others are still told.
   */
  def onFeatures(listener: (String, Set[Feature]) => Unit): Unit = listeners.add(listener): Unit

  // Outside the turn that saves take, as a listener may work for long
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

  /**
   * Reads the registry's Settings and every Library's overrides from the database into a new state; the first load is the one the
   * server starts with. A row the registry does not know, and an override that names no Library setting, are left alone, so a
   * Setting that is retired or changes scope does not keep the server from starting.
   */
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

  /** The errors of `values` over the current Defaults, by name: a Setting not in `values` keeps its current value */
  def validate(values: Map[String, String]): Map[String, String] =
    val before = loaded
    val submitted = trimmed(values)
    defaultsErrors(before, merged(before.defaults, submitted), changedOf(before.defaults, submitted).keySet)

  /**
   * Saves `values` over the current Defaults and replaces the state. On any failing field, a Library's values that the new
   * Defaults would break included, nothing is written, and the [[ValidationException]] names every one. A value that spells the
   * current one differently ("0.850" for "0.85") is no change.
   */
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

  /**
   * Saves the context Library's overrides of the `edited` Settings, judged on its values as the Defaults are on theirs. None
   * deletes the override, and so does the Default's value: the Library follows the Default, whatever it is at the save and after.
   * On any failing field nothing is written, and the [[ValidationException]] names every one.
   */
  def saveOverrides(edited: Map[String, Option[String]]): Unit = tellingFeatures {
    val repositoryId = RequestContext.getRepository.persistedId
    val before = loaded
    val own = before.overridesOf(repositoryId)
    val (known, refused) = edited.partition((name, _) => isOverridable(name))
    val accepted = trimmed(known.map((name, value) => name -> value.getOrElse(before.defaults.value(name))))
    val previous = merged(before.defaults, own)
    // Sent is not changed (a field reverted while it follows the Default): a rule's error lands on a value that changes
    val changed = accepted.filterNot((name, value) => same(name, previous(name), value))
    val values = previous ++ accepted
    refuse(
      refused.map((name, _) => name -> "Not a Library setting") ++
        onLibrarySide(Settings.validate(values, app.dataSourceType, changed.keySet), values))

    val reverted = accepted.filter((name, value) => same(name, before.defaults.value(name), value)).keySet
    val removed = reverted.intersect(own.keySet)
    val written = changed -- reverted

    if removed.nonEmpty || written.nonEmpty then
      txManager.withTransaction {
        if removed.nonEmpty then settingOverrideDao.deleteByNames(removed)
        if written.nonEmpty then settingOverrideDao.setValues(written)
        txManager.afterCommit {
          written.foreach {
            (name, value) => logger.info(s"Library [$repositoryId] setting [$name] overridden: [${previous(name)}] → [$value]")
          }
          removed.foreach(name => logger.info(s"Library [$repositoryId] setting [$name] returned to the Default"))
        }
      }
      val after = own -- removed ++ written
      val overrides = if after.isEmpty then before.overrides - repositoryId else before.overrides + (repositoryId -> after)
      state.set(Some(before.copy(overrides = overrides)))
  }

  /**
   * Stores the Features chosen for the context Library in the transaction that adds it: an override for each that the Defaults
   * have otherwise. Readers see them once it has committed, so from the Library's first request on.
   */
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

  /** The Restart settings whose saved value differs from the running one, loaded at startup */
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

  /**
   * The errors of new Defaults, `merged`: their own, and under a changed Default, a break of a Library's values. Where both hit
   * one Default by one rule, the Library's shows when a value that meets its bound meets the Defaults' too.
   */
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

  /**
   * Each changed Default that breaks a rule against a Library's override of the rule's other side, by that Default's name. Of the
   * Libraries it breaks, the one whose bound is tightest, so a value that meets it meets them all.
   */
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

  // What `rule` asks of `side` where `values` break it; nothing where they keep it or a side is invalid, as the rule is then not
  // judged
  private def brokenBound(rule: CrossRule, side: String, values: Map[String, String]): Option[Bound] =
    for
      fieldValue <- number(rule.field, values)
      otherValue <- number(rule.other, values)
      if !rule.holds(fieldValue, otherValue)
    yield if side == rule.field then rule.fieldBound(otherValue) else rule.otherBound(fieldValue)

  // A Server setting is the same in every Library, so a rule it breaks with a Library's value is told on the Library's side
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

  // Whitespace around a submitted value is never meant
  private def trimmed(values: Map[String, String]): Map[String, String] = values.map((name, value) => name -> value.trim)

  // Those of `values` that change the Defaults, as Defaults sends every field: what the Admin typed. A name the registry does
  // not know is one, for the validation to refuse
  private def changedOf(defaults: Settings, values: Map[String, String]): Map[String, String] =
    values.filter((name, value) => Settings.byName.get(name).forall(!_.valueType.same(defaults.value(name), value)))

  private def merged(defaults: Settings, values: Map[String, String]): Map[String, String] =
    Settings.all.map(d => d.name -> defaults.value(d.name)).toMap ++ values

object SettingsService:
  /** The Defaults and every Library's overrides by repository ID, with the values of each Library that has overrides */
  private case class State(defaults: Settings, overrides: Map[String, Map[String, String]]):
    private val libraries: Map[String, LibrarySettings] = overrides.map((id, own) => id -> defaults.libraryWith(own))
    private val noOverrides: LibrarySettings = defaults.libraryWith(Map.empty)

    def library(repositoryId: String): LibrarySettings = libraries.getOrElse(repositoryId, noOverrides)

    def overridesOf(repositoryId: String): Map[String, String] = overrides.getOrElse(repositoryId, Map.empty)

  /** A changed Default `side` that breaks `rule` against a Library's override, and the bound the Library puts on it */
  private case class Break(side: String, rule: CrossRule, repositoryId: String, overridden: String, value: String, bound: Bound)
