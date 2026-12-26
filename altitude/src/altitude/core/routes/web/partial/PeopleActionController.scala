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

  @requireLogin()
  @cask.get(Urls.Person.tab.path)
  def showPeopleTab(repoId: String)(using request: Request): Response[String] =
    htmlResponse(htmx.html.people())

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
    htmlResponse(htmx.html.people_list(listed = listed, pane = pane))

  private def unknownPane(pane: String): Response[String] = textError(s"Unknown People pane: $pane", 400)

  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(f"/$prefix/r/:repoId/assignable")
  def listAssignablePeople(repoId: String, faceId: Option[String] = None)(using request: Request): Response[String] =
    answering {
      val assignable = App.altitude.service.person.assignablePeople(faceId)
      htmlResponse(htmx.html.assignable_people(people = assignable.others, suggested = assignable.suggested))
    }

  @requireLogin()
  @cask.get(f"/$prefix/r/:repoId/p/:personId/title")
  def showPersonTitle(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person: Person = App.altitude.service.person.getById(personId)
      htmlResponse(htmx.html.person_inner(person = person))
    }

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

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.put(Urls.Person.cover.path)
  def setCoverImage(repoId: String, personId: String, faceId: String)(using request: Request): Response[String] =
    answering {
      logger.trace(s"Setting cover image for person $personId to face $faceId")
      val updatedPerson = App.altitude.service.person.setFaceAsCover(personId, faceId)

      htmlResponse(htmx.html.person_inner(person = updatedPerson))
    }

  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.get(Urls.Person.renameDialog.path)
  def showRenamePersonDialog(repoId: String, personId: String, pane: Option[String] = None)(using
      request: Request): Response[String] =
    if pane.exists(!Const.PeoplePane.ALL.contains(_)) then return unknownPane(pane.get)

    answering {
      val person: Person = App.altitude.service.person.getLiveInRepository(personId)
      htmlResponse(htmx.html.rename_person_dialog(person, C.UI.RENAME_PERSON_DIALOG_TITLE, pane))
    }

  @requireLogin()
  @requirePermission(Permission.EditMetadata)
  @cask.put(Urls.Person.rename.path)
  def renamePersonInDialog(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      val person = App.altitude.service.person.getLiveInRepository(personId)
      val jsonIn: ujson.Obj = nameScrubber.scrub(unscrubbedJson.get)
      val pane = jsonIn.obj.get(Api.Field.Person.PANE).flatMap(_.strOpt).filter(Const.PeoplePane.ALL.contains)
      val saved = cask.Response("", 200, Seq(("Content-Type", "text/html")))

      def renameForm(errors: Map[String, String], holder: Option[Person] = None) =
        htmx.html.rename_person_dialog(
          person,
          C.UI.RENAME_PERSON_DIALOG_TITLE,
          pane,
          fieldErrors = errors,
          formJson = jsonIn,
          conflictingPerson = holder)

      submitting(renameForm(_), taken = Some(Api.Field.Person.NAME -> C.Msg.Err.PERSON_NAME_ALREADY_EXISTS)) {
        nameValidator.validate(jsonIn)
        val newName = jsonIn(Api.Field.Person.NAME).str

        if PersonService.normalizedName(newName) == person.name.get then
          logger.debug("Name has not changed")
          saved
        else
          try
            App.altitude.service.person.updateName(person, newName = newName)
            saved
          catch
            case taken: DuplicateException =>
              App.altitude.service.person.getLiveByNameKey(newName) match
                case Some(holder) =>
                  logger.debug(s"Name [$newName] is held by person [${holder.persistedId}], offering to merge into them")
                  dialogFormValidationResponse(renameForm(Map.empty, Some(holder)))
                case None => throw taken
      }
    }

  private val nameScrubber = DataScrubber(trim = List(Api.Field.Person.NAME))

  private val nameValidator = ApiRequestValidator(
    required = List(Api.Field.Person.NAME),
    maxLengths = Map(Api.Field.Person.NAME -> Api.Constraints.MAX_NAME_LENGTH),
    minLengths = Map(Api.Field.Person.NAME -> Api.Constraints.MIN_NAME_LENGTH)
  )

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

      val (sourcePerson, destPerson) =
        if keepDirection || requestedSourcePerson.numOfFaces < requestedDestPerson.numOfFaces then
          (requestedSourcePerson, requestedDestPerson)
        else (requestedDestPerson, requestedSourcePerson)

      htmlResponse(
        htmx.html.merge_people_modal(
          title = C.UI.MERGE_PEOPLE_DIALOG_TITLE,
          mergeSourcePerson = sourcePerson,
          mergeDestPerson = destPerson,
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

  @requireLogin()
  @requirePermission(Permission.Organize)
  @cask.get(Urls.Person.mergeSuggestions.path)
  def showMergeSuggestions(repoId: String, personId: String)(using request: Request): Response[String] =
    answering {
      htmlResponse(htmx.html.merge_suggestions(App.altitude.service.person.mergeSuggestions(uuid(personId))))
    }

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
