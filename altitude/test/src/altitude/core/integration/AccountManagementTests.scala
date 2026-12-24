package altitude.core.integration

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.Const as C
import altitude.core.FieldConst
import altitude.core.ForbiddenException
import altitude.core.IllegalOperationException
import altitude.core.ValidationException
import altitude.core.dao.jdbc.AssetDao
import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AuditEventType
import altitude.core.models.Permission
import altitude.core.models.Permissions
import altitude.core.models.Repository
import altitude.core.models.Storage
import altitude.core.models.User
import altitude.core.service.RepositoryService
import altitude.core.service.UserService.TokenCheck
import altitude.core.util.JsonCodec
import altitude.core.util.Util

/**
 * Account management, `UserService`'s writes behind the Users page: the ceiling of a non-Admin creator, the guards on Admins, and
 * the statements that reach an account's assets in every Library at once
 */
@DoNotDiscover class AccountManagementTests(override val testApp: Altitude) extends IntegrationTestCore with SearchPlans {

  private val users = testApp.service.user

  private def addLibrary(): Repository =
    testApp.service.repository.addRepository(name = TestContext.nextRepositoryName(), storage = Storage.ThisServer)

  /** A User or Guest to create, with random names */
  private def model(accountType: AccountType = AccountType.User): User = testContext.makeUser().copy(accountType = accountType)

  private def grantsOf(account: User): Map[String, Permissions] =
    testApp.txManager.asReadOnly {
      testApp.DAO.repositoryGrant.getByAccount(account.persistedId).map(grant => grant.repositoryId -> grant.permissions).toMap
    }

  /** The audit events naming the account as their target, oldest first */
  private def eventsOn(account: User): List[String] =
    testApp.txManager.asReadOnly {
      query("SELECT event, target, created_at FROM audit_event ORDER BY created_at")
        .filter(row => Option(row("target")).exists(_.toString.contains(account.persistedId)))
        .map(_("event").toString)
    }

  /** The details of the audit events of `event` naming the account as their target */
  private def detailsOn(account: User, event: AuditEventType): List[ujson.Value] =
    testApp.txManager.asReadOnly {
      query("SELECT target, detail FROM audit_event WHERE event = ?", event.dbValue)
        .filter(row => Option(row("target")).exists(_.toString.contains(account.persistedId)))
        .map(row => ujson.read(row("detail").toString))
    }

  private def version(account: User): Long = testApp.service.accountVersions.current(account.persistedId)

  /** The account state that an Admin's edit form opens with and sends back on save */
  private def stateOf(account: User): String = users.openForEdit(account.persistedId).state

  /** An asset `owner` imported into `library`, the context switched back to the test's first Library */
  private def assetIn(library: Repository, owner: User): Asset = {
    switchContextRepo(library)
    val asset = testContext.insertAsset(testContext.makeAsset(repository = Some(library), user = Some(owner)))
    switchContextRepo(testContext.repository)
    asset
  }

  /** The stored owner and importer record of each asset, by SQL that reaches every Library */
  private def ownership(assets: Asset*): Map[String, (String, AccountSnapshot)] =
    testApp.txManager.asReadOnly {
      assets.map {
        asset =>
          val row = query("SELECT owner_user_id, original_owner FROM asset WHERE id = ?", asset.persistedId).head
          asset.persistedId -> (row("owner_user_id").toString, JsonCodec.read[AccountSnapshot](row("original_owner").toString))
      }.toMap
    }

  private def accountRow(account: User): Option[User] =
    testApp.txManager.withTransaction(testApp.DAO.user.lockWithPasswordHash(account.persistedId)).map(_._1)

  private def logsIn(account: User, password: String): Boolean = users.loginAndSetUser(account.username, password).isDefined

  test("Admin creation records the account's grants, active status, creator and audit event") {

    /**
     * Setup:
     *
     * An Admin and two Libraries; the Admin creates a User with Import and Organize in the first, only access in the second, the
     * Create Libraries flag and a new-Library grant of Import.
     *
     * Assertions:
     *
     * The account is stored active, created by the Admin, with its flag, new-Library grant and exactly the two grants. It logs in
     * with its password, and its creation is recorded.
     */
    val admin = testContext.persistAdmin()
    val (first, second) = (addLibrary(), addLibrary())
    val grants =
      Map(first.persistedId -> Permissions.of(Permission.Import, Permission.Organize), second.persistedId -> Permissions.none)

    val created = users.create(
      admin.persistedId,
      model()
        .copy(canCreateLibraries = true, grantsNewLibraries = true, newLibraryPermissions = Permissions.of(Permission.Import)),
      "new password 1",
      grants
    )

    val stored = users.getById(created.persistedId)
    stored.isActive shouldBe true
    stored.createdByAccountId shouldBe Some(admin.persistedId)
    stored.canCreateLibraries shouldBe true
    stored.grantsNewLibraries shouldBe true
    stored.newLibraryPermissions shouldBe Permissions.of(Permission.Import)
    grantsOf(created) shouldBe grants
    logsIn(created, "new password 1") shouldBe true
    eventsOn(created) should contain(AuditEventType.AccountCreated.dbValue)
  }

