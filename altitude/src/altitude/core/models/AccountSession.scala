package altitude.core.models

import java.time.LocalDateTime

final case class AccountSession(tokenHash: String, accountId: String, expiresAt: LocalDateTime)
  extends BaseModel
  with NoId
  with NoDates
