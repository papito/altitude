package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response

import altitude.core.{ Const => C }
import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Face
import altitude.core.models.Permission
import altitude.core.models.Person
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.decorators.refusedView
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requirePermission
import altitude.core.service.PersonService

class PeopleActionController extends BaseController:
  private val prefix = "htmx/people"

  /** The most Faces a side of a merge suggestion shows, the cover among them */
  private val FACES_COMPARED = 3

  @requireLogin()
  @cask.get(Urls.Person.tab.path)
  def showPeopleTab(repoId: String)(using request: Request): Response[String] =
    // The shell only; each pane's list comes from `listPeople`
    val payload = "<!doctype html>" + htmx.html.people()
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  /**
   * The people in the comma-separated People `buckets`. Only `triaged=true` shows triaged items, as in the repository view.
   * `pane` goes into each rename pencil's ID, since a Person can be listed in both panes.
   */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/list")
  def listPeople(
      repoId: String,
      buckets: String = Const.PeopleBucket.MATCHED,
      triaged: Option[Boolean] = None,
      pane: String = Const.PeoplePane.MAIN)(using request: Request): Response[String] =
    refusedView(Const.Search.View.DEFAULT, triaged) match
      case Some(refusal) => return refusal
      case None =>
    val requested: Set[String] = App.altitude.service.person.parseBuckets(buckets)
    val unknown = requested -- Const.PeopleBucket.ALL
    if unknown.nonEmpty then return textError(s"Unknown People bucket: ${unknown.mkString(", ")}", 400)
    if !Const.PeoplePane.ALL.contains(pane) then return unknownPane(pane)

    val listed = App.altitude.service.person.getListedInBuckets(requested, showTriaged = triaged.contains(true))
    val payload = "<!doctype html>" + htmx.html.people_list(listed = listed, pane = pane)
    cask.Response(payload, 200, Seq(("Content-Type", "text/html")))

  private def unknownPane(pane: String): Response[String] = textError(s"Unknown People pane: $pane", 400)

  /**
   * The people a Face can be given to, for the Change combobox. Given `faceId`, the people nearest the Face come first as
   * Suggested, and the list after it leaves out them and the Face's own Person.
   */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(f"/$prefix/r/:repoId/assignable")
  def listAssignablePeople(repoId: String, faceId: Option[String] = None)(using request: Request): Response[String] =
    answering {
      val assignable = App.altitude.service.person.assignablePeople(faceId)
      val payload = "<!doctype html>" + htmx.html.assignable_people(people = assignable.others, suggested = assignable.suggested)
      cask.Response(payload, 200, Seq(("Content-Type", "text/html")))
    }

  /** A person's results title, read again after a Face correction because its Hide and Discard buttons depend on the count */
  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/p/:personId/title")
  def showPersonTitle(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person: Person = App.altitude.service.person.getById(personId)
      val payload = "<!doctype html>" + htmx.html.person_inner(person = person)
      cask.Response(payload, 200, Seq(("Content-Type", "text/html")))
    }

  /** The Faces a cover can be chosen from, best first, leaving out those on an asset in the Trash */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(Urls.Person.chooseCoverModal.path)
  def showChoosePersonCoverFaceModal(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person: Person = App.altitude.service.person.getById(personId)
      val topFaces = App.altitude.service.person.getPersonFaces(person.persistedId, limit = 24)
      htmlResponse(
        htmx.html.choose_person_cover_face_modal(
          title = C.UI.CHANGE_PERSON_COVER_IMAGE_DIALOG_TITLE,
          person = person,
          faces = topFaces
        ))
    }

  /** A Face of another Person, or on an asset in the Trash, is a plain-text 400 */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Person.cover.path)
  def setCoverImage(repoId: String, personId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      logger.trace(s"Setting cover image for person $personId to face $faceId")
      val updatedPerson = App.altitude.service.person.setFaceAsCover(personId, faceId)

      htmlResponse(htmx.html.person_inner(person = updatedPerson))
    }

  /**
   * The rename dialog. `pane`, from a People tab pencil, names the pencil that focus returns to on close. A Person merged away or
   * discarded as a bad match is a 404.
   */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(Urls.Person.renameDialog.path)
  def showRenamePersonDialog(repoId: String, personId: String, pane: Option[String] = None)(using
      request: Request): Response[String] =
    if pane.exists(!Const.PeoplePane.ALL.contains(_)) then return unknownPane(pane.get)

    answering {
      val person: Person = App.altitude.service.person.getLiveInRepository(personId)
      val payload = "<!doctype html>" + htmx.html.rename_person_dialog(person, C.UI.RENAME_PERSON_DIALOG_TITLE, pane)
      cask.Response(payload, 200, Seq(("Content-Type", "text/html")))
    }

  /** A refused name answers the form again, with its error or the offer to merge into the Person holding the name */
  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.put(Urls.Person.rename.path)
  def renamePersonInDialog(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person = App.altitude.service.person.getLiveInRepository(personId)
      renamePerson(person) match
        case None => cask.Response("", 200, Seq(("Content-Type", "text/html")))
        case Some(RenameRefusal(form, errors, holder)) =>
          logger.debug(s"Rename dialog refused a name for person [${person.persistedId}]")
          // The form sends its pane back so the replacement form names the same pencil
          val pane = form.obj
            .get(Api.Field.Person.PANE)
            .flatMap(_.strOpt)
            .filter(Const.PeoplePane.ALL.contains)
          dialogFormValidationResponse(
            "<!doctype html>" + htmx.html.rename_person_dialog(
              person,
              C.UI.RENAME_PERSON_DIALOG_TITLE,
              pane,
              fieldErrors = errors,
              formJson = form,
              conflictingPerson = holder))
    }

  /** `holder` is the live Person who holds the name, whom the form offers to merge into */
  private case class RenameRefusal(form: ujson.Obj, errors: Map[String, String], holder: Option[Person])

  private val nameScrubber = DataScrubber(trim = List(Api.Field.Person.NAME))

  private val nameValidator = ApiRequestValidator(
    required = List(Api.Field.Person.NAME),
    maxLengths = Map(Api.Field.Person.NAME -> Api.Constraints.MAX_NAME_LENGTH),
    minLengths = Map(Api.Field.Person.NAME -> Api.Constraints.MIN_NAME_LENGTH)
  )

  /** None once saved, also for an unchanged name */
  private def renamePerson(person: Person)(using request: Request): Option[RenameRefusal] =
    val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)

    def refused(errors: Map[String, String], holder: Option[Person] = None): Option[RenameRefusal] =
      Some(RenameRefusal(jsonIn, errors, holder))

    try nameValidator.validate(jsonIn)
    catch
      case validationException: ValidationException =>
        return refused(validationException.errors.toMap)

    val newName = jsonIn(Api.Field.Person.NAME).str

    // Only the exact stored name is no change: a name that differs in case alone is a rename, and saves
    if PersonService.normalizedName(newName) == person.name.get then
      logger.debug("Name has not changed")
      return None

    try App.altitude.service.person.updateName(person, newName = newName)
    catch
      case _: DuplicateException =>
        // No live holder when it was merged away meanwhile, or the constraint was not the name's: the plain error then
        App.altitude.service.person.getLiveByNameKey(newName) match
          case Some(holder) =>
            logger.debug(s"Name [$newName] is held by person [${holder.persistedId}], offering to merge into them")
            return refused(Map.empty, holder = Some(holder))
          case None =>
            return refused(Map(Api.Field.Person.NAME -> C.Msg.Err.PERSON_NAME_ALREADY_EXISTS))
      case ex: ValidationException =>
        return refused(Map(Api.Field.Person.NAME -> ex.message))

    None

  /**
   * `pane` comes only from the rename dialog's offer to merge: the modal takes that dialog's place, so focus returns to the
   * source's pencil in that pane. Without it, focus returns to the control that opened the modal.
   */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(f"/$prefix/r/:repoId/modals/merge")
  def showMergePeopleModal(
      repoId: String,
      mergeSourceId: String,
      mergeDestId: String,
      keepDirection: Boolean = false,
      pane: Option[String] = None)(using request: Request): Response[String] =
    if pane.exists(!Const.PeoplePane.ALL.contains(_)) then return unknownPane(pane.get)

    answering {
      val requestedSourcePerson: Person = App.altitude.service.person.getLiveInRepository(mergeSourceId)
      val requestedDestPerson: Person = App.altitude.service.person.getLiveInRepository(mergeDestId)

      // A drop merges the person with fewer faces into the other, whichever was dropped on which; the name editor's offer keeps
      // its direction (`keepDirection`), so the person already holding the name stays, and keeps its ID
      val (sourcePerson, destPerson) =
        if keepDirection || requestedSourcePerson.numOfFaces < requestedDestPerson.numOfFaces then
          (requestedSourcePerson, requestedDestPerson)
        else (requestedDestPerson, requestedSourcePerson)

      htmlResponse(
        htmx.html.merge_people_modal(
          title = C.UI.MERGE_PEOPLE_DIALOG_TITLE,
          mergeSourcePerson = sourcePerson,
          mergeDestPerson = destPerson,
          // The rename dialog's offer needs no choice: the name typed is the holder's
          chooseName = !keepDirection && sourcePerson.isNamed && destPerson.isNamed,
          returnFocusPencil = pane.map(_ -> requestedSourcePerson.persistedId)
        ))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Person.merge.path)
  def mergePeople(repoId: String, srcPersonId: String, destPersonId: String)(using request: Request): Response[String] =
    answering {
      val srcPerson: Person = App.altitude.service.person.getById(srcPersonId)
      val destPerson: Person = App.altitude.service.person.getById(destPersonId)
      val keepNameOf = unscrubbedJson.get.obj.get(Api.Field.Person.KEEP_NAME_OF).map(_.strOpt)
      if keepNameOf.exists(!_.exists(Set(srcPersonId, destPersonId))) then
        throw ValidationException(C.Msg.Err.KEEP_NAME_OF_NEITHER)
      val takeSourceName = keepNameOf.flatten.contains(srcPersonId)
      logger.debug(s"Merging person [$srcPersonId] into [$destPersonId], keeping the source's name: $takeSourceName")

      val merged = App.altitude.service.person.merge(dest = destPerson, source = srcPerson, takeSourceName = takeSourceName)
      logger.info(s"Merged person [$srcPersonId] [${srcPerson.name.get}] into [$destPersonId] [${merged.name.get}]")

      noContentResponse
    }

  /** The panel on the Person's results that asks whether each of the merge suggestions is them; empty with none */
  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(Urls.Person.mergeSuggestions.path)
  def showMergeSuggestions(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person: Person = App.altitude.service.person.getById(uuid(personId))
      val suggested = App.altitude.service.person.mergeSuggestions(personId)
      htmlResponse(htmx.html.merge_suggestions(withOtherFaces(person), suggested.map(withOtherFaces)))
    }

  /** The Person with their best Faces besides the cover, to compare with another's */
  private def withOtherFaces(person: Person): (Person, List[Face]) =
    val best = App.altitude.service.person.getPersonFaces(person.persistedId, limit = FACES_COMPARED)
    person -> best.filterNot(face => person.coverFaceId.contains(face.persistedId)).take(FACES_COMPARED - 1)

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Person.distinct.path)
  def markAsDistinct(repoId: String, personId: String, otherId: String)(using request: Request): Response[String] =
    answering {
      App.altitude.service.person.markAsDistinct(uuid(personId), uuid(otherId))
      noContentResponse
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Person.distinct.path)
  def unmarkAsDistinct(repoId: String, personId: String, otherId: String)(using request: Request): Response[String] =
    answering {
      App.altitude.service.person.unmarkAsDistinct(uuid(personId), uuid(otherId))
      noContentResponse
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Person.hide.path)
  def hidePerson(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person: Person = App.altitude.service.person.getById(personId)
      logger.trace(s"Hiding person: $personId")

      val updatedPerson = App.altitude.service.person.setVisibility(person, isHidden = true)

      htmlResponse(htmx.html.person_inner(person = updatedPerson))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.delete(Urls.Person.delete.path)
  def discardPersonAsBadMatch(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person: Person = App.altitude.service.person.getById(personId)
      logger.trace(s"Discarding person: $personId")

      val updatedPerson = App.altitude.service.person.markAsBadMatch(person)

      htmlResponse(htmx.html.person_inner(person = updatedPerson))
    }

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Person.show.path)
  def showPerson(repoId: String, personId: String)(using request: Request): Response[String] =
    logger.trace(s"Showing person: $personId")
    answering {
      val person: Person = App.altitude.service.person.getById(personId)

      val updatedPerson = App.altitude.service.person.setVisibility(person, isHidden = false)

      htmlResponse(htmx.html.person_inner(person = updatedPerson))
    }

  initialize()
