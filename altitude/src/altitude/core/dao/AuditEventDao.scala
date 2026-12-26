package altitude.core.dao

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AuditEvent

trait AuditEventDao extends BaseDao[AuditEvent]
