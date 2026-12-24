package altitude.core.integration

import altitude.test.TestAltitudeApp
import altitude.test.TestContext
import java.time.Instant
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.{ be, empty, have, include, not, should, shouldBe }

import altitude.core.Altitude
import altitude.core.Const as C
import altitude.core.IllegalOperationException
import altitude.core.models.AccountSession
import altitude.core.models.Login
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.models.User
import altitude.core.service.AccountChanges
import altitude.core.service.RepositoryService
import altitude.core.service.UserService
import altitude.core.util.Sha256
import altitude.core.util.Util

@DoNotDiscover class LoginSessionTests(override val testApp: Altitude) extends IntegrationTestCore {

  private val users: UserService = testApp.service.user

  private def addLibrary(): Repository = {
    val library = testApp.service.repository.addRepository(TestContext.nextRepositoryName(), Storage.ThisServer)
    testApp.service.repository.switchContextToRepository(testContext.repository)
    library
  }

  /** The token of the session that a login by the account's username begins */
  private def tokenOf(account: User): String =
    users.loginAndSetUser(account.username, TestContext.USER_PASSWORD).get._2

  private def sessionsOf(account: User): List[Map[String, AnyRef]] =
    testApp.txManager.asReadOnly(query("SELECT * FROM account_session WHERE account_id = ?", account.persistedId))

  /** Stores a session of the account as a login begins one, but with a token and an expiry of the test's own */
  private def insertSession(account: User, token: String, expiresAt: Instant): Unit =
    testApp.txManager.withTransaction {
      testApp.DAO.accountSession.add(
        AccountSession(Sha256.hex(token.getBytes("UTF-8")), account.persistedId, Util.utcClockOf(expiresAt)))
    }: Unit

  test("A session gives its account, its Create Libraries flag, its grants and its expiry") {

    /**
     * Setup:
     *
     * A User with the Create Libraries flag, granted Import in one Library and every Permission in another, and an Admin. Each
     * logs in.
     *
     * Assertions:
     *
     * The User's token gives its account with the flag, a grant per Library with its Permissions, and the expiry that the login
     * answered. Its Permissions in a Library are the grant's, and none where it holds no grant. The Admin's token gives no grant,
     * and every Permission in any Library.
     */
    val user = testContext.persistUser(Some(testContext.makeUser().copy(canCreateLibraries = true)))
    val importOnly = addLibrary()
    val everything = addLibrary()
    testContext.grant(user, importOnly, Permissions.of(Permission.Import))
    testContext.grant(user, everything)

    val (_, token, expiresAt) = users.loginAndSetUser(user.username, TestContext.USER_PASSWORD).get
    val login = users.checkToken(token).get
    (login.account.id, login.account.username, login.account.canCreateLibraries) shouldBe (user.id, user.username, true)
    login.grants shouldBe Map(
      importOnly.persistedId -> Permissions.of(Permission.Import),
      everything.persistedId -> Permissions.all)
    login.expiresAt shouldBe expiresAt
    login.permissionsIn(importOnly.persistedId) shouldBe Some(Permissions.of(Permission.Import))
    login.permissionsIn(testContext.repository.persistedId) shouldBe None

    val adminLogin = users.checkToken(tokenOf(testContext.persistAdmin())).get
    adminLogin.grants shouldBe Map.empty
    adminLogin.permissionsIn(importOnly.persistedId) shouldBe Some(Permissions.all)
  }

  test("The database keeps the hash of a session's token and never the token") {

    /**
     * Setup:
     *
     * A User logged in twice.
     *
     * Assertions:
     *
     * The two tokens differ, and each holds 32 bytes. The User's two sessions are stored by the SHA-256 of their tokens, and no
     * column of them holds a token.
     */
    val user = testContext.persistUser()
    val tokens = List(tokenOf(user), tokenOf(user))

    tokens.distinct should have size 2
    for (token <- tokens) (java.util.Base64.getUrlDecoder.decode(token) should have).length(32)
    val stored = sessionsOf(user)
    stored.map(_("token_hash")).toSet shouldBe tokens.map(token => Sha256.hex(token.getBytes("UTF-8"))).toSet
    for (value <- stored.flatMap(_.values); token <- tokens) (value.toString should not).include(token)
  }

