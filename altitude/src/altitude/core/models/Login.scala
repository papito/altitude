package altitude.core.models

import java.time.Instant

final case class Login(account: User, grants: Map[String, Permissions], expiresAt: Instant):

  def permissionsIn(repositoryId: String): Option[Permissions] =
    if account.accountType == AccountType.Admin then Some(Permissions.all) else grants.get(repositoryId)
