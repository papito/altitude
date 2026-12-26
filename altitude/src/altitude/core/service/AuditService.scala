package altitude.core.service

import org.slf4j.Logger
import org.slf4j.LoggerFactory

import altitude.core.Altitude
import altitude.core.dao.AuditEventDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.AuditEvent
import altitude.core.models.AuditEventType
import altitude.core.models.User
import altitude.core.transactions.TransactionManager

class AuditService(val app: Altitude):
  final protected val logger: Logger = LoggerFactory.getLogger(getClass)
  private val dao: AuditEventDao = app.DAO.auditEvent
  private val txManager: TransactionManager = app.txManager

  def record(
      event: AuditEventType,
      actor: Option[User],
      target: Option[User] = None,
      detail: ujson.Obj = ujson.Obj(),
      clientIp: Option[String] = None): AuditEvent =
    txManager.withTransaction {
      val stored = dao.add(
        AuditEvent(
          event = event,
          actor = actor.map(AccountSnapshot.of),
          target = target.map(AccountSnapshot.of),
          detail = detail,
          clientIp = clientIp))
      txManager.afterCommit(logger.info(stored.toString))
      stored
    }
