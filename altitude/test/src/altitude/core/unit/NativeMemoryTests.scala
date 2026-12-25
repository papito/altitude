package altitude.core.unit

import altitude.test.LoggedLine
import altitude.test.TestFocus
import ch.qos.logback.classic.Level
import javax.management.Attribute
import javax.management.AttributeList
import javax.management.DynamicMBean
import javax.management.MBeanInfo
import javax.management.MBeanOperationInfo
import javax.management.MBeanServer
import javax.management.MBeanServerFactory
import javax.management.ObjectName
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.util.NativeMemory

@DoNotDiscover class NativeMemoryTests extends AnyFunSuite with TestFocus {

  /** A stand-in for the JVM's diagnostic commands, of which it has the one named */
  private class Commands(command: String, answer: () => String) extends DynamicMBean {
    override def getMBeanInfo: MBeanInfo = {
      val operation = MBeanOperationInfo(command, "", Array.empty, "java.lang.String", MBeanOperationInfo.ACTION)
      MBeanInfo(getClass.getName, "", Array.empty, Array.empty, Array(operation), Array.empty)
    }
    override def invoke(name: String, parameters: Array[Object], signature: Array[String]): Object = answer()
    override def getAttribute(name: String): Object = null
    override def setAttribute(attribute: Attribute): Unit = ()
    override def getAttributes(names: Array[String]): AttributeList = AttributeList()
    override def setAttributes(attributes: AttributeList): AttributeList = AttributeList()
  }

  private def jvmWith(commands: Option[Commands]): MBeanServer = {
    val server = MBeanServerFactory.newMBeanServer()
    commands.foreach(server.registerMBean(_, ObjectName("com.sun.management:type=DiagnosticCommand")))
    server
  }

  test("Native memory is trimmed where the JVM can, and elsewhere nothing happens and nothing is reported") {

    /**
     * Setup:
     *
     * JVMs whose diagnostic commands are stand-ins: one that can trim, one with no diagnostic commands at all, one with others
     * alone, as on macOS and Windows, and one whose command fails.
     *
     * Assertions:
     *
     * The first is asked to trim once. With each of the others the call returns that nothing was trimmed.
     *
     * Edge cases:
     *
     * None of them logs a line above DEBUG, and neither does the JVM that runs the test, whichever system it is on.
     */
    var trimmed = 0
    val trim = "systemTrimNativeHeap"
    val able = jvmWith(Some(Commands(trim, () => { trimmed += 1; "Trim native heap: RSS+Swap: 2554M->1176M (-1378M)" })))
    val unable = List(
      jvmWith(None),
      jvmWith(Some(Commands("vmVersion", () => "21"))),
      jvmWith(Some(Commands(trim, () => throw IllegalStateException("refused"))))
    )

    val lines = LoggedLine.during {
      NativeMemory.trim(able) shouldBe true
      unable.map(NativeMemory.trim(_)) should contain only false
      NativeMemory.trim(): Unit
    }

    trimmed shouldBe 1
    lines.filter(_.level.isGreaterOrEqual(Level.INFO)) shouldBe empty
  }
}
