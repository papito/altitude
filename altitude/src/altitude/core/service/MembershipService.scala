package altitude.core.service

import altitude.core.dao.MembershipDao
import altitude.core.models.BaseModel

/** The memberships of the rows that hold assets, albums and Locations, read and put back the same way for both */
abstract class MembershipService[Model <: BaseModel] extends BaseService[Model]:
  override protected val dao: MembershipDao[Model]

  /** What the log calls the rows, in the plural */
  protected def rowsName: String

  /** The rows holding any of the assets, each with those of them it holds */
  def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    txManager.asReadOnly {
      dao.getMemberships(assetIds)
    }

  /**
   * Puts assets back in the rows a recycle took them out of, as the Undo of a Curation recycling does: those out of the trash, in
   * each row that still exists (one deleted meanwhile is passed over); how many memberships were new. The caller holds the
   * assets' rows locked, as a restore leaves them, so none is recycled meanwhile.
   */
  def restoreMemberships(members: Map[String, Set[String]]): Int =
    if members.isEmpty then return 0

    txManager.withTransaction {
      val existing = dao.getByIds(members.keySet).map(_.persistedId).toSet
      // The rows in ID order, each written in asset ID order as an add writes it, so two restores of the same rows write in one
      // order
      val restored = members.toList.sortBy(_._1).filter((id, _) => existing.contains(id)).map(dao.addAssets(_, _)).sum
      logger.debug(s"Put assets back in ${existing.size} of ${members.size} $rowsName: $restored memberships")
      restored
    }
