package altitude.core.transactions

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

private[transactions] object JdbcProxy:

  def of[A](interface: Class[A])(handler: (Method, Array[AnyRef]) => AnyRef): A =
    Proxy
      .newProxyInstance(interface.getClassLoader, Array[Class[?]](interface), (_, method, args) => handler(method, args))
      .asInstanceOf[A]

  def forward(target: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
    try method.invoke(target, args*)
    catch case ex: InvocationTargetException => throw ex.getCause