  test("A session outlives a restart of the server") {

    /**
     * Setup:
     *
     * A logged-in User, then a second instance started against the same database.
     *
     * Assertions:
     *
     * The token gives the User's login on the second instance. Once the second instance ends the session, the token is refused on
     * the first.
     */
    val user = testContext.persistUser()
    val token = tokenOf(user)

    val other = TestAltitudeApp.build(testApp.dataSourceType)
    try {
      other.service.user.checkToken(token).map(_.account.id) shouldBe Some(user.id)
      other.service.user.logout(token)
    } finally TestAltitudeApp.shutDown(other)

    users.checkToken(token) shouldBe None
  }

  test("A change to an account or its grants holds from its sessions' next request on") {

    /**
     * Setup:
     *
     * A logged-in User granted Import in a Library. By hand-written SQL its grant is raised to every Permission, then deleted,
     * and its Create Libraries flag is switched on.
     *
     * Assertions:
     *
     * After each write, the same token gives the User's login as the database has it, with the expiry it had.
     */
    val user = testContext.persistUser()
    val library = addLibrary()
    testContext.grant(user, library, Permissions.of(Permission.Import))
    val token = tokenOf(user)
    val expiresAt = users.checkToken(token).get.expiresAt

    def after(sql: String, values: Any*): Login = {
      testApp.txManager.withTransaction(update(sql, values*))
      users.checkToken(token).get
    }

    after("UPDATE repository_grant SET permissions = ? WHERE account_id = ?", Permissions.all.mask, user.persistedId)
      .permissionsIn(library.persistedId) shouldBe Some(Permissions.all)
    after("DELETE FROM repository_grant WHERE account_id = ?", user.persistedId)
      .permissionsIn(library.persistedId) shouldBe None
    val login = after("UPDATE account SET can_create_libraries = ? WHERE id = ?", true, user.persistedId)
    (login.account.canCreateLibraries, login.expiresAt) shouldBe (true, expiresAt)
  }

  test("The sessions of a deactivated or deleted account are refused") {

    /**
     * Setup:
     *
     * Two logged-in Users: the first is deactivated, the second deleted, each by hand-written SQL.
     *
     * Assertions:
     *
     * Both tokens are refused, and the delete took the second User's session with it.
     */
    val deactivated = testContext.persistUser()
    val deleted = testContext.persistUser()
    val deactivatedToken = tokenOf(deactivated)
    val deletedToken = tokenOf(deleted)

    testApp.txManager.withTransaction {
      update("UPDATE account SET is_active = ? WHERE id = ?", false, deactivated.persistedId)
      update("DELETE FROM account WHERE id = ?", deleted.persistedId)
    }

    users.checkToken(deactivatedToken) shouldBe None
    users.checkToken(deletedToken) shouldBe None
    sessionsOf(deleted) shouldBe empty
  }

  test("A logout ends its own session alone and tells of the change to its account") {

    /**
     * Setup:
     *
     * A User logged in twice, who logs out of the first session, twice over.
     *
     * Assertions:
     *
     * The first token is refused, and the second still gives the User's login. The first logout tells once that the account
     * changed, on which its open sockets close and check the login again.
     *
     * Edge cases:
     *
     * The second logout, whose token no session has, tells of nothing.
     */
    val user = testContext.persistUser()
    val first = tokenOf(user)
    val second = tokenOf(user)

    accountChangesDuring(users.logout(first)) shouldBe List(user.persistedId -> AccountChanges.Change.Changed)
    users.checkToken(first) shouldBe None
    users.checkToken(second).map(_.account.id) shouldBe Some(user.id)

    accountChangesDuring(users.logout(first)) shouldBe empty
  }

