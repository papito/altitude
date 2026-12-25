package altitude.core.models

import java.time.Instant

/**
 * Who a request acts as, and all it is authorized by: the account and its grants (Library ID to Permissions) as the database had
 * them when the request came, and when its session ends. An Admin holds every Permission by type, with no grant.
 */
final case class Login(account: User, grants: Map[String, Permissions], expiresAt: Instant):

  def permissionsIn(repositoryId: String): Option[Permissions] =
    if account.accountType == AccountType.Admin then Some(Permissions.all) else grants.get(repositoryId)
