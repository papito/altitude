package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import org.slf4j.Logger
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.App
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.SettingDef
import altitude.core.models.Settings
import altitude.core.models.SettingType
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin

object SettingsFormController:

  /** The Defaults form over the saved values, or over `submitted` with its `errors`; only this database engine's Settings */
  def form(submitted: Map[String, String] = Map.empty, errors: Map[String, String] = Map.empty): Html =
    val saved = App.altitude.settings.defaults
    render(App.altitude.settings.applicable, saved.value, saved.default, submitted, errors, overrides = None)

  /**
   * The context Library's form: its values over the Defaults, or over `submitted` with its `errors`, a Setting submitted as None
   * showing the Default. Its Settings are those it may override, and what it reverts to is the Default.
   */
  def overridesForm(submitted: Map[String, Option[String]] = Map.empty, errors: Map[String, String] = Map.empty): Html =
    val settings = App.altitude.settings
    val own = settings.overrides
    val saved = settings.defaults
    val entered = submitted.map((name, value) => name -> value.getOrElse(saved.value(name)))
    render(settings.overridable, name => own.getOrElse(name, saved.value(name)), saved.value, entered, errors, Some(own))

  private def render(
      shown: List[SettingDef],
      saved: String => String,
      resetTo: String => String,
      submitted: Map[String, String],
      errors: Map[String, String],
      overrides: Option[Map[String, String]]): Html =
    htmx.html.settings_form(
      settings = shown,
      values = shown.map(s => s.name -> saved(s.name)).toMap ++ submitted,
      defaults = shown.map(s => s.name -> resetTo(s.name)).toMap,
      errors = errors,
      pending = App.altitude.settings.pendingRestart.map(p => p.setting.name -> p).toMap,
      notes = Map(Settings.IMPORT_PARALLELISM -> s"Running ${App.altitude.importParallelismResolution.summary}"),
      overrides = overrides
    )

class SettingsFormController(using logger: Logger) extends BaseController:

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Settings.save.path)
  def save(repoId: String)(using request: Request): Response[String] =
    val settings = App.altitude.settings
    // An unchecked checkbox is not submitted at all, so a flag with no value is false
    val unchecked = settings.applicable.filter(_.valueType == SettingType.Flag).map(_.name -> "false").toMap
    saveAndAnswer(settings.applicable, unchecked, text, settings.save, SettingsFormController.form)

  @requireLogin()
  @requireAdmin()
  @cask.post(Urls.Settings.saveOverrides.path)
  def saveOverrides(repoId: String)(using request: Request): Response[String] =
    val settings = App.altitude.settings
    // A null follows the Default as it is at the save, which may have changed since the page showed it
    val textOrNull: PartialFunction[ujson.Value, Option[String]] = text.andThen(Some(_)).orElse { case ujson.Null => None }
    saveAndAnswer(settings.overridable, Map.empty, textOrNull, settings.saveOverrides, SettingsFormController.overridesForm)

  // A flag or a number may arrive typed
  private val text: PartialFunction[ujson.Value, String] = {
    case ujson.Str(value) => value
    case ujson.Bool(value) => value.toString
    case ujson.Num(number) => SettingType.plain(number)
  }

  /**
   * Saves the values of `fields` that the request submits, as `read` takes them, over `unsubmitted`, and answers the form that
   * `render` draws: over the saved values, or over the submitted ones with the errors of those refused, a value of a type `read`
   * does not take among them.
   */
  private def saveAndAnswer[V](
      fields: List[SettingDef],
      unsubmitted: Map[String, V],
      read: PartialFunction[ujson.Value, V],
      save: Map[String, V] => Unit,
      render: (Map[String, V], Map[String, String]) => Html)(using Request): Response[String] =
    answering {
      val json = unscrubbedJson.get
      val sent = fields.flatMap(setting => json.obj.get(setting.name).map(setting.name -> _)).toMap
      val (readable, mistyped) = sent.partition((_, value) => read.isDefinedAt(value))
      val submitted = unsubmitted ++ readable.map((name, value) => name -> read(value))

      try
        val typeErrors = ValidationException()
        typeErrors.errors ++= mistyped.map((name, _) => name -> C.Msg.Err.INCORRECT_VALUE_TYPE)
        typeErrors.trigger()
        save(submitted)
        htmlResponse(render(Map.empty, Map.empty))
      catch
        case ex: ValidationException =>
          dialogFormValidationResponse("<!doctype html>" + render(submitted, ex.errors.toMap))
    }

  initialize()