  test("Invalid input produces field errors and leaves no account") {

    /**
     * Setup:
     *
     * An Admin and a Library; an account with an invalid username, name, email address and password, a User with no Library, and
     * Users with the maximum number of Libraries and with one more.
     *
     * Assertions:
     *
     * The first is refused with an error on each of the four fields; the User with no Library, and the one over the maximum, on
     * its grants. None is stored.
     *
     * Edge cases:
     *
     * An Admin needs no Library, and a User given exactly the maximum number of Libraries is created with all of them.
     */
    val admin = testContext.persistAdmin()
    val library = addLibrary()
    val bad = model().copy(username = "a b", name = "x", email = "nope")

    val ex =
      intercept[ValidationException](users.create(admin.persistedId, bad, "short", Map(library.persistedId -> Permissions.none)))
    ex.errors.keySet shouldBe Set(FieldConst.User.USERNAME, FieldConst.User.NAME, FieldConst.User.EMAIL, FieldConst.User.PASSWORD)

    val noLibrary = model()
    intercept[ValidationException](users.create(admin.persistedId, noLibrary, "password 1", Map.empty))
      .errors(FieldConst.User.GRANTS) shouldBe C.Msg.Err.LIBRARY_REQUIRED

    val tooMany = (0 to RepositoryService.MAX_GRANTS_PER_ACCOUNT).map(_ => BaseDao.genId -> Permissions.none).toMap
    intercept[ValidationException](users.create(admin.persistedId, model(), "password 1", tooMany))
      .errors(FieldConst.User.GRANTS) shouldBe C.Msg.Err.TOO_MANY_GRANTS.format(RepositoryService.MAX_GRANTS_PER_ACCOUNT)

    testApp.txManager.asReadOnly {
      query("SELECT id FROM account WHERE username = ? OR username = ?", bad.username, noLibrary.username)
    } shouldBe empty

    users.create(admin.persistedId, model(AccountType.Admin), "password 1", Map.empty).accountType shouldBe AccountType.Admin

    val atBound = List.fill(RepositoryService.MAX_GRANTS_PER_ACCOUNT)(addLibrary().persistedId -> Permissions.none).toMap
    grantsOf(users.create(admin.persistedId, model(), "password 1", atBound)) shouldBe atBound
  }

  test("A duplicate email address or username produces a field error on create and update") {

    /**
     * Setup:
     *
     * An Admin, a Library and a User; accounts created with its email address and its username in different capitalization, and a
     * second User updated to its username.
     *
     * Assertions:
     *
     * Each is refused on its field as taken, and the second User keeps its username.
     */
    val admin = testContext.persistAdmin()
    val grants = Map(addLibrary().persistedId -> Permissions.none)
    val user = users.create(admin.persistedId, model(), "password 1", grants)

    intercept[ValidationException] {
      users.create(admin.persistedId, model().copy(email = user.email.toUpperCase), "password 1", grants)
    }.errors(FieldConst.User.EMAIL) shouldBe C.Msg.Err.EMAIL_TAKEN
    intercept[ValidationException] {
      users.create(admin.persistedId, model().copy(username = user.username.toUpperCase), "password 1", grants)
    }.errors(FieldConst.User.USERNAME) shouldBe C.Msg.Err.USERNAME_TAKEN

    val other = users.create(admin.persistedId, model(), "password 1", grants)
    intercept[ValidationException] {
      users.update(admin.persistedId, other.copy(username = user.username), grants, stateOf(other))
    }.errors(FieldConst.User.USERNAME) shouldBe C.Msg.Err.USERNAME_TAKEN
    users.getById(other.persistedId).username shouldBe other.username
  }

  test("A duplicate email containing a username key still produces an email error") {

    /**
     * Setup:
     *
     * An Admin, a Library and a User whose email address holds the text of the username's key column and index (`username_key`,
     * `account_02`).
     *
     * Assertions:
     *
     * A create under that email address is refused as a taken email address, not a taken username.
     *
     * Edge cases:
     *
     * PostgreSQL's message quotes the email address it refuses, so the field comes from the violated index's name, never from the
     * message's text.
     */
    val admin = testContext.persistAdmin()
    val grants = Map(addLibrary().persistedId -> Permissions.none)
    val email = s"username_key.account_02.${Util.randomStr()}@example.com"
    users.create(admin.persistedId, model().copy(email = email), "password 1", grants)

    val refused = intercept[ValidationException] {
      users.create(admin.persistedId, model().copy(email = email), "password 1", grants)
    }
    refused.errors shouldBe Map(FieldConst.User.EMAIL -> C.Msg.Err.EMAIL_TAKEN)
  }

  test("A creator without Admin access can grant only the Libraries and Permissions they may pass on") {

    /**
     * Setup:
     *
     * A User holding Import, Curate own and Create Users in one Library, only Create Guests in a second, and nothing in a third.
     *
     * Assertions:
     *
     * It creates a User with Import in the first Library and a Guest in the second, as their creator. Anything above its ceiling
     * fails with a `ForbiddenException` and writes no account: a Permission it does not hold, a type it may not create in that
     * Library, a Library it holds nothing in or that does not exist, an Admin, or either Admin-only flag.
     */
    val creator = testContext.persistUser()
    val (first, second, third) = (addLibrary(), addLibrary(), addLibrary())
    testContext.grant(creator, first, Permissions.of(Permission.Import, Permission.CurateOwn, Permission.CreateUsers))
    testContext.grant(creator, second, Permissions.of(Permission.CreateGuests))

    val user =
      users.create(creator.persistedId, model(), "password 1", Map(first.persistedId -> Permissions.of(Permission.Import)))
    val guest =
      users.create(creator.persistedId, model(AccountType.Guest), "password 1", Map(second.persistedId -> Permissions.none))
    users.getById(user.persistedId).createdByAccountId shouldBe Some(creator.persistedId)
    users.getById(guest.persistedId).createdByAccountId shouldBe Some(creator.persistedId)

    val refused = List(
      model() -> Map(first.persistedId -> Permissions.of(Permission.Organize)),
      model() -> Map(second.persistedId -> Permissions.none),
      model(AccountType.Guest) -> Map(first.persistedId -> Permissions.none),
      model() -> Map(third.persistedId -> Permissions.none),
      model() -> Map(BaseDao.genId -> Permissions.none),
      model(AccountType.Admin) -> Map.empty[String, Permissions],
      model().copy(canCreateLibraries = true) -> Map(first.persistedId -> Permissions.none),
      model().copy(grantsNewLibraries = true) -> Map(first.persistedId -> Permissions.none)
    )
    for ((account, grants) <- refused) withClue(s"[${account.accountType}] $grants: ") {
      a[ForbiddenException] should be thrownBy users.create(creator.persistedId, account, "password 1", grants)
      testApp.txManager.asReadOnly(query("SELECT id FROM account WHERE username = ?", account.username)) shouldBe empty
    }
  }

