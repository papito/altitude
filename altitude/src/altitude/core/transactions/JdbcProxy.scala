package altitude.core.transactions

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** What the connection wrappers ([[ExplainingConnection]], [[DeadlineConnection]]) build on: a JDBC interface's dynamic proxy */
private[transactions] object JdbcProxy:

  /** An `interface` whose every call goes to `handler`, with the method called and its arguments (null for none) */
  def of[A](interface: Class[A])(handler: (Method, Array[AnyRef]) => AnyRef): A =
    Proxy
      .newProxyInstance(interface.getClassLoader, Array[Class[?]](interface), (_, method, args) => handler(method, args))
      .asInstanceOf[A]

  /** Calls the method on the wrapped object, rethrowing its failure unwrapped */
  def forward(target: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
    try method.invoke(target, args*)
    catch case ex: InvocationTargetException => throw ex.getCause
