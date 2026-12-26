package altitude.core.models

final case class RepositoryGrant(accountId: String, repositoryId: String, permissions: Permissions)
  extends BaseModel
  with NoId
  with NoDates
