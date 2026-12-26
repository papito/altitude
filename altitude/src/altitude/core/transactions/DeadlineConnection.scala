package altitude.core.transactions

import java.sql.Connection
import java.sql.Statement

import scala.concurrent.duration.Deadline

private[transactions] object DeadlineConnection:

  private val HANDING_OUT = Set("createStatement", "prepareStatement", "prepareCall")
  private val EXECUTING_PREFIX = "execute"

  def apply(conn: Connection, deadline: Deadline, isPostgres: Boolean): Connection =
    def bounding(): Unit =
      val millis = TransactionManager.millisLeft(deadline)
      if isPostgres then
        val statement = conn.createStatement()
        try statement.execute(s"SET LOCAL lock_timeout = $millis; SET LOCAL statement_timeout = $millis")
        finally statement.close()

    JdbcProxy.of(classOf[Connection]) {
      (method, args) =>
        JdbcProxy.forward(conn, method, args) match
          case statement: Statement if HANDING_OUT(method.getName) =>
            JdbcProxy.of(method.getReturnType.asInstanceOf[Class[Statement]]) {
              (call, callArgs) =>
                if call.getName.startsWith(EXECUTING_PREFIX) then bounding()
                JdbcProxy.forward(statement, call, callArgs)
            }
          case result => result
    }
