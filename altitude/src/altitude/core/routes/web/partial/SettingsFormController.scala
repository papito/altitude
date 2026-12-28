package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.App
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.SettingDef
import altitude.core.models.SettingGroup
import altitude.core.models.Settings
import altitude.core.models.SettingType
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin

object SettingsFormController:

  private def features: List[SettingDef] = App.altitude.settings.overridable.filter(_.group == SettingGroup.Features)

  private def otherOverridable: List[SettingDef] = App.altitude.settings.overridable.diff(features)

  def form(submitted: Map[String, String] = Map.empty, errors: Map[String, String] = Map.empty): Html =
    val saved = App.altitude.settings.defaults
    render(
      App.altitude.settings.applicable,
      saved.value,
      saved.default,
      submitted,
      errors,
      App.altitude.service.triage.triagedCountByDefault(),
      overrides = None)

  def featuresForm(submitted: Map[String, Option[String]] = Map.empty, errors: Map[String, String] = Map.empty): Html =
    libraryForm(features, submitted, errors, isFeaturesPage = true)

  def overridesForm(submitted: Map[String, Option[String]] = Map.empty, errors: Map[String, String] = Map.empty): Html =
    libraryForm(otherOverridable, submitted, errors)

  private def libraryForm(
      shown: List[SettingDef],
      submitted: Map[String, Option[String]],
      errors: Map[String, String],
      isFeaturesPage: Boolean = false): Html =
    val settings = App.altitude.settings
    val own = settings.overrides.filter((name, _) => shown.exists(_.name == name))
    val saved = settings.defaults
    val entered = submitted.map((name, value) => name -> value.getOrElse(saved.value(name)))
    render(
      shown,
      name => own.getOrElse(name, saved.value(name)),
      saved.value,
      entered,
      errors,
      App.altitude.service.triage.triagedCount(),
      Some(own),
      isFeaturesPage)

  private def render(
      shown: List[SettingDef],
      saved: String => String,
      resetTo: String => String,
      submitted: Map[String, String],
      errors: Map[String, String],
      leavesTriage: Int,
      overrides: Option[Map[String, String]],
      isFeaturesPage: Boolean = false): Html =
    htmx.html.settings_form(
      settings = shown,
      values = shown.map(s => s.name -> saved(s.name)).toMap ++ submitted,
      defaults = shown.map(s => s.name -> resetTo(s.name)).toMap,
      errors = errors,
      pending = App.altitude.settings.pendingRestart.map(p => p.setting.name -> p).toMap,
      notes = Map(Settings.IMPORT_PARALLELISM -> s"Running ${App.altitude.importParallelismResolution.summary}"),
      leavesTriage = leavesTriage,
      overrides = overrides,
      isFeaturesPage = isFeaturesPage
    )

class SettingsFormController extends BaseController:

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Settings.save.path)
  def save(repoId: String)(using request: Request): Response[String] =
    val settings = App.altitude.settings
    saveAndAnswer(settings.applicable, uncheckedFlags, text, settings.save, SettingsFormController.form)

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Settings.saveFeatures.path)
  def saveFeatures(repoId: String)(using request: Request): Response[String] =
    saveLibrary(SettingsFormController.features, SettingsFormController.featuresForm)

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Settings.saveOverrides.path)
  def saveOverrides(repoId: String)(using request: Request): Response[String] =
    saveLibrary(SettingsFormController.otherOverridable, SettingsFormController.overridesForm)

  private def saveLibrary(fields: List[SettingDef], render: (Map[String, Option[String]], Map[String, String]) => Html)(using
      Request): Response[String] =
    val textOrNull: PartialFunction[ujson.Value, Option[String]] = text.andThen(Some(_)).orElse { case ujson.Null => None }
    saveAndAnswer(fields, (_, _) => Map.empty, textOrNull, App.altitude.settings.saveOverrides, render)

  private val text: PartialFunction[ujson.Value, String] = {
    case ujson.Str(value) => value
    case ujson.Bool(value) => value.toString
    case ujson.Num(number) => SettingType.plain(number)
  }

  private def saveAndAnswer[V](
      fields: List[SettingDef],
      unsubmitted: (ujson.Obj, List[SettingDef]) => Map[String, V],
      read: PartialFunction[ujson.Value, V],
      save: Map[String, V] => Unit,
      render: (Map[String, V], Map[String, String]) => Html)(using Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val sent = fields.flatMap(setting => json.obj.get(setting.name).map(setting.name -> _)).toMap
      val (readable, mistyped) = sent.partition((_, value) => read.isDefinedAt(value))
      val submitted = unsubmitted(json, fields) ++ readable.map((name, value) => name -> read(value))

      submitting(render(submitted, _)) {
        val typeErrors = ValidationException()
        typeErrors.errors ++= mistyped.map((name, _) => name -> C.Msg.Err.INCORRECT_VALUE_TYPE)
        typeErrors.trigger()
        save(submitted)
        App.altitude.service.triage.endTriageWhereOff()
        htmlResponse(render(Map.empty, Map.empty))
      }
    }

  initialize()