  test("Admin accounts keep no grants or flags, and Guest accounts keep no Permissions") {

    /**
     * Setup:
     *
     * An Admin and a Library; an Admin and a Guest created each with Import in the Library, the Create Libraries flag and a
     * new-Library grant of Import.
     *
     * Assertions:
     *
     * The new Admin holds no grant, flag or new-Library grant. The Guest holds access with no Permission, no flag, and a
     * new-Library grant of access alone.
     */
    val admin = testContext.persistAdmin()
    val library = addLibrary()
    val flags = (account: User) =>
      account.copy(
        canCreateLibraries = true,
        grantsNewLibraries = true,
        newLibraryPermissions = Permissions.of(Permission.Import))
    val grants = Map(library.persistedId -> Permissions.of(Permission.Import))

    val newAdmin =
      users.getById(users.create(admin.persistedId, flags(model(AccountType.Admin)), "password 1", grants).persistedId)
    grantsOf(newAdmin) shouldBe empty
    (newAdmin.canCreateLibraries, newAdmin.grantsNewLibraries, newAdmin.newLibraryPermissions) shouldBe (
      false,
      false,
      Permissions.none)

    val guest = users.getById(users.create(admin.persistedId, flags(model(AccountType.Guest)), "password 1", grants).persistedId)
    grantsOf(guest) shouldBe Map(library.persistedId -> Permissions.none)
    (guest.canCreateLibraries, guest.grantsNewLibraries, guest.newLibraryPermissions) shouldBe (false, true, Permissions.none)
  }

  test("An Admin's update rewrites only that account's importer records across Libraries") {

    /**
     * Setup:
     *
     * An Admin, two Libraries, and two Users holding every Permission in both. The first User imported an asset into each Library
     * and a third that the second User owns now; the second User imported one of its own. The Admin changes the first User's
     * names, email address and grants.
     *
     * Assertions:
     *
     * The importer record of the first User's three assets, whoever owns them, names the account as it is now, and the owners
     * stay. The second User's asset keeps its record. The account's changes are stored, its version is bumped, and the edit and
     * the Permissions change are recorded.
     */
    val admin = testContext.persistAdmin()
    val (first, second) = (addLibrary(), addLibrary())
    val all = Map(first.persistedId -> Permissions.all, second.persistedId -> Permissions.all)
    val user = users.create(admin.persistedId, model(), "password 1", all)
    val other = users.create(admin.persistedId, model(), "password 1", all)
    val mine = List(assetIn(first, user), assetIn(second, user))
    val handedOver = assetIn(second, user)
    testApp.txManager.withTransaction(
      update("UPDATE asset SET owner_user_id = ? WHERE id = ?", other.persistedId, handedOver.persistedId))
    val others = assetIn(first, other)
    val before = version(user)

    val changed = user.copy(
      name = "Renamed Person",
      username = s"renamed.${Util.randomStr(6)}",
      email = s"r.${Util.randomStr(6)}@example.com")
    users.update(admin.persistedId, changed, Map(first.persistedId -> Permissions.of(Permission.Import)), stateOf(user))

    val owners = ownership(mine :+ handedOver :+ others*)
    for (asset <- mine) owners(asset.persistedId) shouldBe (user.persistedId, AccountSnapshot.of(changed))
    owners(handedOver.persistedId) shouldBe (other.persistedId, AccountSnapshot.of(changed))
    owners(others.persistedId) shouldBe (other.persistedId, AccountSnapshot.of(other))

    val stored = users.getById(user.persistedId)
    (stored.name, stored.username, stored.email) shouldBe (changed.name, changed.username, changed.email)
    grantsOf(user) shouldBe Map(first.persistedId -> Permissions.of(Permission.Import))
    version(user) should be > before
    (eventsOn(user) should contain).allOf(AuditEventType.AccountEdited.dbValue, AuditEventType.PermissionsChanged.dbValue)
  }

  test("Switching to Guest keeps Library access, Admin removes grants, and User receives the supplied grants") {

    /**
     * Setup:
     *
     * An Admin, two Libraries, and a User holding Import in the first and Organize in the second. The Admin makes it a Guest with
     * its grants as they are, then an Admin, then a User with Import in the second Library.
     *
     * Assertions:
     *
     * As a Guest it keeps both Libraries with no Permission; as an Admin it holds no grant; as a User it holds the one grant
     * given. Each change of type is recorded.
     */
    val admin = testContext.persistAdmin()
    val (first, second) = (addLibrary(), addLibrary())
    val held =
      Map(first.persistedId -> Permissions.of(Permission.Import), second.persistedId -> Permissions.of(Permission.Organize))
    val user = users.create(admin.persistedId, model(), "password 1", held)

    users.update(admin.persistedId, user.copy(accountType = AccountType.Guest), held, stateOf(user))
    grantsOf(user) shouldBe Map(first.persistedId -> Permissions.none, second.persistedId -> Permissions.none)

    users.update(admin.persistedId, user.copy(accountType = AccountType.Admin), held, stateOf(user))
    grantsOf(user) shouldBe empty
    users.getById(user.persistedId).accountType shouldBe AccountType.Admin

    users.update(
      admin.persistedId,
      user.copy(accountType = AccountType.User),
      Map(second.persistedId -> Permissions.of(Permission.Import)),
      stateOf(user))
    grantsOf(user) shouldBe Map(second.persistedId -> Permissions.of(Permission.Import))
    eventsOn(user).count(_ == AuditEventType.AccountTypeChanged.dbValue) shouldBe 3
  }

