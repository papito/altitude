package altitude.core.controller

import java.net.HttpCookie
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Permissions

/** The SQL Debug page, whose route exists only in dev */
@DoNotDiscover class SqlDebugControllerTests extends ControllerTestCore {

  test("Only an Admin can open the SQL Debug page and clear the log") {

    /**
     * Setup:
     *
     * The app as it is in dev, with the SQL explain log off, and a Library with an Admin and a User who holds every Permission.
     *
     * Assertions:
     *
     * The Admin gets the page, which names the config key that turns the log on, and clearing the log answers it too. The User
     * gets a 403 for both.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(DevApp) {
      host =>
        def answers(cookies: Map[String, HttpCookie]): List[requests.Response] = List(
          requests.get(s"$host/sql-debug/r/$repoId", cookies = cookies, check = false),
          requests.post(s"$host/sql-debug/r/$repoId/clear", cookies = cookies, check = false)
        )

        answers(testContext.cookies).foreach {
          answer =>
            answer.statusCode shouldBe 200
            answer.text() should include(Const.Conf.DEV_SQL_EXPLAIN)
        }

        val user = sessionOf(host, testContext.repository, AccountType.User, Permissions.all)
        answers(user).map(_.statusCode) shouldBe List(403, 403)
    }
  }
}
