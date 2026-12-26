package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import play.twirl.api.Html

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.FieldConst
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.AccountType
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.User
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.requireAccountCreator
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.web.SessionController
import altitude.core.service.UserService
import altitude.core.util.SortKey
import altitude.core.util.Util

object UserActionController:

  final case class LibraryCeiling(library: Repository, users: Boolean, guests: Boolean, permissions: Permissions)

  final case class Ceiling(isAdmin: Boolean, libraries: List[LibraryCeiling]):
    def types: List[AccountType] =
      if isAdmin then List(AccountType.Admin, AccountType.User, AccountType.Guest)
      else
        List(AccountType.User -> libraries.exists(_.users), AccountType.Guest -> libraries.exists(_.guests))
          .collect { case (accountType, true) => accountType }

    def columns: List[Permission] =
      Permission.values.toList.filter(permission => libraries.exists(row => row.users && row.permissions.has(permission)))

  private def names(permissions: Permissions): ujson.Arr = ujson.Arr.from(permissions.toList.map(_.toString))

  final case class AccountForm(
      accountId: Option[String] = None,
      name: String = "",
      username: String = "",
      email: String = "",
      password: String = "",
      passwordRepeat: String = "",
      accountType: Option[AccountType] = None,
      grants: Map[String, Permissions] = Map.empty,
      canCreateLibraries: Boolean = false,
      grantsNewLibraries: Boolean = false,
      newLibraryPermissions: Permissions = AccountForm.PRESET,
      openedState: Option[String] = None,
      storedName: Option[String] = None):

    def toUser: User =
      User(
        id = accountId,
        email = email,
        username = username,
        name = name,
        accountType = accountType.getOrElse(AccountType.User),
        canCreateLibraries = canCreateLibraries,
        grantsNewLibraries = grantsNewLibraries,
        newLibraryPermissions = newLibraryPermissions
      )

    def stateJson(ceiling: Ceiling): String =
      ujson.write(
        ujson.Obj(
          "type" -> accountType.fold("")(_.toString),
          "access" -> ujson.Arr.from(grants.keys.toSeq.sorted),
          "permissions" -> ujson.Obj.from(grants.toSeq.map((id, held) => id -> names(held))),
          "canCreateLibraries" -> canCreateLibraries,
          "grantsNewLibraries" -> grantsNewLibraries,
          "newLibraryPermissions" -> names(if grantsNewLibraries then newLibraryPermissions else AccountForm.PRESET),
          "preset" -> names(AccountForm.PRESET),
          "ceiling" -> ujson.Obj.from(ceiling.libraries.map {
            row =>
              row.library.persistedId -> ujson.Obj(
                "users" -> row.users,
                "guests" -> row.guests,
                "permissions" -> names(row.permissions))
          })
        ))

  object AccountForm:

    val PRESET: Permissions = Permissions.of(Permission.Import, Permission.CurateOwn)

    def ofAccount(opened: UserService.EditForm): AccountForm =
      val (account, grants) = (opened.account, opened.grants)
      AccountForm(
        openedState = Some(opened.state),
        storedName = Some(account.name),
        accountId = account.id,
        name = account.name,
        username = account.username,
        email = account.email,
        accountType = Some(account.accountType),
        grants = grants,
        canCreateLibraries = account.canCreateLibraries,
        grantsNewLibraries = account.grantsNewLibraries,
        newLibraryPermissions = account.newLibraryPermissions
      )

    def submittedIn(json: ujson.Obj): AccountForm =
      def text(field: String): String = json.obj.get(field).flatMap(_.strOpt).getOrElse("")
      def texts(field: String): List[String] = json.obj.get(field) match
        // htmx's json-enc sends a field as an array only when it has several values
        case Some(ujson.Str(value)) => List(value)
        case Some(ujson.Arr(values)) => values.toList.flatMap(_.strOpt)
        case _ => Nil
      def permission(name: String): Permission =
        Permission.values.find(_.toString == name).getOrElse(throw ValidationException(C.Msg.Err.INCORRECT_VALUE_TYPE))

      val accountType = Option(text(Api.Field.User.ACCOUNT_TYPE)).filter(_.nonEmpty).map {
        name => AccountType.values.find(_.toString == name).getOrElse(throw ValidationException(C.Msg.Err.INCORRECT_VALUE_TYPE))
      }
      val granted = texts(Api.Field.User.PERMISSIONS).map {
        value =>
          value.split(':') match
            case Array(libraryId, name) => uuid(libraryId) -> permission(name)
            case _ => throw ValidationException(C.Msg.Err.INCORRECT_VALUE_TYPE)
      }
      val libraryIds = texts(Api.Field.User.LIBRARY_IDS).map(uuid) ++ granted.map(_._1)

      AccountForm(
        accountId = Option(text(Api.Field.User.ACCOUNT_ID)).filter(_.nonEmpty).map(uuid),
        name = text(Api.Field.User.NAME),
        username = text(Api.Field.User.USERNAME).trim,
        email = text(Api.Field.User.EMAIL).trim,
        password = text(Api.Field.User.PASSWORD),
        passwordRepeat = text(Api.Field.User.PASSWORD2),
        accountType = accountType,
        grants = libraryIds.distinct.map {
          libraryId => libraryId -> Permissions.of(granted.collect { case (`libraryId`, held) => held }*)
        }.toMap,
        canCreateLibraries = text(Api.Field.User.CAN_CREATE_LIBRARIES) == "true",
        grantsNewLibraries = text(Api.Field.User.GRANTS_NEW_LIBRARIES) == "true",
        newLibraryPermissions = Permissions.of(texts(Api.Field.User.NEW_LIBRARY_PERMISSIONS).map(permission)*),
        openedState = Option(text(Api.Field.User.OPENED_STATE)).filter(_.nonEmpty)
      )

  val FIELD_OF_ERROR: Map[String, String] = Map(
    FieldConst.User.NAME -> Api.Field.User.NAME,
    FieldConst.User.USERNAME -> Api.Field.User.USERNAME,
    FieldConst.User.EMAIL -> Api.Field.User.EMAIL,
    FieldConst.User.PASSWORD -> Api.Field.User.PASSWORD,
    FieldConst.User.ACCOUNT_TYPE -> Api.Field.User.ACCOUNT_TYPE,
    FieldConst.User.GRANTS -> Api.Field.User.LIBRARY_IDS,
    FieldConst.User.OPENED_STATE -> Api.Field.User.OPENED_STATE
  )

  final case class AccountCard(account: User, libraries: List[(Repository, Permissions)])

  def startTab(cards: List[AccountCard]): AccountType =
    List(AccountType.Admin, AccountType.User, AccountType.Guest)
      .find(accountType => cards.exists(_.account.accountType == accountType))
      .getOrElse(if RequestContext.holdsAnywhere(Permission.CreateUsers) then AccountType.User else AccountType.Guest)

  def accounts(viewer: User): Html =
    val libraries = App.altitude.service.repository.getAccessibleTo(viewer).map(library => library.persistedId -> library).toMap
    val cards = App.altitude.service.user.accountsVisibleTo(viewer).map {
      (account, grants) =>
        val held = grants.flatMap(grant => libraries.get(grant.repositoryId).map(_ -> grant.permissions))
        AccountCard(account, held.sortBy((repository, _) => (SortKey.of(repository.name), repository.persistedId)))
    }
    htmx.html.user_accounts(cards, viewer, startTab(cards))

  def ceilingOf(creator: User): Ceiling =
    val libraries = App.altitude.service.repository.getAccessibleTo(creator)
    if creator.accountType == AccountType.Admin then
      Ceiling(isAdmin = true, libraries.map(LibraryCeiling(_, users = true, guests = true, Permissions.all)))
    else
      val grants = App.altitude.service.repository.getGrants(creator)
      Ceiling(
        isAdmin = false,
        libraries.flatMap {
          library =>
            grants
              .get(library.persistedId)
              .filter(held => held.has(Permission.CreateUsers) || held.has(Permission.CreateGuests))
              .map(held => LibraryCeiling(library, held.has(Permission.CreateUsers), held.has(Permission.CreateGuests), held))
        }
      )

