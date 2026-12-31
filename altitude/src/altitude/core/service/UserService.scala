package altitude.core.service

import com.typesafe.config.Config
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.MDC

import scala.util.control.NonFatal

import altitude.core._
import altitude.core.dao.AccountSessionDao
import altitude.core.dao.RepositoryGrantDao
import altitude.core.dao.UserDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.dao.jdbc.BaseDao.newDuplicateExceptionOrRethrow
import altitude.core.models.AccountSession
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.AuditEventType
import altitude.core.models.Login
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.RepositoryGrant
import altitude.core.models.User
import altitude.core.transactions.TransactionManager
import altitude.core.util.NameKey
import altitude.core.util.PasswordHash
import altitude.core.util.Sha256
import altitude.core.util.SortKey
import altitude.core.util.Util

object UserService:

  final case class EditForm(account: User, grants: Map[String, Permissions], state: String)

  final case class AccountTimes(createdAt: Option[Instant], lastLoginAt: Option[Instant])

  def editState(account: User, grants: Map[String, Permissions]): String =
    val fields = List(
      account.name,
      account.username,
      account.email,
      account.accountType.toString,
      account.canCreateLibraries.toString,
      account.grantsNewLibraries.toString,
      account.newLibraryPermissions.mask.toString
    ) ++ grants.toList.sortBy(_._1).map((repositoryId, permissions) => s"$repositoryId:${permissions.mask}")
    Sha256.hex(fields.mkString("\u0000").getBytes(StandardCharsets.UTF_8))

  def checkLogin[A](login: String, password: String)(
      find: (String, Boolean) => Option[(A, String)]): (Option[(A, String)], Boolean) =
    val key = NameKey.of(login)
    // PostgreSQL refuses a NUL in a text parameter, so the lookup would fail with an SQL error
    val found = if login.exists(_.isControl) then None else find(key, key.contains('@'))
    (found, PasswordHash.matches(password, found.fold(PasswordHash.OF_NOBODY)(_._2)))

  def printableLogin(login: String): String = Util.printable(login, maxLength = 64)

  private val DEV_LOGIN_RETRY_AFTER = Duration.ofSeconds(30)

  private val TOKEN_BYTES = 32

  private val random = SecureRandom()

  private def newToken(): String =
    val bytes = new Array[Byte](TOKEN_BYTES)
    random.nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)

  private def hashOf(token: String): String = Sha256.hex(token.getBytes(StandardCharsets.UTF_8))

  def sessionExpiry(now: Instant = Instant.now): Instant =
    now.plus(Duration.ofDays(Const.Security.MEMBER_ME_COOKIE_EXPIRATION_DAYS)).truncatedTo(ChronoUnit.SECONDS)

  def devCredentials(config: Config, environment: String = Environment.CURRENT): Option[(String, String)] =
    val login = Environment.devSetting(config, Const.Conf.DEV_USER, environment)
    val password = Environment.devSetting(config, Const.Conf.DEV_PASSWORD, environment)
    Option.when(login.nonEmpty && password.nonEmpty)((login, password))

