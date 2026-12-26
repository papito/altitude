package altitude.core.controller

import java.net.HttpCookie
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Const
import altitude.core.models.AccountType
import altitude.core.models.Permissions

/** The SQL Debug page, whose route exists only in dev */
@DoNotDiscover class SqlDebugControllerTests extends ControllerTestCore {

  test("Only an Admin can open the SQL Debug page") {

    /**
     * Setup:
     *
     * The app as it is in dev, with the SQL explain log off, and a Library with an Admin and a User who holds every Permission.
     *
     * Assertions:
     *
     * The Admin gets the page, which names the config key that turns the log on. The User gets a 403.
     */
    val repoId = loginAs(AccountType.Admin, Permissions.all)

    withServer(DevApp) {
      host =>
        def page(cookies: Map[String, HttpCookie]): requests.Response =
          requests.get(s"$host/sql-debug/r/$repoId", cookies = cookies, check = false)

        val answer = page(testContext.cookies)
        answer.statusCode shouldBe 200
        answer.text() should include(Const.Conf.DEV_SQL_EXPLAIN)

        page(sessionOf(host, testContext.repository, AccountType.User, Permissions.all)).statusCode shouldBe 403
    }
  }
}
