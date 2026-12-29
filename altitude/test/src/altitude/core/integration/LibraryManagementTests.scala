package altitude.core.integration

import org.scalatest.DoNotDiscover
import org.scalatest.matchers.should.Matchers.*

import altitude.core.Altitude
import altitude.core.DuplicateException
import altitude.core.FieldConst
import altitude.core.ForbiddenException
import altitude.core.ValidationException
import altitude.core.models.AuditEventType
import altitude.core.models.Repository
import altitude.core.util.Util

/** An Admin's rename and delete of a Library, with all that the server keeps of it */
@DoNotDiscover class LibraryManagementTests(override val testApp: Altitude) extends ExternalDirectories with Stacks {

  private def libraries = testApp.service.repository

  /** Renames the context's Library as the test's Admin */
  private def rename(name: String): Unit = libraries.rename(name, admin.persistedId)

  /** The types and details of the audit events that name the Library, in no order */
  private def auditOf(library: Repository): List[(AuditEventType, ujson.Obj)] =
    testApp.txManager.asReadOnly {
      query("SELECT id FROM audit_event")
        .map(row => testApp.DAO.auditEvent.getById(row("id").toString.trim))
        .filter(_.detail.value.get("library").contains(ujson.Str(library.persistedId)))
        .map(event => event.event -> event.detail)
    }

  test("A renamed Library is read under its new name, and its old name is free") {

    /**
     * Setup:
     *
     * A Library that has been read before, renamed to a name with spaces around it, then to the same name in capitals. Another
     * Library is then renamed to the first one's old name.
     *
     * Assertions:
     *
     * Each rename shows at the next read by ID and in the list, with the name normalized. An audit event records each with the
     * old and the new name. The other Library takes the old name.
     */
    val library = testContext.repository
    libraries.getById(library.persistedId).name shouldBe library.name
    val name = s"Renamed ${Util.randomStr()}"

    for ((typed, expected) <- List(s"  $name " -> name, name.toUpperCase -> name.toUpperCase)) {
      rename(typed)
      libraries.getById(library.persistedId).name shouldBe expected
      libraries.getAll.find(_.persistedId == library.persistedId).map(_.name) shouldBe Some(expected)
    }
    auditOf(library).filter(_._1 == AuditEventType.LibraryRenamed).map(_._2) should contain theSameElementsAs List(
      ujson.Obj("library" -> library.persistedId, "from" -> library.name, "to" -> name),
      ujson.Obj("library" -> library.persistedId, "from" -> name, "to" -> name.toUpperCase)
    )

    val other = testContext.persistRepository()
    switchContextRepo(other)
    rename(library.name)
    libraries.getById(other.persistedId).name shouldBe library.name
  }

  test("A rename to an invalid or taken name, or by an account that is no Admin, changes nothing") {

    /**
     * Setup:
     *
     * Two Libraries. The first is renamed to an empty name, to the second's name in other capitals, and by a User who holds every
     * Permission in it.
     *
     * Assertions:
     *
     * The first is refused at the name field, the second as a duplicate, the third as forbidden. The Library keeps its name, and
     * no audit event records a rename.
     */
    val library = testContext.repository
    val user = testContext.persistUser()
    testContext.grant(user, library)
    val other = testContext.persistRepository()
    switchContextRepo(library)

    intercept[ValidationException](rename(" ")).errors.keySet shouldBe Set(FieldConst.Repository.NAME)
    intercept[DuplicateException](rename(other.name.toUpperCase))
    intercept[ForbiddenException](libraries.rename("By a User", user.persistedId))

    libraries.getById(library.persistedId).name shouldBe library.name
    auditOf(library).map(_._1) should not contain AuditEventType.LibraryRenamed
  }
}