class UserService(val app: Altitude) extends BaseService[User]:
  protected val dao: UserDao = app.DAO.user
  private val grantDao: RepositoryGrantDao = app.DAO.repositoryGrant

  override protected val txManager: TransactionManager = app.txManager

  private val sessionDao: AccountSessionDao = app.DAO.accountSession

  private def tellChange(accountId: String, change: AccountChanges.Change): Unit =
    txManager.afterCommit(app.service.accountChanges.tell(accountId, change))

  def switchContextToUser(user: User): Unit =
    RequestContext.account.value = Some(user)
    MDC.put(Const.LogContext.USER, user.persistedId)

  def loginAndSetUser(login: String, password: String, clientIp: Option[String] = None): Option[(User, String, Instant)] =
    val (found, passwordMatches) =
      UserService.checkLogin(login, password)((key, byEmail) => txManager.asReadOnly(dao.getWithPasswordHash(key, byEmail)))

    def failed(): None.type =
      txManager.withTransaction {
        app.service.audit.record(
          AuditEventType.LoginFailed,
          actor = None,
          target = found.map(_._1),
          detail = ujson.Obj("login" -> UserService.printableLogin(login)),
          clientIp = clientIp
        )
      }
      None

    found.filter((account, _) => passwordMatches && account.isActive) match
      case None => failed()
      case Some((account, checkedHash)) =>
        val id = account.persistedId
        val session = txManager.withTransaction {
          val isAsChecked = dao.lockWithPasswordHash(id).exists {
            (locked, hash) => locked.isActive && (hash == checkedHash || PasswordHash.matches(password, hash))
          }
          Option.when(isAsChecked) {
            dao.recordLogin(id)
            app.service.audit.record(AuditEventType.LoginSucceeded, actor = Some(account), clientIp = clientIp)
            startSession(id)
          }
        }

        session match
          case None => failed()
          case Some((token, expiresAt)) =>
            if PasswordHash.isOutdated(checkedHash) then rehash(id, password, checkedHash)
            switchContextToUser(account)
            Some((account, token, expiresAt))

  private[core] def rehash(accountId: String, password: String, checkedHash: String): Unit =
    try
      val hash = PasswordHash.of(password)
      txManager.withTransaction {
        if dao.replacePasswordHash(accountId, checkedHash, hash) > 0 then
          txManager.afterCommit(logger.info(s"Replaced the outdated password hash of account [$accountId]"))
      }
    catch case NonFatal(e) => logger.warn(s"Could not replace the outdated password hash of account [$accountId]", e)

  def startSession(accountId: String): (String, Instant) =
    val token = UserService.newToken()
    val expiresAt = UserService.sessionExpiry()
    txManager.withTransaction {
      sessionDao.deleteExpired(accountId, Util.utcNow)
      sessionDao.add(AccountSession(UserService.hashOf(token), accountId, Util.utcClockOf(expiresAt)))
    }
    (token, expiresAt)

  def checkToken(token: String): Option[Login] =
    val login = txManager.asReadOnly {
      sessionDao
        .getByTokenHash(UserService.hashOf(token))
        .map(session => (session.accountId, Util.instantOf(session.expiresAt)))
        .filter((_, expiresAt) => expiresAt.isAfter(Instant.now))
        .flatMap(loginOf)
    }
    login.foreach(found => switchContextToUser(found.account))
    login

  def loginOf(accountId: String, expiresAt: Instant): Option[Login] =
    txManager.asReadOnly {
      val account =
        try Some(dao.getById(accountId))
        catch case _: NotFoundException => None
      account.filter(_.isActive).map(Login(_, grantsOf(accountId), expiresAt))
    }

  def logout(token: String): Unit =
    txManager.withTransaction {
      val tokenHash = UserService.hashOf(token)
      sessionDao.getByTokenHash(tokenHash).foreach {
        session =>
          sessionDao.deleteByTokenHash(tokenHash)
          txManager.afterCommit(logger.info(s"Account [${session.accountId}] logged out"))
          tellChange(session.accountId, AccountChanges.Change.Changed)
      }
    }

  override def add(objIn: User): User =
    throw NotImplementedError("Use the alternate add() method with password")

  def add(objIn: User, password: String): User =
    val account = User.valid(objIn)

    txManager.withTransaction {
      val passwordHash = PasswordHash.of(password)
      val added =
        try dao.addUser(account, passwordHash)
        catch case e: SQLException => throw newDuplicateExceptionOrRethrow(e)
      logger.debug(s"Added account [${added.persistedId}]")
      added
    }

  def create(
      creatorId: String,
      model: User,
      password: String,
      grants: Map[String, Permissions],
      clientIp: Option[String] = None): User =
    val (account, accountGrants) = valid(model, grants, Some(password))
    val passwordHash = PasswordHash.of(password)

    txManager.withTransaction {
      val creator = dao.lockById(creatorId)
      if !creator.isActive then throw ForbiddenException(Const.Msg.Err.FORBIDDEN_INACTIVE)
      if creator.accountType != AccountType.Admin then withinCeiling(creator, model, accountGrants)

      val added = whileKeysFree(dao.addUser(account.copy(isActive = true, createdByAccountId = Some(creatorId)), passwordHash))
      app.service.repository.replaceGrants(added.persistedId, accountGrants)
      app.service.audit.record(
        AuditEventType.AccountCreated,
        actor = Some(creator),
        target = Some(added),
        detail = ujson.Obj("accountType" -> added.accountType.toString, "grants" -> grantsJson(accountGrants)),
        clientIp = clientIp
      )
      added
    }

  def update(
      actorId: String,
      model: User,
      grants: Map[String, Permissions],
      openedState: String,
      clientIp: Option[String] = None): User =
    val (account, accountGrants) = valid(model, grants, None)

    txManager.withTransaction {
      val admins = dao.lockActiveAdmins()
      val actor = activeAdmin(actorId, admins)
      val stored = dao.lockById(account.persistedId)
      val heldGrants = grantsOf(stored.persistedId)
      if UserService.editState(stored, heldGrants) != openedState then
        logger.info(s"Account [$actorId] saved account [${stored.persistedId}] over a change since its form was opened")
        throw Validators.refusal(FieldConst.User.OPENED_STATE, Const.Msg.Err.ACCOUNT_CHANGED)
      val typeChanged = stored.accountType != account.accountType

      if typeChanged && stored.accountType == AccountType.Admin && stored.id == actor.id then
        throw Validators.refusal(FieldConst.User.ACCOUNT_TYPE, Const.Msg.Err.OWN_ACCOUNT)

      whileKeysFree(dao.update(account))
      app.service.repository.replaceGrants(stored.persistedId, accountGrants)

      val snapshot = AccountSnapshot.of(account)
      if snapshot != AccountSnapshot.of(stored) then
        val rewritten = app.DAO.asset.rewriteImporterRecords(snapshot)
        logger.debug(s"Rewrote the importer record of [$rewritten] assets of account [${stored.persistedId}]")

      if typeChanged && stored.accountType == AccountType.Admin then
        pauseScannedFor(account, Const.ScannedDirectory.OWNER_DEMOTED, actor)

      def record(event: AuditEventType, detail: ujson.Obj): Unit =
        app.service.audit.record(event, actor = Some(actor), target = Some(account), detail = detail, clientIp = clientIp): Unit

      val edited = List(
        "name" -> (stored.name != account.name),
        "username" -> (stored.username != account.username),
        "email" -> (stored.email != account.email),
        "canCreateLibraries" -> (stored.canCreateLibraries != account.canCreateLibraries)
      ).collect { case (field, true) => field }
      if edited.nonEmpty then record(AuditEventType.AccountEdited, ujson.Obj("changed" -> ujson.Arr.from(edited)))
      if typeChanged then
        record(
          AuditEventType.AccountTypeChanged,
          ujson.Obj("from" -> stored.accountType.toString, "to" -> account.accountType.toString))
      if heldGrants != accountGrants || stored.grantsNewLibraries != account.grantsNewLibraries ||
        stored.newLibraryPermissions != account.newLibraryPermissions
      then
        record(
          AuditEventType.PermissionsChanged,
          ujson.Obj(
            "grants" -> grantsJson(accountGrants),
            "newLibraries" -> (if account.grantsNewLibraries then permissionsJson(account.newLibraryPermissions) else ujson.Null)
          )
        )

      dao.getById(stored.persistedId)
    }

  def namesOf(accountIds: Set[String]): Map[String, String] =
    txManager.asReadOnly {
      dao.getByIds(accountIds).map(account => account.persistedId -> account.name).toMap
    }

  def accountTimes(accountId: String): UserService.AccountTimes =
    txManager.asReadOnly {
      val account = dao.getById(accountId)
      UserService.AccountTimes(account.createdAt.map(Util.instantOf), account.lastLoginAt.map(Util.instantOf))
    }

  def openForEdit(accountId: String): UserService.EditForm =
    txManager.asReadOnly {
      val account = dao.getById(accountId)
      val grants = grantsOf(accountId)
      UserService.EditForm(account, grants, UserService.editState(account, grants))
    }

  private def grantsOf(accountId: String): Map[String, Permissions] =
    grantDao.getByAccount(accountId).map(grant => grant.repositoryId -> grant.permissions).toMap

  def deactivate(actorId: String, accountId: String, clientIp: Option[String] = None): Unit =
    changeActive(actorId, accountId, active = false, clientIp)

  def reactivate(actorId: String, accountId: String, clientIp: Option[String] = None): Unit =
    changeActive(actorId, accountId, active = true, clientIp)

  private def changeActive(actorId: String, accountId: String, active: Boolean, clientIp: Option[String]): Unit =
    txManager.withTransaction {
      val admins = dao.lockActiveAdmins()
      val actor = activeAdmin(actorId, admins)
      val target = dao.lockById(accountId)
      if !active then refuseRemoval(actor, target)

      if target.isActive != active then
        dao.setActive(accountId, active)
        if !active then
          endSessions(accountId)
          pauseScannedFor(target, Const.ScannedDirectory.OWNER_DEACTIVATED, actor)
        app.service.audit.record(
          if active then AuditEventType.AccountReactivated else AuditEventType.AccountDeactivated,
          actor = Some(actor),
          target = Some(target),
          clientIp = clientIp)
    }

  private def endSessions(accountId: String): Unit =
    sessionDao.deleteByAccount(accountId)
    tellChange(accountId, AccountChanges.Change.SignedOut)

  private def pauseScannedFor(owner: User, reason: String, actor: User): Unit =
    app.service.watchFolder.pauseOwnedBy(owner.persistedId, reason)
    app.service.externalFolder.pauseOwnedBy(owner, reason, actor)

  def delete(actorId: String, accountId: String, clientIp: Option[String] = None): Int =
    txManager.withTransaction {
      val admins = dao.lockActiveAdmins()
      val actor = activeAdmin(actorId, admins)
      val target = dao.lockById(accountId)
      refuseRemoval(actor, target)

      app.DAO.asset.lockOfAccount(accountId)
      val moved = app.DAO.asset.reassignOwner(accountId, actorId)
      app.service.watchFolder.passOn(accountId, actorId)
      app.service.externalFolder.passOn(accountId, actorId)
      app.DAO.imports.lockDeliveredBy(accountId)
      dao.deleteById(accountId)
      app.service.audit.record(
        AuditEventType.AccountDeleted,
        actor = Some(actor),
        target = Some(target),
        detail = ujson.Obj("assetsMoved" -> moved),
        clientIp = clientIp)
      tellChange(accountId, AccountChanges.Change.Changed)
      moved
    }

  def lockImporter(accountId: String): User =
    txManager.withTransaction {
      dao.shareLock(accountId) match
        case None => throw ImporterUnavailableException(Const.Msg.Err.IMPORTER_GONE)
        case Some(account) if !account.isActive => throw ImporterUnavailableException(Const.Msg.Err.IMPORTER_DEACTIVATED)
        case Some(account) => account
    }

  def shareLock(accountId: String): Unit =
    txManager.withTransaction {
      dao.shareLock(accountId): Unit
    }

  def lockActor(accountId: String, mustBeAdmin: Boolean = false): User =
    txManager.withTransaction {
      val actor =
        dao.shareLock(accountId).filter(_.isActive).getOrElse(throw ForbiddenException(Const.Msg.Err.FORBIDDEN_INACTIVE))
      if mustBeAdmin && actor.accountType != AccountType.Admin then throw ForbiddenException(Const.Msg.Err.FORBIDDEN_ADMIN)
      actor
    }

  def countOwnedAssets(accountId: String): Int =
    txManager.asReadOnly {
      app.DAO.asset.countOwnedBy(accountId)
    }

  def setPassword(
      actorId: String,
      accountId: String,
      password: String,
      clientIp: Option[String] = None): Option[(String, Instant)] =
    validPassword(FieldConst.User.PASSWORD, password).foreach(e => throw e)
    val passwordHash = PasswordHash.of(password)

    txManager.withTransaction {
      val actor = activeAdmin(actorId, dao.lockActiveAdmins())
      val target = dao.lockById(accountId)
      writePassword(actor, target, passwordHash, clientIp)
      Option.when(actorId == accountId)(startSession(accountId))
    }

  def changeOwnPassword(
      accountId: String,
      currentPassword: String,
      newPassword: String,
      clientIp: Option[String] = None): (String, Instant) =
    validPassword(FieldConst.User.PASSWORD, newPassword).foreach(e => throw e)

    val checkedHash = txManager.asReadOnly {
      val account = dao.getById(accountId)
      dao.getWithPasswordHash(account.usernameKey, byEmail = false).map(_._2)
    }
    val wrong = Validators.refusal(FieldConst.User.CURRENT_PASSWORD, Const.Msg.Err.WRONG_PASSWORD)
    if !checkedHash.exists(hash => PasswordHash.matches(currentPassword, hash)) then
      logger.warn(s"Account [$accountId] gave a wrong current password from [${clientIp.getOrElse("unknown")}]")
      txManager.withTransaction {
        val account = dao.getById(accountId)
        app.service.audit
          .record(AuditEventType.PasswordChangeFailed, actor = Some(account), target = Some(account), clientIp = clientIp)
      }
      throw wrong
    val passwordHash = PasswordHash.of(newPassword)

    txManager.withTransaction {
      val (account, hash) = dao.lockWithPasswordHash(accountId).getOrElse(throw NotFoundException(s"No account [$accountId]"))
      if !checkedHash.contains(hash) || !account.isActive then throw wrong
      writePassword(account, account, passwordHash, clientIp)
      startSession(accountId)
    }

  private def writePassword(actor: User, target: User, passwordHash: String, clientIp: Option[String]): Unit =
    dao.setPasswordHash(target.persistedId, passwordHash)
    app.service.audit.record(AuditEventType.PasswordSet, actor = Some(actor), target = Some(target), clientIp = clientIp)
    endSessions(target.persistedId)

  def accountsVisibleTo(viewer: User): List[(User, List[RepositoryGrant])] =
    txManager.asReadOnly {
      val isAdmin = viewer.accountType == AccountType.Admin
      val accounts =
        if isAdmin then dao.getAll else dao.getCreatedBy(viewer.persistedId).filter(_.accountType != AccountType.Admin)
      val visible = if isAdmin then None else Some(grantDao.getByAccount(viewer.persistedId).map(_.repositoryId).toSet)
      val grants = grantDao
        .getByAccounts(accounts.map(_.persistedId).toSet)
        .filter(grant => visible.forall(_.contains(grant.repositoryId)))
        .groupBy(_.accountId)

      accounts
        .sortBy(account => (SortKey.of(account.name), account.persistedId))
        .map(account => account -> grants.getOrElse(account.persistedId, Nil))
    }

  private def valid(model: User, grants: Map[String, Permissions], password: Option[String]): (User, Map[String, Permissions]) =
    val (account, shapedGrants, errors) = checked(model, grants, password)
    errors.headOption.foreach {
      (_, message) =>
        val ex = ValidationException(message)
        ex.errors ++= errors
        throw ex
    }
    (account, shapedGrants)

  def fieldErrors(model: User, grants: Map[String, Permissions], password: Option[String]): Map[String, String] =
    checked(model, grants, password)._3.toMap

  private def checked(
      model: User,
      grants: Map[String, Permissions],
      password: Option[String]): (User, Map[String, Permissions], scala.collection.mutable.LinkedHashMap[String, String]) =
    val (shaped, shapedGrants) = shapedByType(model, grants)
    val errors = scala.collection.mutable.LinkedHashMap[String, String]()
    val account =
      try User.valid(shaped)
      catch
        case e: ValidationException =>
          errors ++= e.errors
          shaped

    password.flatMap(validPassword(FieldConst.User.PASSWORD, _)).foreach(errors ++= _.errors)
    if account.accountType != AccountType.Admin && shapedGrants.isEmpty then
      errors += FieldConst.User.GRANTS -> Const.Msg.Err.LIBRARY_REQUIRED
    (account, shapedGrants, errors)

  private def shapedByType(model: User, grants: Map[String, Permissions]): (User, Map[String, Permissions]) =
    val account = if model.grantsNewLibraries then model else model.copy(newLibraryPermissions = Permissions.none)
    account.accountType match
      case AccountType.Admin =>
        (
          account.copy(canCreateLibraries = false, grantsNewLibraries = false, newLibraryPermissions = Permissions.none),
          Map.empty)
      case AccountType.Guest =>
        (
          account.copy(canCreateLibraries = false, newLibraryPermissions = Permissions.none),
          grants.view.mapValues(_ => Permissions.none).toMap)
      case AccountType.User => (account, grants)

  private def validPassword(field: String, password: String): Option[ValidationException] =
    val (min, max) = (Api.Constraints.MIN_PASSWORD_LENGTH, Api.Constraints.MAX_PASSWORD_LENGTH)
    Option.when(password.length < min || password.length > max)(
      Validators.refusal(field, Const.Msg.Err.PASSWORD_LENGTH.format(min, max)))

  private def withinCeiling(creator: User, account: User, grants: Map[String, Permissions]): Unit =
    def refuse(why: String): Nothing =
      logger.warn(s"Account [${creator.persistedId}] refused an account above its ceiling: $why")
      throw ForbiddenException(Const.Msg.Err.FORBIDDEN_CEILING)

    if account.accountType == AccountType.Admin then refuse("an Admin")
    if account.canCreateLibraries || account.grantsNewLibraries || !account.newLibraryPermissions.isEmpty then
      refuse("the Create Libraries flag or the new-Library grant")

    val needed = if account.accountType == AccountType.Guest then Permission.CreateGuests else Permission.CreateUsers
    val held = grantDao.getByAccount(creator.persistedId).map(grant => grant.repositoryId -> grant.permissions).toMap
    grants.foreach {
      (repositoryId, permissions) =>
        val within = held.get(repositoryId).exists(own => own.has(needed) && (permissions.mask & ~own.mask) == 0)
        if !within then refuse(s"$permissions in [${Util.printable(repositoryId, 36)}]")
    }

  private def activeAdmin(actorId: String, admins: List[User]): User =
    admins.find(_.id.contains(actorId)).getOrElse(throw ForbiddenException(Const.Msg.Err.FORBIDDEN_ADMIN))

  private def refuseRemoval(actor: User, target: User): Unit =
    if target.id == actor.id then throw IllegalOperationException(Const.Msg.Err.OWN_ACCOUNT)

  private def whileKeysFree[A](write: => A): A =
    try write
    catch
      case e: SQLException if BaseDao.violates(e, UserDao.EMAIL_KEY_INDEX) =>
        throw Validators.refusal(FieldConst.User.EMAIL, Const.Msg.Err.EMAIL_TAKEN)
      case e: SQLException if BaseDao.violates(e, UserDao.USERNAME_KEY_INDEX) =>
        throw Validators.refusal(FieldConst.User.USERNAME, Const.Msg.Err.USERNAME_TAKEN)

  private def grantsJson(grants: Map[String, Permissions]): ujson.Obj =
    ujson.Obj.from(grants.toSeq.sortBy(_._1).map((repositoryId, permissions) => repositoryId -> permissionsJson(permissions)))

  private def permissionsJson(permissions: Permissions): ujson.Arr = ujson.Arr.from(permissions.toList.map(_.toString))

  def rememberLastActiveRepository(user: User, repoId: String): Boolean =
    // Every page load calls this, and SQLite has one writer at a time: the UPDATE alone would have each load wait for its turn
    val recorded = txManager.asReadOnly {
      dao.getById(user.persistedId).lastActiveRepoId
    }

    !recorded.contains(repoId) && txManager.withTransaction {
      val written = dao.rememberLastActiveRepository(user.persistedId, repoId)
      if written then logger.debug(s"Recorded [$repoId] as the last active repository of user [${user.persistedId}]")
      written
    }

  private val devCredentials: Option[(String, String)] = UserService.devCredentials(app.config)

  private val verifiedDevUser = AtomicReference[Option[((String, String), String)]](None)

  private val failedDevLogin = AtomicReference[Option[((String, String), Instant)]](None)

  def getDevUser: Option[Login] = devCredentials.flatMap(devUser)

  private[core] def devUser(credentials: (String, String)): Option[Login] =
    val now = Instant.now
    def failedRecently =
      failedDevLogin.get.exists((failed, at) => failed == credentials && at.plus(UserService.DEV_LOGIN_RETRY_AFTER).isAfter(now))

    verifiedDevUser.get.filter(_._1 == credentials).flatMap((_, id) => loginOf(id, UserService.sessionExpiry())) match
      case Some(found) =>
        switchContextToUser(found.account)
        Some(found)
      case None if failedRecently => None
      case None =>
        val (login, password) = credentials
        loginAndSetUser(login, password).map(_._1) match
          case Some(account) =>
            verifiedDevUser.set(Some((credentials, account.persistedId)))
            loginOf(account.persistedId, UserService.sessionExpiry())
          case None =>
            logger.warn(s"The dev user [${UserService.printableLogin(login)}] does not log in")
            verifiedDevUser.set(None)
            failedDevLogin.set(Some((credentials, now)))
            None