  test("Only an Admin can change an account, and an Admin cannot demote their own account") {

    /**
     * Setup:
     *
     * Two Admins, a Library, and a User holding every Permission in it; the User tries to update, deactivate, delete and set the
     * password of the second Admin; the first Admin tries to make itself a User.
     *
     * Assertions:
     *
     * Each of the User's attempts fails with a `ForbiddenException` and changes nothing. The Admin's own demotion is refused on
     * the account type, and it stays an Admin.
     */
    val admin = testContext.persistAdmin()
    val otherAdmin = testContext.persistAdmin()
    val library = addLibrary()
    val user = users.create(admin.persistedId, model(), "password 1", Map(library.persistedId -> Permissions.all))

    a[ForbiddenException] should be thrownBy users.update(
      user.persistedId,
      otherAdmin.copy(name = "Taken Over"),
      Map.empty,
      stateOf(otherAdmin))
    a[ForbiddenException] should be thrownBy users.deactivate(user.persistedId, otherAdmin.persistedId)
    a[ForbiddenException] should be thrownBy users.delete(user.persistedId, otherAdmin.persistedId)
    a[ForbiddenException] should be thrownBy users.setPassword(user.persistedId, otherAdmin.persistedId, "taken over")
    accountRow(otherAdmin).map(account => (account.name, account.isActive)) shouldBe Some((otherAdmin.name, true))
    logsIn(otherAdmin, TestContext.USER_PASSWORD) shouldBe true

    intercept[ValidationException] {
      users.update(
        admin.persistedId,
        admin.copy(accountType = AccountType.User),
        Map(library.persistedId -> Permissions.all),
        stateOf(admin))
    }.errors(FieldConst.User.ACCOUNT_TYPE) shouldBe C.Msg.Err.OWN_ACCOUNT
    users.getById(admin.persistedId).accountType shouldBe AccountType.Admin
  }

  test("A deactivated account cannot log in until reactivated, and an Admin cannot deactivate or delete their own account") {

    /**
     * Setup:
     *
     * An Admin and a logged-in User with access to a Library; the Admin deactivates the User, then reactivates it, then tries to
     * deactivate and to delete its own account.
     *
     * Assertions:
     *
     * Once deactivated, the User cannot log in and has no claims, and its version is bumped. Once reactivated, it logs in again.
     * Both changes are recorded. The Admin's own deactivation and deletion each fail with an `IllegalOperationException`, and it
     * stays active.
     *
     * Edge cases:
     *
     * The User's token from before the deactivation stays refused after the reactivation, since a deactivation revokes the
     * account's tokens.
     */
    val admin = testContext.persistAdmin()
    val user = users.create(admin.persistedId, model(), "password 1", Map(addLibrary().persistedId -> Permissions.none))
    val token = users.loginAndSetUser(user.username, "password 1").get._2
    val before = version(user)

    users.deactivate(admin.persistedId, user.persistedId)
    logsIn(user, "password 1") shouldBe false
    users.claimsOf(user.persistedId) shouldBe None
    version(user) should be > before

    users.reactivate(admin.persistedId, user.persistedId)
    users.checkToken(token, renewable = true) shouldBe TokenCheck.Refused(clearsCookie = false)
    logsIn(user, "password 1") shouldBe true
    (eventsOn(user) should contain).allOf(AuditEventType.AccountDeactivated.dbValue, AuditEventType.AccountReactivated.dbValue)

    intercept[IllegalOperationException](
      users.deactivate(admin.persistedId, admin.persistedId)).getMessage shouldBe C.Msg.Err.OWN_ACCOUNT
    intercept[IllegalOperationException](
      users.delete(admin.persistedId, admin.persistedId)).getMessage shouldBe C.Msg.Err.OWN_ACCOUNT
    accountRow(admin).map(_.isActive) shouldBe Some(true)
  }

