package altitude.core.service

import java.sql.SQLException
import java.time.OffsetDateTime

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
import altitude.core.models.HistoryAction
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Stats
import altitude.core.models.Storage
import altitude.core.models.User
import altitude.core.transactions.TransactionManager
import altitude.core.util.NameKey
import altitude.core.util.Query
import altitude.core.util.SortKey
import altitude.core.util.Util

object RepositoryService:
  val WRITE_LIMIT: java.time.Duration = java.time.Duration.ofSeconds(10)

class RepositoryService(val app: Altitude, writeLimit: java.time.Duration = RepositoryService.WRITE_LIMIT)
  extends BaseService[Repository]:
  protected val dao: RepositoryDao = app.DAO.repository
  private val grantDao: RepositoryGrantDao = app.DAO.repositoryGrant

  override protected val txManager: TransactionManager = app.txManager

  val storages: List[Storage] =
    Storage.ThisServer :: app.objectStores.keys.toList.sortBy(SortKey.of(_)).map(Storage.OnObjectStore(_))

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

  def addRepository(
      name: String,
      storage: Storage,
      creatorId: Option[String] = None,
      features: Map[Feature, Boolean] = Map.empty): Repository =
    preparing(name, storage)(addPrepared(_, creatorId, features))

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
      // After any other failure the Library may be stored, as when the connection drops before the commit's answer arrives, and
      // it would be unusable without what `prepare` made for it
      case refusal: (ValidationException | DuplicateException | ForbiddenException | IllegalOperationException |
            AlreadyInitializedException) =>
        app.service.fileStores.discard(library)
        throw refusal

  def addPrepared(
      repoToSave: Repository,
      creatorId: Option[String] = None,
      features: Map[Feature, Boolean] = Map.empty): Repository =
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
        try refusingTakenName(repoToSave.name)(dao.add(repoToSave))
        catch
          case e: SQLException =>
            logger.debug(s"Adding repository [${repoToSave.name}] failed: ${e.getMessage}")
            throw newDuplicateExceptionOrRethrow(e)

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

  private def grantNewLibrary(repo: Repository, creatorId: Option[String]): Unit =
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

  def rename(name: String, actorId: String, clientIp: Option[String] = None): Unit =
    val valid = Repository.validName(name)
    val id = contextRepo.persistedId
    txManager.withTransactionWithin(writeLimit) {
      val actor = lockActingAdmin(actorId)
      val before = dao.getById(id).name
      if before != valid then
        val history = app.service.libraryHistory
        history.record(history.entryNaming(HistoryAction.LibraryRenamed, before, valid))
        val renamed = Map(FieldConst.Repository.NAME -> valid, FieldConst.Repository.NAME_KEY -> NameKey.of(valid))
        refusingTakenName(valid)(dao.updateById(id, renamed)): Unit
        app.service.audit.record(
          AuditEventType.LibraryRenamed,
          actor = Some(actor),
          detail = ujson.Obj("library" -> id, "from" -> before, "to" -> valid),
          clientIp = clientIp)
        txManager.afterCommit(app.repositoriesById.clear())
    }

  def delete(typedName: String, actorId: String, clientIp: Option[String] = None): Unit =
    val library = contextRepo
    val id = library.persistedId
    app.service.fileStores.refuseUnreachable(library)

    txManager.withTransactionWithin(writeLimit) {
      val actor = lockActingAdmin(actorId)
      val name = dao.getById(id).name
      if Repository.normalizedName(typedName) != name then
        throw Validators.refusal(FieldConst.Repository.NAME, C.Msg.Err.LIBRARY_NAME_MISMATCH)
      if dao.getAll.size == 1 then throw IllegalOperationException(C.Msg.Err.LAST_LIBRARY)

      dao.setDeleted(id): Unit
      val granted = grantDao.query(new Query().add(FieldConst.REPO_ID -> id)).records.map(_.accountId)
      app.service.audit.record(
        AuditEventType.LibraryDeleted,
        actor = Some(actor),
        detail = ujson.Obj("library" -> id, "name" -> name),
        clientIp = clientIp)

      txManager.afterCommit {
        app.repositoriesById.clear()
        app.service.fileStores.refuse(library)
        app.settings.forgetOverrides(id)
        granted.foreach(app.service.accountChanges.tell(_, AccountChanges.Change.Changed))
        app.service.libraryRemoval.begin(library)
      }
    }

  private def lockActingAdmin(actorId: String): User =
    app.DAO.user
      .lockActiveAdmins()
      .find(_.id.contains(actorId))
      .getOrElse(throw ForbiddenException(C.Msg.Err.FORBIDDEN_ADMIN))

  private def refusingTakenName[A](name: String)(write: => A): A =
    try write
    catch
      case e: SQLException if BaseDao.violates(e, RepositoryDao.NAME_KEY_INDEX) =>
        throw DuplicateException(Some(C.Msg.Err.LIBRARY_NAME_TAKEN.format(name)))

  def getAccessibleTo(account: User): List[Repository] =
    txManager
      .asReadOnly {
        if account.accountType == AccountType.Admin then dao.getAll else dao.getGrantedTo(account.persistedId)
      }
      .sortBy(repository => (SortKey.of(repository.name), repository.persistedId))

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

  private def checkGrant(account: User, repositoryId: String, permissions: Permissions): Unit =
    dao.getById(repositoryId)
    account.accountType match
      case AccountType.Admin =>
        throw IllegalOperationException("An Admin holds every Permission in every Library with no grant")
      case AccountType.Guest if !permissions.isEmpty => throw IllegalOperationException("A Guest holds no Permission")
      case _ =>

  def getGrants(account: User): Map[String, Permissions] =
    txManager.asReadOnly {
      grantDao.getByAccount(account.persistedId).map(grant => grant.repositoryId -> grant.permissions).toMap
    }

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
    app.repositoriesById.getOrLoad(id)(super.getById(id))

  private[service] def forEachRepositoryOrLog(what: String)(operation: Repository => Unit): Unit =
    try
      forEachRepository {
        repository =>
          try operation(repository)
          catch case NonFatal(e) => logger.error(s"$what failed. Repo: ${repository.name}", e)
      }
    catch case NonFatal(e) => logger.error(s"$what failed for every repository", e)

  private[service] def pruneHistoryOrLog(history: String, days: Int)(prune: OffsetDateTime => Int): Unit =
    if days == 0 then logger.debug(s"The $history is kept forever: nothing to prune")
    else
      val before = Util.utcNow.minusDays(days)
      forEachRepositoryOrLog(s"Pruning the $history") {
        repository =>
          val pruned = txManager.withTransaction(prune(before))
          val repo = s"Repo: ${repository.name}"
          if pruned > 0 then
            logger.info(s"Pruned ${Util.counted(pruned, "entry", "entries")} of the $history older than $days days. $repo")
          else logger.debug(s"No entry of the $history older than $days days to prune. $repo")
      }

  def forEachRepository(operation: Repository => Unit): Unit =
    getAll.foreach(repository => RequestContext.repository.withValue(Some(repository))(operation(repository)))

  def inRepository(repositoryId: String)(operation: Repository => Unit): Unit =
    val repository = getById(repositoryId)
    RequestContext.repository.withValue(Some(repository))(operation(repository))

  def switchContextToRepository(repo: Repository): Unit =
    logger.trace(s"Switching the repository context to [${repo.persistedId}]")
    RequestContext.repository.value = Some(repo)

  def setContextFromRequest(repoId: Option[String]): Unit =
    repoId.foreach {
      id =>
        // PostgreSQL ignores trailing spaces when it compares a CHAR(36), so an ID padded with them would find its Library and be
        // cached once for each spelling
        if !Validators.isUuid(id) then
          logger.debug(s"Repository [${Util.printable(id, 64)}] from the request is no ID; no context set")
        else
          try RequestContext.repository.value = Some(getById(id))
          catch case _: NotFoundException => logger.debug(s"Repository [$id] from the request not found; no context set")
    }
