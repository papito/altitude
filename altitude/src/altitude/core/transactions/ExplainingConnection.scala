package altitude.core.transactions

import java.sql.Connection
import java.sql.PreparedStatement

import scala.collection.mutable

import altitude.core.transactions.SqlExplainer.Bind

object ExplainingConnection:

  private val EXECUTING = Set("execute", "executeQuery", "executeUpdate", "addBatch")

  def apply(conn: Connection, explainer: SqlExplainer): Connection =
    JdbcProxy.of(classOf[Connection]) {
      (method, args) =>
        (JdbcProxy.forward(conn, method, args), args) match
          case (statement: PreparedStatement, Array(sql: String, _*))
              if method.getName == "prepareStatement" && SqlExplainer.isExplainable(sql) =>
            explainingStatement(conn, statement, sql, explainer)
          case (result, _) => result
    }

  private def explainingStatement(
      conn: Connection,
      statement: PreparedStatement,
      sql: String,
      explainer: SqlExplainer): PreparedStatement =
    val binds = mutable.Map[Int, Bind]()
    var isOffered = false

    JdbcProxy.of(classOf[PreparedStatement]) {
      (method, args) =>
        (method.getName, args) match
          case (name, Array(index: Integer, value, _*)) if name.startsWith("set") =>
            binds(index) = Bind(if name == "setNull" then null else value, JdbcProxy.forward(_, method, args))
          case ("clearParameters", _) => binds.clear()
          case (name, null) if EXECUTING(name) && !isOffered =>
            isOffered = true
            explainer.offer(conn, sql, binds.toMap)
          case _ =>

        JdbcProxy.forward(statement, method, args)
    }