  test("Deleting an account transfers its assets to the Admin, removes its grants and clears its creator references") {

    /**
     * Setup:
     *
     * An Admin, two Libraries, a User holding every Permission in both who imported an asset into each and recycled one, an
     * account the User created, and a second User with an asset of its own. The Admin counts the User's assets, then deletes it.
     *
     * Assertions:
     *
     * The count and the delete both give 2, the recycled asset included. Both assets are the Admin's, their importer records
     * still naming the User; the second User's asset stays its own. The account and its grants are gone, the account it created
     * has no creator, its version is bumped, and the delete is recorded with the number of assets moved.
     */
    val admin = testContext.persistAdmin()
    val (first, second) = (addLibrary(), addLibrary())
    val all = Map(first.persistedId -> Permissions.all, second.persistedId -> Permissions.all)
    val user = users.create(admin.persistedId, model(), "password 1", all)
    val created = users.create(user.persistedId, model(), "password 1", Map(first.persistedId -> Permissions.none))
    val other = users.create(admin.persistedId, model(), "password 1", all)
    val mine = List(assetIn(first, user), assetIn(second, user))
    switchContextRepo(second)
    testApp.service.library.recycleAssets(Set(mine.last.persistedId))
    switchContextRepo(testContext.repository)
    val others = assetIn(first, other)
    val before = version(user)

    users.countOwnedAssets(user.persistedId) shouldBe 2
    users.delete(admin.persistedId, user.persistedId) shouldBe 2

    val owners = ownership(mine :+ others*)
    for (asset <- mine) owners(asset.persistedId) shouldBe (admin.persistedId, AccountSnapshot.of(user))
    owners(others.persistedId) shouldBe (other.persistedId, AccountSnapshot.of(other))
    users.countOwnedAssets(admin.persistedId) shouldBe 2

    accountRow(user) shouldBe None
    testApp.txManager.asReadOnly(
      query("SELECT repository_id FROM repository_grant WHERE account_id = ?", user.persistedId)) shouldBe empty
    users.getById(created.persistedId).createdByAccountId shouldBe None
    version(user) should be > before
    detailsOn(user, AuditEventType.AccountDeleted) shouldBe List(ujson.Obj("assetsMoved" -> 2))
  }

  test("Two Admins removing each other at once leave one of them active") {

    /**
     * Setup:
     *
     * Two active Admins and no other; each deactivates the other in its own transaction, and the first stays open until the
     * second waits for it.
     *
     * Assertions:
     *
     * Once the first commits, the second is refused because its actor is no longer active. Only the first Admin remains active.
     */
    // A removal locks the active Admins' rows before it reads the actor among them: on PostgreSQL, without the lock both would
    // read two active Admins and both would commit
    testApp.txManager.withTransaction(update("UPDATE account SET is_active = ? WHERE account_type = 'Admin'", Boolean.box(false)))
    val (admin, otherAdmin) = (testContext.persistAdmin(), testContext.persistAdmin())

    intercept[ForbiddenException] {
      contend(
        first = users.deactivate(admin.persistedId, otherAdmin.persistedId),
        second = users.deactivate(otherAdmin.persistedId, admin.persistedId))
    }

    testApp.txManager.withTransaction(testApp.DAO.user.lockActiveAdmins()).map(_.persistedId) shouldBe List(admin.persistedId)
  }

  test("Changing the name, username or email address rewrites importer records, and every edit increments the account version") {

    /**
     * Setup:
     *
     * An Admin, a Library, and a User holding Import there who imported an asset into it. The Admin changes, one at a time, the
     * User's name, username, email address and Create Libraries flag.
     *
     * Assertions:
     *
     * After each change, the asset's importer record names the account as it is now. Each of the four edits bumps the account's
     * version, the flag's included, though it changes no importer record.
     */
    val admin = testContext.persistAdmin()
    val library = addLibrary()
    val grants = Map(library.persistedId -> Permissions.of(Permission.Import))
    var account = users.create(admin.persistedId, model(), "password 1", grants)
    val asset = assetIn(library, account)

    val edits: List[(String, User => User)] = List(
      "name" -> (_.copy(name = s"Renamed ${Util.randomStr(6)}")),
      "username" -> (_.copy(username = s"renamed.${Util.randomStr(6)}")),
      "email" -> (_.copy(email = s"r.${Util.randomStr(6)}@example.com")),
      "flag" -> (_.copy(canCreateLibraries = true))
    )
    for ((field, edit) <- edits) withClue(s"[$field]: ") {
      val before = version(account)
      val changed = edit(account)
      users.update(admin.persistedId, changed, grants, stateOf(account))

      ownership(asset)(asset.persistedId) shouldBe (account.persistedId, AccountSnapshot.of(changed))
      version(account) should be > before
      account = changed
    }
    users.getById(account.persistedId).canCreateLibraries shouldBe true
  }

  test("When two Admins demote each other concurrently, one remains an Admin") {

    /**
     * Setup:
     *
     * Two active Admins and no other; each makes the other a User in its own transaction, and the first stays open until the
     * second waits for it.
     *
     * Assertions:
     *
     * Once the first commits, the second is refused because its actor is no longer an Admin. The first Admin is the only active
     * Admin left.
     */
    testApp.txManager.withTransaction(update("UPDATE account SET is_active = ? WHERE account_type = 'Admin'", Boolean.box(false)))
    val (admin, otherAdmin) = (testContext.persistAdmin(), testContext.persistAdmin())
    val grants = Map(addLibrary().persistedId -> Permissions.none)
    val (adminState, otherState) = (stateOf(admin), stateOf(otherAdmin))

    intercept[ForbiddenException] {
      contend(
        first = users.update(admin.persistedId, otherAdmin.copy(accountType = AccountType.User), grants, otherState): Unit,
        second = users.update(otherAdmin.persistedId, admin.copy(accountType = AccountType.User), grants, adminState): Unit
      )
    }

    testApp.txManager.withTransaction(testApp.DAO.user.lockActiveAdmins()).map(_.persistedId) shouldBe List(admin.persistedId)
  }

  test("When two Admins delete each other concurrently, one account remains") {

    /**
     * Setup:
     *
     * Two active Admins and no other; each deletes the other in its own transaction, and the first stays open until the second
     * waits for it.
     *
     * Assertions:
     *
     * Once the first commits, the second is refused because its actor is gone. The first Admin is the only active Admin left.
     */
    testApp.txManager.withTransaction(update("UPDATE account SET is_active = ? WHERE account_type = 'Admin'", Boolean.box(false)))
    val (admin, otherAdmin) = (testContext.persistAdmin(), testContext.persistAdmin())

    intercept[ForbiddenException] {
      contend(
        first = users.delete(admin.persistedId, otherAdmin.persistedId): Unit,
        second = users.delete(otherAdmin.persistedId, admin.persistedId): Unit)
    }

    testApp.txManager.withTransaction(testApp.DAO.user.lockActiveAdmins()).map(_.persistedId) shouldBe List(admin.persistedId)
  }