class UserActionController extends BaseController:
  import UserActionController.*

  private def users = App.altitude.service.user

  @requireLogin()
  @requireAccountCreator()
  @cask.get(Urls.User.accounts.path)
  def htmxAccounts(repoId: String)(using request: Request): Response[String] =
    htmlResponse(UserActionController.accounts(RequestContext.getAccount))

  @requireLogin()
  @requireAccountCreator()
  @cask.get(Urls.User.addDialog.path)
  def showAddDialog(repoId: String)(using request: Request): Response[String] =
    val ceiling = ceilingOf(RequestContext.getAccount)
    val accountType = ceiling.types.find(_ != AccountType.Admin)
    val here = ceiling.libraries.find(_.library.persistedId == repoId).filter {
      row => accountType.contains(AccountType.User) && row.users || accountType.contains(AccountType.Guest) && row.guests
    }
    val grants = here.map {
      row =>
        val preset =
          if accountType.contains(AccountType.User) then AccountForm.PRESET
          else Permissions.none
        row.library.persistedId -> Permissions(preset.mask & row.permissions.mask)
    }.toMap
    htmlResponse(htmx.html.account_form(AccountForm(accountType = accountType, grants = grants), ceiling))

  @requireLogin()
  @requireAccountCreator()
  @cask.post(Urls.User.add.path)
  def htmxAdd(repoId: String)(using request: Request): Response[String] =
    answering {
      val creator = RequestContext.getAccount
      val form = AccountForm.submittedIn(unscrubbedJson.get)
      submitted(form, ceilingOf(creator)) {
        val created =
          users.create(creator.persistedId, form.toUser, form.password, form.grants, BaseController.clientIpOf(request))
        logger.info(s"Account [${creator.persistedId}] created account [${created.persistedId}]")
        dialogSuccessResponse(ujson.Obj("message" -> s"${created.name} added"))
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.User.editDialog.path)
  def showEditDialog(repoId: String, accountId: String)(using request: Request): Response[String] =
    answering {
      val opened = AccountForm.ofAccount(users.openForEdit(uuid(accountId)))
      htmlResponse(htmx.html.account_form(opened, ceilingOf(RequestContext.getAccount)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.User.edit.path)
  def htmxEdit(repoId: String)(using request: Request): Response[String] =
    answering {
      val admin = RequestContext.getAccount
      val form = AccountForm.submittedIn(unscrubbedJson.get)
      val accountId = form.accountId.getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED))
      submitted(form.copy(storedName = Some(users.getById(accountId).name)), ceilingOf(admin)) {
        val account = form.toUser.copy(id = Some(accountId))
        val updated =
          users.update(
            admin.persistedId,
            account,
            form.grants,
            form.openedState.getOrElse(""),
            BaseController.clientIpOf(request))
        dialogSuccessResponse(ujson.Obj("message" -> s"${updated.name} saved"))
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.User.passwordDialog.path)
  def showSetPasswordDialog(repoId: String, accountId: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.set_password_dialog(users.getById(uuid(accountId))))
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.User.password.path)
  def htmxSetPassword(repoId: String)(using request: Request): Response[String] =
    answering {
      val admin = RequestContext.getAccount
      val json = unscrubbedJson.get
      val accountId = accountIdOf(json)
      val password = fieldText(json, Api.Field.User.PASSWORD)
      val account = users.getById(accountId)
      submitting(errors => htmx.html.set_password_dialog(account, errors.values.mkString(" "))) {
        val session = users.setPassword(admin.persistedId, accountId, password, BaseController.clientIpOf(request))
        dialogSuccessResponse(ujson.Obj("message" -> s"Password set for ${account.name}"))
          .copy(cookies = session.toSeq.map(SessionController.authCookie(_, _)))
      }
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.User.deactivate.path)
  def htmxDeactivate(repoId: String)(using request: Request): Response[String] =
    answering {
      val accountId = accountIdOf(unscrubbedJson.get)
      users.deactivate(RequestContext.getAccount.persistedId, accountId, BaseController.clientIpOf(request))
      noContentResponse
    }

  @requireLogin()
  @requireAdmin()
  @cask.put(Urls.User.reactivate.path)
  def htmxReactivate(repoId: String)(using request: Request): Response[String] =
    answering {
      val accountId = accountIdOf(unscrubbedJson.get)
      users.reactivate(RequestContext.getAccount.persistedId, accountId, BaseController.clientIpOf(request))
      noContentResponse
    }

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.User.deleteDialog.path)
  def showDeleteDialog(repoId: String, accountId: String)(using request: Request): Response[String] =
    answering {
      val account = users.getById(uuid(accountId))
      htmlResponse(htmx.html.delete_account_dialog(account, users.countOwnedAssets(accountId)))
    }

  @requireLogin()
  @requireAdmin()
  @cask.delete(Urls.User.delete.path)
  def htmxDelete(repoId: String, accountId: String)(using request: Request): Response[String] =
    answering {
      val admin = RequestContext.getAccount
      val account = users.getById(uuid(accountId))
      val moved = users.delete(admin.persistedId, accountId, BaseController.clientIpOf(request))
      logger.info(
        s"Account [${admin.persistedId}] deleted account [${Util.printable(accountId, 36)}]; [$moved] assets moved to it")
      dialogSuccessResponse(ujson.Obj("message" -> s"${account.name} deleted"))
    }

  private def accountIdOf(json: ujson.Obj): String =
    uuid(json.obj.get(Api.Field.User.ACCOUNT_ID).flatMap(_.strOpt).getOrElse(throw ValidationException(C.Msg.Err.VALUE_REQUIRED)))

  private def submitted(form: AccountForm, ceiling: Ceiling)(write: => Response[String]): Response[String] =
    submitting(htmx.html.account_form(form, ceiling, _), fieldOf = FIELD_OF_ERROR) {
      val adding = form.accountId.isEmpty
      val formErrors =
        Option.when(form.accountType.isEmpty)(Api.Field.User.ACCOUNT_TYPE -> C.Msg.Err.ACCOUNT_TYPE_REQUIRED).toMap ++
          Option.when(adding && form.password != form.passwordRepeat)(
            Api.Field.User.PASSWORD2 -> C.Msg.Err.PASSWORDS_DO_NOT_MATCH)

      if formErrors.nonEmpty then
        val refused = ValidationException()
        refused.errors ++= users.fieldErrors(form.toUser, form.grants, Option.when(adding)(form.password)) ++ formErrors
        throw refused
      write
    }

  initialize()
