package altitude.test

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Statement
import java.util.concurrent.ConcurrentLinkedQueue

import scala.jdk.CollectionConverters.*

import altitude.core.RequestContext

/** A call of a JDBC statement's `method`, with the SQL the statement was prepared with or is given to run */
final case class StatementCall(method: String, sql: String) {

  /** Whether the call runs the statement; a batch is one run */
  def isRun: Boolean = method.startsWith("execute")
}

object StatementCall {

  /**
   * The calls `f` makes of the statements of the transaction it runs in, in order: the test opens the transaction, whose
   * connection is wrapped while `f` runs, and what `f` opens joins it
   */
  def during(f: => Any): Seq[StatementCall] = {
    val calls = new ConcurrentLinkedQueue[StatementCall]()

    def watched(statement: Statement, interface: Class[?], prepared: Option[String]): AnyRef =
      proxy(interface) {
        (method, args) =>
          calls.add(StatementCall(method.getName, prepared.orElse(sqlIn(args)).getOrElse("")))
          forward(statement, method, args)
      }

    val conn = RequestContext.getConn
    val watchedConn = proxy(classOf[Connection]) {
      (method, args) =>
        forward(conn, method, args) match {
          case statement: Statement => watched(statement, method.getReturnType, sqlIn(args))
          case other => other
        }
    }
    RequestContext.conn.withValue(Some(watchedConn.asInstanceOf[Connection]))(f)
    calls.asScala.toSeq
  }

  private def sqlIn(args: Array[AnyRef]): Option[String] =
    Option(args).flatMap(_.headOption).collect { case sql: String => sql }

  private def proxy(interface: Class[?])(handle: (Method, Array[AnyRef]) => AnyRef): AnyRef =
    Proxy.newProxyInstance(
      getClass.getClassLoader,
      Array[Class[?]](interface),
      new InvocationHandler {
        override def invoke(self: AnyRef, method: Method, args: Array[AnyRef]): AnyRef = handle(method, args)
      }
    )

  private def forward(target: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
    try method.invoke(target, Option(args).getOrElse(Array.empty[AnyRef])*)
    catch { case e: InvocationTargetException => throw e.getCause }
}
