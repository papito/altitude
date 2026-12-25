package altitude.core.service

import java.sql.SQLException

import scala.util.control.NonFatal

import altitude.core.{ Const => C }
import altitude.core.AlreadyInitializedException
import altitude.core.Altitude
import altitude.core.Api
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ObjectStoreException
import altitude.core.RequestContext
import altitude.core.ValidationException
import altitude.core.Validators
import altitude.core.dao.RepositoryDao
import altitude.core.dao.RepositoryGrantDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.dao.jdbc.BaseDao.newDuplicateExceptionOrRethrow
import altitude.core.models.AccountType
import altitude.core.models.AuditEventType
import altitude.core.models.Feature
import altitude.core.models.Folder
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Stats
import altitude.core.models.Storage
import altitude.core.models.User
import altitude.core.transactions.TransactionManager
import altitude.core.util.SortKey
import altitude.core.util.Util

class RepositoryService(val app: Altitude) extends BaseService[Repository]:
  protected val dao: RepositoryDao = app.DAO.repository
  private val grantDao: RepositoryGrantDao = app.DAO.repositoryGrant

  override protected val txManager: TransactionManager = app.txManager

  /** What a new Library can have for its Storage, as its forms list them */
  val storages: List[Storage] =
    Storage.ThisServer :: app.objectStores.keys.toList.sortBy(SortKey.of(_)).map(Storage.OnObjectStore(_))

  /**
   * The Storage that a form names for a new Library called `name`, or a `ValidationException` with an error for each of the two
   * that is refused. Where This server is all there is, a form asks for no Storage and names none.
   */
  def validStorage(storage: String, name: String): Storage =
    val refusal = ValidationException()
    try Repository.validName(name): Unit
    catch case ex: ValidationException => refusal.errors ++= ex.errors

    val named =
      if storage.isBlank && app.objectStores.isEmpty then Some(Storage.ThisServer) else storages.find(_.name == storage)
    if named.isEmpty then
      refusal.errors += Api.Field.STORAGE ->
        (if storage.isBlank then C.Msg.Err.STORAGE_REQUIRED else C.Msg.Err.STORAGE_GONE.format(storage))

    refusal.trigger()
    named.get

  /**
   * Adds a Library with its root folder, stats and new-Library grants ([[grantNewLibrary]]). A Library has no owner: an Admin
   * reaches it by type, anyone else by a grant. `repository_01` decides a name-key clash, so of two adds racing on one name, one
   * fails with a `DuplicateException`. `features` are those chosen for it; it follows the Defaults in the others.
   */
  def addRepository(
      name: String,
      storage: Storage,
      creatorId: Option[String] = None,
      features: Map[Feature, Boolean] = Map.empty): Repository =
    preparing(name, storage)(addPrepared(_, creatorId, features))

  /**
   * Makes the Library, has its Object store checked and marked, and runs `add`, which stores it by [[addPrepared]] in a
   * transaction of its own: the check takes as long as the Object store does, and holds none open. An Object store that fails the
   * check is a `ValidationException` at the Storage, and `add` does not run. Where `add` is refused, the mark is taken back.
   */
  def preparing[A](name: String, storage: Storage)(add: Repository => A): A =
    val library = Repository(
      id = Some(BaseDao.genId),
      name = Repository.validName(name),
      rootFolderId = BaseDao.genId,
      fileStoreType = storage.fileStoreType,
      fileStoreConfig = storage.fileStoreConfig
    )
    try app.service.fileStores.prepare(library)
    catch
      case failure: ObjectStoreException =>
        logger.warn(s"No Library was created on [${storage.name}], which failed its check: ${failure.getMessage}")
        val refusal = ValidationException()
        refusal.errors += Api.Field.STORAGE -> C.Msg.Err.STORAGE_CHECK_FAILED.format(failure.reason.cause)
        throw refusal

    try add(library)
    catch
      // The refusals, all from before the commit. After any other failure the Library may be stored, or be about to be, as where
      // the answer to the commit was lost. It would never be Reachable without its mark, and a mark without a Library harms nothing
      case refusal: (ValidationException | DuplicateException | ForbiddenException | IllegalOperationException |
            AlreadyInitializedException) =>
        app.service.fileStores.discard(library)
        throw refusal

  /** Stores the Library that [[preparing]] made: see [[addRepository]] */
  def addPrepared(
      repoToSave: Repository,
      creatorId: Option[String] = None,
      features: Map[Feature, Boolean] = Map.empty): Repository =
    // The add switches the request's Library to the new one; a refusal puts the caller's back, so the error response still names
    // the Library it came from
    val previousContext = RequestContext.repository.value
    try addRepositoryInContext(repoToSave, creatorId, features)
    catch
      case e: Throwable =>
        RequestContext.repository.value = previousContext
        throw e

  private def addRepositoryInContext(
      repoToSave: Repository,
      creatorId: Option[String],
      features: Map[Feature, Boolean]): Repository =
    txManager.withTransaction {
      val repo: Repository =
        try dao.add(repoToSave)
        catch
          case e: SQLException =>
            logger.debug(s"Adding repository [${repoToSave.name}] failed: ${e.getMessage}")
            if BaseDao.violates(e, RepositoryDao.NAME_KEY_INDEX) then
              throw DuplicateException(Some(C.Msg.Err.LIBRARY_NAME_TAKEN.format(repoToSave.name)))
            throw newDuplicateExceptionOrRethrow(e)

      // The folder and stats writes below act in the context Library
      switchContextToRepository(repo)

      logger.debug(s"Creating repository [$repo] system folders")

      val rootFolder = Folder(
        id = Some(contextRepo.rootFolderId),
        parentId = contextRepo.rootFolderId,
        name = FieldConst.Folder.Name.ROOT
      )

      app.service.folder.add(rootFolder)

      app.service.stats.createStat(Stats.SORTED_ASSETS)
      app.service.stats.createStat(Stats.SORTED_BYTES)

      app.service.stats.createStat(Stats.TRIAGE_ASSETS)
      app.service.stats.createStat(Stats.TRIAGE_BYTES)

      app.service.stats.createStat(Stats.RECYCLED_ASSETS)
      app.service.stats.createStat(Stats.RECYCLED_BYTES)
      app.settings.chooseFeatures(features)
      logger.debug(s"Created repository [$repo]")

      grantNewLibrary(repo, creatorId)
      repo
    }

  /**
   * Grants a new Library: their new-Library Permissions to accounts whose switch is on, and every Permission to a non-Admin
   * creator (by stored type). Each grant is audited as the creator's act (no actor at setup).
   *
   * The creator is read as its lock finds it, as `UserService.create` reads its creator: one deactivated or deleted since the
   * request's login was read is refused (`FORBIDDEN_INACTIVE`), and so is one that is no Admin and has lost the Create Libraries
   * flag (`FORBIDDEN_LIBRARY_CREATOR`), failing the add.
   */
  private def grantNewLibrary(repo: Repository, creatorId: Option[String]): Unit =
    // Rows are locked in the order of every account write, so none deadlocks with this: the active Admins first (an Admin's
    // account write takes them), then every grantee in ID order, before any grant is written. An Admin creator is among the
    // grantees, so without the Admins first it could hold a grantee's row that an Admin's edit of that grantee waits on.
    app.DAO.user.lockActiveAdmins()
    val locked = app.DAO.user.lockGrantees(creatorId)
    val actor = creatorId.map {
      id =>
        val account = locked.find(_.id.contains(id)).filter(_.isActive)
        account.getOrElse(throw ForbiddenException(C.Msg.Err.FORBIDDEN_INACTIVE))
    }
    actor.filterNot(account => account.accountType == AccountType.Admin || account.canCreateLibraries).foreach {
      _ => throw ForbiddenException(C.Msg.Err.FORBIDDEN_LIBRARY_CREATOR)
    }
    val creator = actor.filter(_.accountType != AccountType.Admin)

    def grant(account: User, permissions: Permissions): Unit =
      setGrant(account.persistedId, repo.persistedId, permissions)
      app.service.audit.record(
        AuditEventType.PermissionsChanged,
        actor = actor,
        target = Some(account),
        detail = ujson.Obj("library" -> repo.persistedId, "permissions" -> ujson.Arr.from(permissions.toList.map(_.toString)))
      ): Unit

    locked
      .filter(_.grantsNewLibraries)
      .filterNot(account => account.accountType == AccountType.Admin || creator.exists(_.id == account.id))
      .foreach(account => grant(account, account.newLibraryPermissions))

    creator.foreach(grant(_, Permissions.all))

  /**
   * The Libraries `account` can see, by name: case-insensitive and natural ("Client 2" before "Client 10"). Every Library for an
   * Admin; for anyone else, those it holds a grant in.
   */
  def getAccessibleTo(account: User): List[Repository] =
    txManager
      .asReadOnly {
        if account.accountType == AccountType.Admin then dao.getAll else dao.getGrantedTo(account.persistedId)
      }
      .sortBy(repository => (SortKey.of(repository.name), repository.persistedId))

  /**
   * Gives the account `permissions` in the Library, replacing what it held there. The account's type is read under its row lock,
   * not taken from a caller's model. The account's sessions pick the grant up at their next request.
   */
  def setGrant(accountId: String, repositoryId: String, permissions: Permissions): Unit =
    txManager.withTransaction {
      val account = app.DAO.user.lockById(accountId)
      checkGrant(account, repositoryId, permissions)
      grantDao.setGrant(accountId, repositoryId, permissions)

      txManager.afterCommit {
        logger.info(s"Account [$accountId] granted $permissions in [$repositoryId]")
        app.service.accountChanges.tell(accountId, AccountChanges.Change.Changed)
      }
    }

  /** Replaces all the account's grants (Library ID to Permissions) under the rules of [[setGrant]]; a refusal writes nothing */
  def replaceGrants(accountId: String, grants: Map[String, Permissions]): Unit =
    txManager.withTransaction {
      val account = app.DAO.user.lockById(accountId)
      grants.foreach((repositoryId, permissions) => checkGrant(account, repositoryId, permissions))

      grantDao.deleteByAccount(accountId)
      grants.foreach((repositoryId, permissions) => grantDao.setGrant(accountId, repositoryId, permissions))

      txManager.afterCommit {
        logger.info(s"Account [$accountId] holds grants in [${grants.size}] libraries")
        app.service.accountChanges.tell(accountId, AccountChanges.Change.Changed)
      }
    }

  // `getById` refuses an unknown Library; an Admin holds every Permission without grants, a Guest holds none
  private def checkGrant(account: User, repositoryId: String, permissions: Permissions): Unit =
    dao.getById(repositoryId)
    account.accountType match
      case AccountType.Admin =>
        throw IllegalOperationException("An Admin holds every Permission in every Library with no grant")
      case AccountType.Guest if !permissions.isEmpty => throw IllegalOperationException("A Guest holds no Permission")
      case _ =>

  /** The account's grants, Library ID to its Permissions there: what it may pass on to an account it creates */
  def getGrants(account: User): Map[String, Permissions] =
    txManager.asReadOnly {
      grantDao.getByAccount(account.persistedId).map(grant => grant.repositoryId -> grant.permissions).toMap
    }

  /**
   * The Library login and `/` open: the last active one while `user` can still see it, else the first they can see by name,
   * recorded as the new last active one; None when they can see none
   */
  def landingRepositoryOf(user: User): Option[Repository] =
    val (lastActiveId, accessible) = txManager.asReadOnly {
      (app.service.user.getById(user.persistedId).lastActiveRepoId, getAccessibleTo(user))
    }

    lastActiveId.flatMap(id => accessible.find(_.persistedId == id)).orElse {
      val first = accessible.headOption
      first.foreach {
        repo =>
          logger.debug(
            s"User [${user.persistedId}] lands in [${repo.persistedId}], the first accessible: last active [$lastActiveId]")
          app.service.user.rememberLastActiveRepository(user, repo.persistedId)
      }
      first
    }

  def getAll: List[Repository] =
    txManager.asReadOnly {
      dao.getAll
    }

  override def getById(id: String): Repository =
    if app.repositoriesById.contains(id) then return app.repositoriesById(id)

    val repo: Repository = super.getById(id)

    app.repositoriesById += (id -> repo)
    repo

  /** [[forEachRepository]], where a failure is logged by what the operation does, and the next repository still has its turn */
  private[service] def forEachRepositoryOrLog(what: String)(operation: Repository => Unit): Unit =
    try
      forEachRepository {
        repository =>
          try operation(repository)
          catch case NonFatal(e) => logger.error(s"$what failed. Repo: ${repository.name}", e)
      }
    // What is left to fail is the read of the repositories
    catch case NonFatal(e) => logger.error(s"$what failed for every repository", e)

  /**
   * Runs the operation in each repository's context, restoring the caller's after. The operation opens its own transactions, so
   * work it does after a commit, such as deleting files, follows that commit.
   */
  def forEachRepository(operation: Repository => Unit): Unit =
    getAll.foreach(repository => RequestContext.repository.withValue(Some(repository))(operation(repository)))

  /** As [[forEachRepository]], for one repository alone */
  def inRepository(repositoryId: String)(operation: Repository => Unit): Unit =
    val repository = getById(repositoryId)
    RequestContext.repository.withValue(Some(repository))(operation(repository))

  def switchContextToRepository(repo: Repository): Unit =
    logger.trace(s"Switching the repository context to [${repo.persistedId}]")
    RequestContext.repository.value = Some(repo)

  /**
   * Sets the Library a request's path names as the repository context, or none for an unknown one. An ID that is no UUID is
   * refused before any read: PostgreSQL compares a text parameter with a `CHAR(36)` ID as `bpchar`, ignoring trailing spaces, so
   * an ID padded with them would find its Library, and each such spelling would cost a read and a place in the cache.
   */
  def setContextFromRequest(repoId: Option[String]): Unit =
    repoId.foreach {
      id =>
        if !Validators.isUuid(id) then
          logger.debug(s"Repository [${Util.printable(id, 64)}] from the request is no ID; no context set")
        else
          try RequestContext.repository.value = Some(getById(id))
          catch case _: NotFoundException => logger.debug(s"Repository [$id] from the request not found; no context set")
    }