  test("When one Admin demotes another while the other deletes them, one remains an Admin") {

    /**
     * Setup:
     *
     * Two active Admins and no other; the first makes the second a User in its own transaction, holding it open until the second,
     * deleting the first, waits for it.
     *
     * Assertions:
     *
     * Once the demotion commits, the delete is refused because its actor is no longer an Admin. The first Admin is the only
     * active Admin left.
     */
    testApp.txManager.withTransaction(update("UPDATE account SET is_active = ? WHERE account_type = 'Admin'", Boolean.box(false)))
    val (admin, otherAdmin) = (testContext.persistAdmin(), testContext.persistAdmin())
    val grants = Map(addLibrary().persistedId -> Permissions.none)
    val otherState = stateOf(otherAdmin)

    intercept[ForbiddenException] {
      contend(
        first = users.update(admin.persistedId, otherAdmin.copy(accountType = AccountType.User), grants, otherState): Unit,
        second = users.delete(otherAdmin.persistedId, admin.persistedId): Unit
      )
    }

    testApp.txManager.withTransaction(testApp.DAO.user.lockActiveAdmins()).map(_.persistedId) shouldBe List(admin.persistedId)
  }

  test("An Admin's import does not wait for another Admin's change to a third account") {

    /**
     * Setup:
     *
     * Two Admins and a User. The first Admin deactivates the User and holds the transaction open, locking the active Admins'
     * rows; meanwhile the second Admin imports an image.
     *
     * Assertions:
     *
     * The import completes, owned by the second Admin, before the deactivation commits; the User is deactivated once it does.
     *
     * Edge cases:
     *
     * The import share-locks its importer, an Admin, whose row the deactivation holds: a lock that blocked foreign key checks
     * would keep every Admin's imports, Edits and Watch folder edits waiting on any Admin's account write.
     */
    assume(testApp.dataSourceType == C.DbEngineName.POSTGRES)
    val (admin, importer) = (testContext.persistAdmin(), testContext.persistAdmin())
    val account =
      users.create(admin.persistedId, model(), "password 1", Map(testContext.repository.persistedId -> Permissions.none))
    val holding = new java.util.concurrent.CountDownLatch(1)
    val release = new java.util.concurrent.CountDownLatch(1)
    val imported = new java.util.concurrent.atomic.AtomicReference[Option[Asset]](None)
    val (holder, holderFailure) = onAnotherThread {
      testApp.txManager.withTransaction {
        users.deactivate(admin.persistedId, account.persistedId)
        holding.countDown()
        holdUntil(release)
      }
    }
    var importing: Option[Thread] = None

    try {
      holding.await(30, java.util.concurrent.TimeUnit.SECONDS) shouldBe true
      val (thread, importFailure) = onAnotherThread(imported.set(Some(testContext.persistAsset(user = Some(importer)))))
      importing = Some(thread)
      thread.join(20000)
      withClue("The import still waits: ")(thread.isAlive shouldBe false)
      importFailure.get shouldBe None
    } finally {
      release.countDown()
      importing.foreach(_.join(THREAD_WAIT_SECONDS * 1000L))
      holder.join(THREAD_WAIT_SECONDS * 1000L)
    }
    holderFailure.get shouldBe None

    imported.get.map(_.ownerUserId) shouldBe Some(importer.persistedId)
    users.getById(account.persistedId).isActive shouldBe false
  }

  test("Updating an account's importer records uses the importer index to find its assets") {

    /**
     * Setup:
     *
     * The statement that rewrites an account's importer records (`AssetDao.rewriteImporterRecordsStatement`), for an account that
     * imported an asset.
     *
     * Assertions:
     *
     * Its plan reads `asset_importer` on both engines, so a rename seeks the account's assets in every Library rather than
     * scanning them all under the account's lock: on PostgreSQL the statement compares the importer ID under the index's own
     * collation.
     */
    val account = testContext.persistUser()
    testContext.persistAsset(user = Some(account))
    val (sql, values) =
      testApp.DAO.asset.asInstanceOf[AssetDao].rewriteImporterRecordsStatement(AccountSnapshot.of(account))

    val plan = lookupPlanOf(sql, values)

    withClue(plan)(plan should include("asset_importer"))
  }

  test("An account rename that rewrites importer records can commit concurrently with recycling its assets") {

    /**
     * Setup:
     *
     * An Admin, and a User who imported ten images. A third transaction holds the image with the lowest ID; then a recycle of all
     * ten starts and waits on it; then the Admin's rename of the User starts, which rewrites the ten importer records, and waits;
     * then the image is let go (`whileHolding`).
     *
     * Assertions:
     *
     * Neither fails. The ten are recycled, and each importer record names the User as renamed.
     *
     * Edge cases:
     *
     * A rewrite that locks the images in the order its scan reaches them would hold some with higher IDs while waiting on the
     * lowest, which the recycle, locking in ID order, holds while it waits on them: a deadlock, which PostgreSQL ends by failing
     * one of them. Only a scan that reaches the lowest ID first would avoid it, which ten images make unlikely.
     */
    assume(testApp.dataSourceType == C.DbEngineName.POSTGRES)
    val admin = testContext.persistAdmin()
    val grants = Map(testContext.repository.persistedId -> Permissions.all)
    val account = users.create(admin.persistedId, model(), "password 1", grants)
    val assets = List.fill(10)(testContext.persistAsset(user = Some(account)))
    val renamed = account.copy(name = s"Renamed ${Util.randomStr(6)}")
    val opened = stateOf(account)

    whileHolding(query("SELECT id FROM asset WHERE id = ? FOR UPDATE", assets.map(_.persistedId).min): Unit)(
      () => testApp.service.library.recycleAssets(assets.map(_.persistedId).toSet),
      () => users.update(admin.persistedId, renamed, grants, opened): Unit
    )

    assets.map(asset => testApp.service.asset.getById(asset.persistedId).isRecycled).distinct shouldBe List(true)
    ownership(assets*).values.map(_._2.name).toSet shouldBe Set(renamed.name)
  }

