package altitude.core.service

import altitude.core.dao.MembershipDao
import altitude.core.models.BaseModel

/** The memberships of the rows that hold assets, albums and Locations, read the same way for both */
abstract class MembershipService[Model <: BaseModel] extends BaseService[Model]:
  override protected val dao: MembershipDao[Model]

  /** The rows holding any of the assets, each with those of them it holds */
  def getMemberships(assetIds: Set[String]): Map[String, Set[String]] =
    txManager.asReadOnly {
      dao.getMemberships(assetIds)
    }
