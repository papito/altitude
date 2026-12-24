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
  // The Library name is not scrubbed: its rule (Repository.validName) normalizes and checks it, and a trim would hide the
  // control characters at its ends that the rule refuses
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

  /** The account rules' fields (`User.valid`), each with the setup form's field its error shows under */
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

  // Anyone can post here, before Setup and after, and the body is read whole before the instance's state is asked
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

    // The account rules (User.valid: the username rule, the name rule, the email address), checked here too so each error shows
    // beside the others under its field rather than fail Setup; UserService.add applies them again. A field the request
    // validator refused keeps that error.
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

    // The Library's rules, likewise; initializeSystem applies the name's again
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
      // The Library is recorded as the Admin's last active one when the redirect loads its page
      // The flag is set once a Setup commits, so a submission racing one that has not yet is refused by the system row. That
      // refusal means a Setup has committed: the flag is set here too, should this request come before the other's flag is.
      val (_, repo) =
        try
          App.altitude.service.system.initializeSystem(
            repositoryName = repositoryName,
            storage = storage.get,
            adminModel = userModel,
            password = password,
            clientIp = BaseController.clientIpOf(request),
            features = chosenFeatures(jsonIn)
          )
        catch
          case _: AlreadyInitializedException =>
            App.altitude.isInitialized = true
            return alreadyInitialized
          // An Object store that failed its check, the one thing not known before
          case ex: ValidationException if ex.errors.contains(Api.Field.STORAGE) => return refused(ex.errors.toMap)

      val claims = App.altitude.service.user.claimsOf(RequestContext.getAccount.persistedId).get
      val token = App.altitude.service.paseto.createToken(claims)

      cask.Response(
        data = "",
        statusCode = 200,
        headers = Seq("HX-Redirect" -> Urls.Page.library(repo.persistedId)),
        cookies = Seq(SessionController.authCookie(token, claims.expiresAt))
      )

  initialize()