  test("An edit is rejected if another Admin changed the account after the form opened") {

    /**
     * Setup:
     *
     * Two Admins, a Library, and a User holding Import there. Both Admins open the User's edit form; the second saves it with
     * Organize added, then the first saves it with a new name.
     *
     * Assertions:
     *
     * The first Admin's save is refused because the account changed meanwhile, and writes nothing: the User keeps its name and
     * the second Admin's grant. The rename succeeds from a form opened afterwards.
     */
    val admin = testContext.persistAdmin()
    val otherAdmin = testContext.persistAdmin()
    val library = addLibrary()
    val user =
      users.create(admin.persistedId, model(), "password 1", Map(library.persistedId -> Permissions.of(Permission.Import)))
    val opened = stateOf(user)
    val both = Map(library.persistedId -> Permissions.of(Permission.Import, Permission.Organize))

    users.update(otherAdmin.persistedId, user, both, opened)
    val refused = intercept[ValidationException] {
      users.update(admin.persistedId, user.copy(name = "Renamed User"), Map(library.persistedId -> Permissions.none), opened)
    }
    refused.message shouldBe C.Msg.Err.ACCOUNT_CHANGED
    users.getById(user.persistedId).name shouldBe user.name
    grantsOf(user) shouldBe both

    users.update(admin.persistedId, user.copy(name = "Renamed User"), both, stateOf(user))
    users.getById(user.persistedId).name shouldBe "Renamed User"
  }

  test("An edit is rejected if the account received a Library grant after the form opened") {

    /**
     * Setup:
     *
     * An Admin, a Library, and a User with the new-Library switch on. The Admin opens the User's edit form; a new Library then
     * grants the User access; the Admin saves the form with the grants it showed.
     *
     * Assertions:
     *
     * The save is refused because the account changed meanwhile, and the User keeps the new Library's grant.
     */
    val admin = testContext.persistAdmin()
    val library = addLibrary()
    val shown = Map(library.persistedId -> Permissions.of(Permission.Import))
    val user = users.create(
      admin.persistedId,
      model().copy(grantsNewLibraries = true, newLibraryPermissions = Permissions.of(Permission.Import)),
      "password 1",
      shown)
    val opened = stateOf(user)

    val added = addLibrary()
    grantsOf(user).keySet should contain(added.persistedId)

    intercept[ValidationException](users.update(admin.persistedId, user, shown, opened)).message shouldBe
      C.Msg.Err.ACCOUNT_CHANGED
    grantsOf(user).keySet should contain(added.persistedId)
  }

  test("An account deactivated after login cannot create accounts") {

    /**
     * Setup:
     *
     * An Admin, a Library, and a User holding Create Users there, which the Admin deactivates.
     *
     * Assertions:
     *
     * The User's create fails with a `ForbiddenException` and writes no account.
     */
    val admin = testContext.persistAdmin()
    val library = addLibrary()
    val creator =
      users.create(admin.persistedId, model(), "password 1", Map(library.persistedId -> Permissions.of(Permission.CreateUsers)))
    users.deactivate(admin.persistedId, creator.persistedId)

    val refused = model()
    a[ForbiddenException] should be thrownBy users.create(
      creator.persistedId,
      refused,
      "password 1",
      Map(library.persistedId -> Permissions.none))
    testApp.txManager.asReadOnly(query("SELECT id FROM account WHERE username = ?", refused.username)) shouldBe empty
  }

  test("Only an Admin can grant Permissions for new Libraries, and those Permissions require the grant to be enabled") {

    /**
     * Setup:
     *
     * An Admin, a Library, and a User holding Import and Create Users there; the User creates an account with the new-Library
     * switch off but Import as its new-Library Permissions; the Admin creates one the same way, and one with the switch on.
     *
     * Assertions:
     *
     * The User's create fails with a `ForbiddenException` and writes no account. The Admin's account with the switch off is
     * stored with no new-Library Permissions; the one with it on keeps Import.
     */
    val admin = testContext.persistAdmin()
    val library = addLibrary()
    val grants = Map(library.persistedId -> Permissions.none)
    val creator = users.create(
      admin.persistedId,
      model(),
      "password 1",
      Map(library.persistedId -> Permissions.of(Permission.Import, Permission.CreateUsers)))
    val masked = model().copy(newLibraryPermissions = Permissions.of(Permission.Import))

    a[ForbiddenException] should be thrownBy users.create(creator.persistedId, masked, "password 1", grants)
    testApp.txManager.asReadOnly(query("SELECT id FROM account WHERE username = ?", masked.username)) shouldBe empty

    users.getById(users.create(admin.persistedId, masked, "password 1", grants).persistedId).newLibraryPermissions shouldBe
      Permissions.none
    val switchedOn = users.create(
      admin.persistedId,
      model().copy(grantsNewLibraries = true, newLibraryPermissions = Permissions.of(Permission.Import)),
      "password 1",
      grants)
    users.getById(switchedOn.persistedId).newLibraryPermissions shouldBe Permissions.of(Permission.Import)
  }

