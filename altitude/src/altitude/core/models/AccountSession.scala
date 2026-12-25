package altitude.core.models

import java.time.LocalDateTime

/** A login in force, until `expiresAt` (UTC). `tokenHash` is all that is kept of the token that the browser holds. */
final case class AccountSession(tokenHash: String, accountId: String, expiresAt: LocalDateTime)
  extends BaseModel
  with NoId
  with NoDates
