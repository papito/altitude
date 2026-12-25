package altitude.core.service

import altitude.core.DuplicateException
import altitude.core.dao.MembershipDao
import altitude.core.models.BaseModel

/** The memberships of the rows that hold assets, albums and Locations, read and undone the same way for both */
abstract class MembershipService[Model <: BaseModel] extends BaseService[Model]:
  override protected val dao: MembershipDao[Model]

  /** The row under each of the names that it can come back by where its own is taken (`NumberedNames`) */
  protected def renumbered(row: Model): Iterator[Model]

  /** The rows holding any of the assets, each with those of them it holds */
  def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    txManager.asReadOnly {
      dao.getMemberships(assetIds)
    }

  /** Adds the live assets among the IDs, which the caller has share-locked, to the row; those that were new */
  protected def addMembers(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      dao.addAssets(row.persistedId, assetIds)
    }

  /**
   * Undoes a removal of the assets from the row: those that are live, and not in it again already, go back into it; which they
   * are. A row that was deleted since is brought back for them ([[broughtBack]]), but not for none.
   */
  def undoRemoval(row: Model, assetIds: Set[String]): Set[String] =
    txManager.withTransaction {
      // As an add takes them
      app.service.asset.shareLockLive(assetIds)
      txManager.undoingIf(addMembers(broughtBack(row), assetIds))(_.isEmpty)
    }

  /**
   * The row as it is now, held so that no delete takes it before the transaction ends. One that was deleted since is added again
   * as it was: with its ID, by which the Undo of another change finds it, and where its name is taken as "name (2)" and so on.
   */
  protected def broughtBack(row: Model): Model =
    txManager.withTransaction {
      // Read again before each name: what refused the one before can be the row itself, brought back by another Undo meanwhile
      (Iterator(row) ++ renumbered(row))
        .flatMap(named => dao.shareLock(row.persistedId).orElse(addedIfFree(named)))
        .next()
    }

  /** The row, added unless its ID or its name is taken */
  protected def addedIfFree(row: Model): Option[Model] =
    // Under a savepoint, as PostgreSQL runs nothing more in a transaction once an insert has failed in it
    txManager.undoingIf {
      try
        val added = add(row)
        logger.info(s"[${added.persistedId}] was deleted, and is added again by an Undo")
        Some(added)
      catch case _: DuplicateException => None
    }(_.isEmpty)