  test("An expired session is refused, and its account's next login deletes it") {

    /**
     * Setup:
     *
     * A User with a session that expired a second ago and one with a minute left, and another User with an expired one. The first
     * User logs in.
     *
     * Assertions:
     *
     * The expired token is refused, and the other is not. The login deletes the first User's expired session, and leaves the one
     * with a minute left beside the new one.
     *
     * Edge cases:
     *
     * The other User's expired session stays until its own next login.
     */
    val user = testContext.persistUser()
    val other = testContext.persistUser()
    val (expired, valid, others) = (Util.randomStr(20), Util.randomStr(20), Util.randomStr(20))
    insertSession(user, expired, Instant.now.minusSeconds(1))
    insertSession(user, valid, Instant.now.plusSeconds(60))
    insertSession(other, others, Instant.now.minusSeconds(1))

    users.checkToken(expired) shouldBe None
    users.checkToken(valid).map(_.account.id) shouldBe Some(user.id)

    val begun = tokenOf(user)
    sessionsOf(user).map(_("token_hash")).toSet shouldBe
      Set(valid, begun).map(token => Sha256.hex(token.getBytes("UTF-8")))
    sessionsOf(other) should have size 1
  }

  test("A login that a password change waits for does not outlive the change") {

    /**
     * Setup:
     *
     * A User and an Admin. The User's login holds its transaction open until the Admin's change of the User's password waits for
     * it.
     *
     * Assertions:
     *
     * The login succeeds, and the password change then ends its session. On PostgreSQL the account's row lock decides it: without
     * it, the change would not see the session, which would go on under the old password.
     */
    val user = testContext.persistUser()
    val admin = testContext.persistAdmin()
    var token: Option[String] = None

    contend(
      first = { token = Some(tokenOf(user)) },
      second = users.setPassword(admin.persistedId, user.persistedId, "password 2"): Unit
    )

    users.checkToken(token.get) shouldBe None
    sessionsOf(user) shouldBe empty
  }

  test("A token that no session has is refused") {

    /**
     * Setup:
     *
     * A logged-in User's token.
     *
     * Assertions:
     *
     * The token with one character changed, the hash that the database keeps of it, and an empty token are refused.
     */
    val token = tokenOf(testContext.persistUser())
    val changed = token.updated(0, if (token.head == 'A') 'B' else 'A')

    for (refused <- List(changed, Sha256.hex(token.getBytes("UTF-8")), "")) users.checkToken(refused) shouldBe None
  }

  test("The grant limit blocks new grants with an error and allows updates to existing grants") {

    /**
     * Setup:
     *
     * A User granted Import in as many Libraries as the bound allows, and one Library more.
     *
     * Assertions:
     *
     * A grant in the extra Library fails with `IllegalOperationException`, naming the bound, and writes nothing. A grant set
     * again in a Library the User holds one in replaces its Permissions.
     */
    val user = testContext.persistUser()
    val libraries = List.fill(RepositoryService.MAX_GRANTS_PER_ACCOUNT)(addLibrary())
    for (library <- libraries) testContext.grant(user, library, Permissions.of(Permission.Import))
    val extra = addLibrary()

    val refused = intercept[IllegalOperationException](testContext.grant(user, extra))
    refused.getMessage shouldBe C.Msg.Err.TOO_MANY_GRANTS.format(RepositoryService.MAX_GRANTS_PER_ACCOUNT)
    testContext.grantOf(user, extra.persistedId) shouldBe None

    testContext.grant(user, libraries.head)
    testContext.grantOf(user, libraries.head.persistedId) shouldBe Some(Permissions.all)
  }

  test("Concurrent grants cannot exceed the account's grant limit") {

    /**
     * Setup:
     *
     * A User granted access to one Library fewer than the bound allows, and two more Libraries, granted from two transactions at
     * once: the first holds its transaction open until the second waits for it.
     *
     * Assertions:
     *
     * The second grant fails with `IllegalOperationException` once the first commits, and the User holds as many grants as the
     * bound allows. On PostgreSQL the account's row lock decides it: without it, both transactions count one grant fewer than the
     * bound.
     */
    val user = testContext.persistUser()
    for (_ <- 1 until RepositoryService.MAX_GRANTS_PER_ACCOUNT) testContext.grant(user, addLibrary())
    val first = addLibrary()
    val second = addLibrary()

    intercept[IllegalOperationException] {
      contend(first = testContext.grant(user, first), second = testContext.grant(user, second))
    }

    testApp.txManager.asReadOnly {
      query("SELECT repository_id FROM repository_grant WHERE account_id = ?", user.persistedId).size
    } shouldBe RepositoryService.MAX_GRANTS_PER_ACCOUNT
  }
}
