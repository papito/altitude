package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.AlreadyInitializedException
import altitude.core.Api
import altitude.core.App
import altitude.core.DataScrubber
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.AccountType
import altitude.core.models.User
import altitude.core.routes.BaseController
import altitude.core.routes.decorators.smallBody
import altitude.core.routes.web.SessionController

class SetupFormController extends BaseController:
  private val dataScrubber = DataScrubber(
    trim = List(
      Api.Field.Setup.ADMIN_EMAIL,
      Api.Field.Setup.ADMIN_NAME,
      Api.Field.Setup.ADMIN_USERNAME,
      Api.Field.Setup.PASSWORD,
      Api.Field.Setup.PASSWORD2
    ),
    lower = List(Api.Field.Setup.ADMIN_EMAIL)
  )

  private val ACCOUNT_FIELDS = List(
    FieldConst.User.USERNAME -> Api.Field.Setup.ADMIN_USERNAME,
    FieldConst.User.NAME -> Api.Field.Setup.ADMIN_NAME,
    FieldConst.User.EMAIL -> Api.Field.Setup.ADMIN_EMAIL
  )

  private val apiRequestValidator = ApiRequestValidator(
    required = List(
      Api.Field.Setup.ADMIN_EMAIL,
      Api.Field.Setup.ADMIN_NAME,
      Api.Field.Setup.ADMIN_USERNAME,
      Api.Field.Setup.PASSWORD,
      Api.Field.Setup.PASSWORD2
    ),
    maxLengths = Map(
      Api.Field.Setup.ADMIN_EMAIL -> Api.Constraints.MAX_EMAIL_LENGTH,
      Api.Field.Setup.ADMIN_NAME -> Api.Constraints.MAX_NAME_LENGTH,
      Api.Field.Setup.PASSWORD -> Api.Constraints.MAX_PASSWORD_LENGTH
    ),
    minLengths = Map(
      Api.Field.Setup.ADMIN_EMAIL -> Api.Constraints.MIN_EMAIL_LENGTH,
      Api.Field.Setup.ADMIN_NAME -> Api.Constraints.MIN_NAME_LENGTH,
      Api.Field.Setup.PASSWORD -> Api.Constraints.MIN_PASSWORD_LENGTH
    ),
    email = List(Api.Field.Setup.ADMIN_EMAIL)
  )

  private def alreadyInitialized: Response[String] =
    logger.warn("Setup refused: the instance is set up already")
    cask.Response(data = C.Msg.Err.ALREADY_INITIALIZED, statusCode = 400)

  @smallBody()
  @cask.route(Urls.Setup.submit.path, methods = Seq("post"))
  def htmxAdminSetup(using request: Request): Response[String] =
    answering {
      val jsonData = unscrubbedJson.get
      if App.altitude.isInitialized then alreadyInitialized else setUp(dataScrubber.scrub(jsonData))
    }

  private def setUp(jsonIn: ujson.Obj)(using request: Request): Response[String] =
    val validationException: ValidationException =
      try
        apiRequestValidator.validate(jsonIn)
        ValidationException()
      catch case validationEx: ValidationException => validationEx

    val repositoryName = fieldText(jsonIn, Api.Field.Setup.REPOSITORY_NAME)
    val email = fieldText(jsonIn, Api.Field.Setup.ADMIN_EMAIL)
    val name = fieldText(jsonIn, Api.Field.Setup.ADMIN_NAME)
    val username = fieldText(jsonIn, Api.Field.Setup.ADMIN_USERNAME)
    val password = fieldText(jsonIn, Api.Field.Setup.PASSWORD)
    val password2 = fieldText(jsonIn, Api.Field.Setup.PASSWORD2)

    if !validationException.errors.contains(Api.Field.Setup.PASSWORD) &&
      !validationException.errors.contains(Api.Field.Setup.PASSWORD2)
    then
      if password != password2 then
        validationException.errors.addOne(
          Api.Field.Setup.PASSWORD -> C.Msg.Err.PASSWORDS_DO_NOT_MATCH
        )

    val userModel = User(email = email, username = username, name = name, accountType = AccountType.Admin)
    try User.valid(userModel): Unit
    catch
      case ex: ValidationException =>
        ACCOUNT_FIELDS.foreach {
          (accountField, setupField) =>
            ex.errors.get(accountField).filterNot(_ => validationException.errors.contains(setupField)).foreach {
              error => validationException.errors += (setupField -> error)
            }
        }

    val storage =
      try Some(App.altitude.service.repository.validStorage(fieldText(jsonIn, Api.Field.STORAGE), repositoryName))
      catch
        case ex: ValidationException =>
          validationException.errors ++= ex.errors.map {
            (field, error) => (if field == FieldConst.Repository.NAME then Api.Field.Setup.REPOSITORY_NAME else field) -> error
          }
          None

    def refused(errors: Map[String, String]) = htmlResponse(htmx.html.setup_form(jsonIn, errors))

    if validationException.errors.nonEmpty then refused(validationException.errors.toMap)
    else
      val (_, repo) =
        try
          App.altitude.service.system.initializeSystem(
            repositoryName = repositoryName,
            storage = storage.get,
            adminModel = userModel,
            password = password,
            clientIp = BaseController.clientIpOf(request)
          )
        catch
          case _: AlreadyInitializedException =>
            App.altitude.isInitialized = true
            return alreadyInitialized
          case ex: ValidationException if ex.errors.contains(Api.Field.STORAGE) => return refused(ex.errors.toMap)

      val (token, expiresAt) = App.altitude.service.user.startSession(RequestContext.getAccount.persistedId)

      cask.Response(
        data = "",
        statusCode = 200,
        headers = Seq("HX-Redirect" -> Urls.Page.library(repo.persistedId)),
        cookies = Seq(SessionController.authCookie(token, expiresAt))
      )

  initialize()
