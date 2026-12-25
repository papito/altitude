package altitude.core.service

import altitude.core.DuplicateException
import altitude.core.dao.MembershipDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.BaseModel

/** The rows that hold assets, albums and Locations: what is read, written and undone the same way for both */
abstract class MembershipService[Model <: BaseModel] extends BaseService[Model]:
  override protected val dao: MembershipDao[Model]

  /** The row under each of the names that it can come back by where its own is taken (`NumberedNames`) */
  protected def renumbered(row: Model): Iterator[Model]

  /** The rows holding any of the assets, each with those of them it holds */
  def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    txManager.asReadOnly {
      dao.getMemberships(assetIds)
    }

  /** Adds the live assets among the IDs, with those that their Stacks hide, to the row, and answers those that were new */
  protected def added(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      // A recycle of one of them meanwhile either waits for this add and then drops the member, or is waited for, and the asset
      // is then left out
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val added = addMembers(row, taken)
      logger.debug(s"Added ${added.size} of ${taken.size} asset(s) to ${dao.tableName} [${row.persistedId}]")
      added
    }

  /**
   * Adds the live assets among the IDs to the row, and answers those that were new. `withKept` also keeps a membership aside for
   * those that can still come back (`MembershipDao.keepAssets`). The caller share-locks the assets first.
   */
  protected def addMembers(row: Model, assetIds: Set[String], withKept: Boolean = false): Set[String] =
    txManager.withTransaction {
      val added = dao.addAssets(row.persistedId, assetIds)
      if withKept then added ++ dao.keepAssets(row.persistedId, assetIds) else added
    }

  /** Takes the assets of the IDs, with those that their Stacks hide, out of the row, and answers those that were in it */
  protected def removed(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      // A recycle of one of them deletes the same memberships, which it may reach in another order than this: it waits for this
      // removal at the assets, or is waited for there, so neither holds a membership the other wants
      val taken = app.service.asset.withStacks(assetIds)
      app.service.asset.shareLockLive(taken)
      val removed = dao.removeAssets(row.persistedId, taken)
      logger.debug(s"Removed ${removed.size} asset(s) from ${dao.tableName} [${row.persistedId}]")
      removed
    }

  override def deleteById(id: String): Int =
    throw NotImplementedError("Use the alternate delete() method, which answers the change")

  /**
   * Deletes the row, and leaves the assets as they are. Answers it as it was, with all that it held: also the assets in the Trash
   * and the Recoverable assets that would have come back to it.
   */
  protected def deleted(id: String): (Model, Set[String]) =
    txManager.withTransaction {
      // Held before its memberships are read, so no asset joins it or is kept aside for it meanwhile
      val row = dao.lockById(id).getOrElse(throw BaseDao.notFound(dao.tableName, id))
      val assetIds = dao.removeAllAssets(id)
      dao.deleteById(id): Unit
      logger.info(s"Deleted ${dao.tableName} [$id], with ${assetIds.size} asset(s) in it")
      (row, assetIds)
    }

  /**
   * Undoes an add: takes out the assets that it put into the row and that are still there. A row that the add made (`isNew`) is
   * deleted too, unless it was renamed since, holds an asset, or would get one back from the Trash. Answers which assets it took
   * out, and whether it deleted the row.
   */
  def undoAdd(row: Model, assetIds: Set[String], isNew: Boolean = false): (Set[String], Boolean) =
    txManager.withTransaction {
      val id = row.persistedId
      app.service.asset.shareLockLive(assetIds)
      // The row before its memberships, the order that a delete of it locks them in
      val isAsAdded = isNew && dao.lockById(id).contains(row)
      val removed = dao.removeAssets(id, assetIds)

      val isDeleted = isAsAdded && dao.isEmpty(id)
      if isDeleted then
        dao.deleteById(id): Unit
        logger.info(s"Deleted ${dao.tableName} [$id]: the add that made it was undone")
      (removed, isDeleted)
    }

  /**
   * Undoes a delete of the row: brings it back ([[broughtBack]]) with the assets that it held. One in the Trash, or a Recoverable
   * asset, joins it once the asset itself comes back, and counts as back already. Answers which assets are back, and whether the
   * row had to be added again.
   */
  def undoDelete(row: Model, assetIds: Set[String]): (Set[String], Boolean) =
    txManager.withTransaction {
      app.service.asset.shareLockRemaining(assetIds)
      val (there, isAdded) = broughtBack(row)
      (addMembers(there, assetIds, withKept = true), isAdded)
    }

  /**
   * Undoes a removal of the assets from the row: puts back those that are live and not in it again already, and answers which. A
   * row deleted since is brought back ([[broughtBack]]) only if an asset goes back into it.
   */
  def undoRemoval(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      app.service.asset.shareLockLive(assetIds)
      txManager.undoingIf(addMembers(broughtBack(row)._1, assetIds))(_.isEmpty)
    }

  /**
   * The row as it is now, held so that no delete takes it before the transaction ends. One deleted since is added again with its
   * ID, by which the Undo of another change finds it, and as "name (2)" and so on where its name is taken. Also answers whether
   * it was added.
   */
  protected def broughtBack(row: Model): (Model, Boolean) =
    txManager.withTransaction {
      // Read again before each name: the last one may have been refused because another Undo has brought the row back meanwhile
      (Iterator(row) ++ renumbered(row))
        .flatMap(named => dao.shareLock(row.persistedId).map(_ -> false).orElse(addedIfFree(named).map(_ -> true)))
        .next()
    }

  /** The row, added unless its ID or its name is taken */
  protected def addedIfFree(row: Model): Option[Model] =
    // Under a savepoint: on PostgreSQL a failed insert otherwise aborts the whole transaction
    txManager.undoingIf {
      try
        val added = add(row)
        logger.info(s"Added ${dao.tableName} [${added.persistedId}] again, for the Undo of a change to it")
        Some(added)
      catch case _: DuplicateException => None
    }(_.isEmpty)