  test("An Admin's password reset enables the new password and invalidates the old password and existing sessions") {

    /**
     * Setup:
     *
     * An Admin and a User with access to a Library and a token; the Admin sets the User's password, first too short, then valid.
     *
     * Assertions:
     *
     * The short one is refused on the password and changes nothing. After the valid one, only the new password logs in, the
     * earlier token is refused, and the change is recorded.
     */
    val admin = testContext.persistAdmin()
    val user = users.create(admin.persistedId, model(), "password 1", Map(addLibrary().persistedId -> Permissions.none))
    val token = users.loginAndSetUser(user.username, "password 1").get._2

    intercept[ValidationException](users.setPassword(admin.persistedId, user.persistedId, "short")).errors.keySet shouldBe
      Set(FieldConst.User.PASSWORD)
    logsIn(user, "password 1") shouldBe true

    users.setPassword(admin.persistedId, user.persistedId, "password 2")
    logsIn(user, "password 1") shouldBe false
    logsIn(user, "password 2") shouldBe true
    users.checkToken(token, renewable = true) shouldBe TokenCheck.Refused(clearsCookie = false)
    eventsOn(user) should contain(AuditEventType.PasswordSet.dbValue)
  }

  test("Changing your password requires the current password and invalidates existing tokens") {

    /**
     * Setup:
     *
     * A User with access to a Library and a token; changes of its password with a wrong current password, with a new one too
     * short, then a valid one.
     *
     * Assertions:
     *
     * The wrong current password is refused under the current password's error key and recorded as a failed change with the
     * client IP; the short one is refused under the password's key; neither changes the password. After the valid change only the
     * new password logs in, the earlier token is refused, and a token minted from the current claims, as the changing session's
     * is, is valid.
     */
    val admin = testContext.persistAdmin()
    val user = users.create(admin.persistedId, model(), "password 1", Map(addLibrary().persistedId -> Permissions.none))
    val token = users.loginAndSetUser(user.username, "password 1").get._2

    intercept[ValidationException](
      users.changeOwnPassword(user.persistedId, "wrong one", "password 2", clientIp = Some("192.0.2.9"))).errors shouldBe
      scala.collection.mutable.Map(FieldConst.User.CURRENT_PASSWORD -> C.Msg.Err.WRONG_PASSWORD)
    testApp.txManager.asReadOnly {
      query("SELECT client_ip, target FROM audit_event WHERE event = ?", AuditEventType.PasswordChangeFailed.dbValue)
        .filter(_("target").toString.contains(user.persistedId))
        .map(_("client_ip"))
    } shouldBe List("192.0.2.9")
    intercept[ValidationException](users.changeOwnPassword(user.persistedId, "password 1", "short")).errors.keySet shouldBe
      Set(FieldConst.User.PASSWORD)
    logsIn(user, "password 1") shouldBe true

    users.changeOwnPassword(user.persistedId, "password 1", "password 2")
    logsIn(user, "password 2") shouldBe true
    logsIn(user, "password 1") shouldBe false
    users.checkToken(token, renewable = true) shouldBe TokenCheck.Refused(clearsCookie = false)
    val fresh = users.claimsOf(user.persistedId).get
    users.checkToken(testApp.service.paseto.createToken(fresh), renewable = false) shouldBe
      TokenCheck.Current(fresh)
  }

  test("Admins see every account, while other creators see accounts they created and grants in Libraries they can access") {

    /**
     * Setup:
     *
     * An Admin, two Libraries, and a User holding Create Users only in the first; the User creates an account with access to the
     * first, which the Admin also grants the second; the Admin creates an account of its own.
     *
     * Assertions:
     *
     * The Admin sees every account with every grant. The User sees only the account it created, with its first-Library grant.
     *
     * Edge cases:
     *
     * Once the Admin makes that account an Admin, the User no longer sees it, and the Admin still does.
     */
    val admin = testContext.persistAdmin()
    val (first, second) = (addLibrary(), addLibrary())
    val creator =
      users.create(admin.persistedId, model(), "password 1", Map(first.persistedId -> Permissions.of(Permission.CreateUsers)))
    val created = users.create(creator.persistedId, model(), "password 1", Map(first.persistedId -> Permissions.none))
    users.update(
      admin.persistedId,
      created,
      Map(first.persistedId -> Permissions.none, second.persistedId -> Permissions.none),
      stateOf(created))
    val adminsOwn = users.create(admin.persistedId, model(), "password 1", Map(second.persistedId -> Permissions.none))

    val forAdmin =
      users.accountsVisibleTo(admin).map((account, grants) => account.persistedId -> grants.map(_.repositoryId).toSet).toMap
    forAdmin(created.persistedId) shouldBe Set(first.persistedId, second.persistedId)
    (forAdmin.keySet should contain).allOf(admin.persistedId, creator.persistedId, adminsOwn.persistedId)

    users.accountsVisibleTo(creator).map((account, grants) => account.persistedId -> grants.map(_.repositoryId)) shouldBe
      List(created.persistedId -> List(first.persistedId))

    users.update(admin.persistedId, created.copy(accountType = AccountType.Admin), Map.empty, stateOf(created))
    users.accountsVisibleTo(creator) shouldBe empty
    users.accountsVisibleTo(admin).map(_._1.persistedId) should contain(created.persistedId)
  }
}
