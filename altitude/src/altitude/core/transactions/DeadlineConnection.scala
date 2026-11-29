package altitude.core.transactions

import java.sql.Connection
import java.sql.Statement

import scala.concurrent.duration.Deadline

/**
 * Wraps the connection of a write with a deadline (`TransactionManager.withTransactionWithin`) so that every statement created or
 * prepared on it first takes the time the transaction has left. With none left it fails before it is sent
 * ([[TransactionManager.millisLeft]]). On PostgreSQL the time left becomes the transaction's `lock_timeout` and
 * `statement_timeout` (`SET LOCAL`, ending with the transaction), so no lock wait or statement runs past the deadline, however
 * long the waits before it took. A batch is bounded as it starts: each of its statements by the time left then.
 */
private[transactions] object DeadlineConnection:

  // The calls that hand out a statement (`createStatement`, `prepareStatement`, `prepareCall`), and those that run one or a batch
  // (`execute`, `executeQuery`, `executeUpdate`, `executeBatch`, `executeLarge*`)
  private val HANDING_OUT = Set("createStatement", "prepareStatement", "prepareCall")
  private val EXECUTING_PREFIX = "execute"

  def apply(conn: Connection, deadline: Deadline, isPostgres: Boolean): Connection =
    // Run on the wrapped connection, so it is not itself bounded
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
            // The interface the call answers: a Statement, a PreparedStatement or a CallableStatement
            JdbcProxy.of(method.getReturnType.asInstanceOf[Class[Statement]]) {
              (call, callArgs) =>
                if call.getName.startsWith(EXECUTING_PREFIX) then bounding()
                JdbcProxy.forward(statement, call, callArgs)
            }
          case result => result
    }
