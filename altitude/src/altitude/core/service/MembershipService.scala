package altitude.core.service

import altitude.core.DuplicateException
import altitude.core.dao.MembershipDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BaseModel

object MembershipService:

  case class Joined(assetIds: Set[String], intoBrowse: Set[String] = Set.empty)

abstract class MembershipService[Model <: BaseModel] extends BaseService[Model]:
  import MembershipService.Joined

  override protected val dao: MembershipDao[Model]

  protected def history: LibraryHistoryService = app.service.libraryHistory

  protected def renumbered(row: Model): Iterator[Model]

  protected def lockLive(assetIds: Set[String]): Unit = app.service.asset.shareLockLive(assetIds)

  protected def lockRemaining(assetIds: Set[String]): Unit = app.service.asset.shareLockRemaining(assetIds)

  def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    txManager.asReadOnly {
      dao.getMemberships(assetIds)
    }

  protected def added(row: Model, assetIds: Set[String]): Joined =
    txManager.withTransaction {
      val taken = app.service.asset.withStacks(assetIds)
      lockLive(taken)
      val joined = addMembers(row, taken)
      logger.debug(s"Added ${joined.assetIds.size} of ${taken.size} asset(s) to ${dao.tableName} [${row.persistedId}]")
      joined
    }

  protected def addMembers(row: Model, assetIds: Set[String], withKept: Boolean = false): Joined =
    txManager.withTransaction {
      val added = dao.addAssets(row.persistedId, assetIds)
      Joined(if withKept then added ++ dao.keepAssets(row.persistedId, assetIds) else added)
    }

  protected def removed(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      lockLive(assetIds)
      val removed = dao.removeAssets(row.persistedId, assetIds)
      logger.debug(s"Removed ${removed.size} asset(s) from ${dao.tableName} [${row.persistedId}]")
      removed
    }

  private[service] def lockMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    txManager.withTransaction {
      dao.shareLockAll(dao.getMemberships(assetIds).keySet): Unit
      // On PostgreSQL, a row read before its lock can have been deleted while the lock was waited for
      dao.getMemberships(assetIds)
    }

  /** Writes no `enterBrowse` and takes no Stacks: for a caller that holds the assets and the rows they are added to */
  private[service] def addToEach(assetsOf: Map[String, Set[String]]): Map[String, Set[String]] =
    txManager.withTransaction {
      assetsOf.toList.sortBy(_._1).map((id, assetIds) => id -> dao.addAssets(id, assetIds)).filter(_._2.nonEmpty).toMap
    }

  /** For a caller that holds the assets and the rows they are taken out of */
  private[service] def removeFromEach(assetsOf: Map[String, Set[String]]): Map[String, Set[String]] =
    txManager.withTransaction {
      assetsOf.toList.sortBy(_._1).map((id, assetIds) => id -> dao.removeAssets(id, assetIds)).toMap
    }

  override def deleteById(id: String): Int =
    throw NotImplementedError("Use the alternate delete() method, which answers the change")

  protected def deleted(id: String): (Model, Set[String]) =
    txManager.withTransaction {
      val row = dao.lockById(id).getOrElse(throw BaseDao.notFound(dao.tableName, id))
      val assetIds = dao.removeAllAssets(id)
      dao.deleteById(id): Unit
      logger.info(s"Deleted ${dao.tableName} [$id], with ${assetIds.size} asset(s) in it")
      (row, assetIds)
    }

  def undoDelete(row: Model, assetIds: Set[String]): (Set[String], Boolean) =
    txManager.withTransaction {
      lockRemaining(assetIds)
      val (there, isAdded) = broughtBack(row)
      (addMembers(there, assetIds, withKept = true).assetIds, isAdded)
    }

  def undoRemoval(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      lockLive(assetIds)
      txManager.undoingIf(addMembers(broughtBack(row)._1, assetIds).assetIds)(_.isEmpty)
    }

  protected def broughtBack(row: Model): (Model, Boolean) =
    txManager.withTransaction {
      (Iterator(row) ++ renumbered(row))
        .flatMap(named => dao.shareLock(row.persistedId).map(_ -> false).orElse(addedIfFree(named).map(_ -> true)))
        .next()
    }

  protected def addedIfFree(row: Model): Option[Model] =
    txManager.withTransaction {
      // PostgreSQL aborts the whole transaction after a failed insert, unless it is rolled back to a savepoint
      txManager.undoingIf {
        try
          val added = add(row)
          logger.info(s"Added ${dao.tableName} [${added.persistedId}] again, for the Undo of a change to it")
          Some(added)
        catch case _: DuplicateException => None
      }(_.isEmpty)
    }
