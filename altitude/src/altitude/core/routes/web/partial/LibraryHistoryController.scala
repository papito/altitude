package altitude.core.routes.web.partial

import cask.Request
import cask.model.Response
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import play.twirl.api.Html

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.NotFoundException
import altitude.core.RequestContext
import altitude.core.Urls
import altitude.core.ValidationException
import altitude.core.models.AccountType
import altitude.core.models.Feature
import altitude.core.models.HistoryAuthor
import altitude.core.models.HistoryGroup
import altitude.core.models.HistoryKind
import altitude.core.models.HistoryPosition
import altitude.core.models.HistorySpan
import altitude.core.models.LibraryHistoryEntry
import altitude.core.models.LibraryHistoryFilter
import altitude.core.models.LibraryHistoryPage
import altitude.core.models.Permission
import altitude.core.routes.BaseController
import altitude.core.routes.BaseController.uuid
import altitude.core.routes.api.UndoController.mayUndo
import altitude.core.routes.decorators.featuresOff
import altitude.core.routes.decorators.requireAdmin
import altitude.core.routes.decorators.requireLogin
import altitude.core.routes.decorators.requireMember
import altitude.core.util.NameKey
import altitude.core.util.Util

object LibraryHistoryController:
  private val F = Api.Field.LibraryHistory

  private val YEAR_ONE = Instant.parse("0001-01-01T00:00:00Z")
  private val YEAR_10000 = Instant.parse("+10000-01-01T00:00:00Z")

  enum HistoryView(val title: String, val navEntry: String, val entriesUrl: Urls.InLibrary):
    case OfLibrary extends HistoryView("Library History", Const.NavEntry.LIBRARY_HISTORY, Urls.LibraryHistory.entries)
    case OfReader extends HistoryView("User History", Const.NavEntry.USER_HISTORY, Urls.LibraryHistory.ownEntries)

  final case class HistoryState(view: HistoryView, filter: LibraryHistoryFilter):
    def params: List[(String, String)] =
      val who = if view == HistoryView.OfReader then Nil else filter.authors.toList.map(F.WHO -> codeOf(_))
      val span = filter.span.from.map(F.FROM -> _.toInstant.toString) ++ filter.span.to.map(F.TO -> _.toInstant.toString)
      who ++ filter.kinds.toList.map(F.KIND -> _.code) ++ span ++ filter.name.map(F.NAME -> _)

    def urlBefore(position: HistoryPosition): String =
      val before = F.BEFORE -> s"${position.createdAt},${position.entryId}"
      Urls.withQuery(view.entriesUrl(), (params :+ before)*)

    def mayShow(entry: LibraryHistoryEntry): Boolean = view == HistoryView.OfLibrary || entry.author.exists(filter.authors)

    /** The names of the parameters that leave this entry out */
    def hiding(entry: LibraryHistoryEntry): List[String] =
      val at = entry.createdAt.get.atOffset(ZoneOffset.UTC)
      List(
        F.WHO -> (filter.authors.isEmpty || entry.author.exists(filter.authors)),
        F.KIND -> filter.actions(entry.action),
        F.FROM -> filter.span.from.forall(!at.isBefore(_)),
        F.TO -> filter.span.to.forall(at.isBefore),
        F.NAME -> filter.name.forall(text => entry.detail.searchedNames.contains(NameKey.of(text)))
      ).collect { case (name, false) => name }

  final case class PersonChoice(id: String, name: String, note: String)

  final case class HistoryChoices(people: List[PersonChoice], groups: List[HistoryGroup])

  def choicesOf(state: HistoryState): HistoryChoices = state.view match
    case HistoryView.OfLibrary => HistoryChoices(peopleIn(state.filter), HistoryGroup.values.toList)
    case HistoryView.OfReader =>
      val groups = HistoryGroup.values.toList.filter {
        group => group != HistoryGroup.ExternalFolders || isAdmin || group.kinds.exists(state.filter.kinds)
      }
      HistoryChoices(Nil, groups)

  private def peopleIn(filter: LibraryHistoryFilter): List[PersonChoice] =
    val service = App.altitude.service
    val people = service.libraryHistory.people
    val existing = service.user.accountsVisibleTo(RequestContext.getAccount).map((account, _) => account.persistedId).toSet
    val named = people.map {
      account => PersonChoice(account.id, account.name, if existing(account.id) then s"@${account.username}" else "Deleted")
    }
    val unnamed = filter.authors.toList.collect {
      case HistoryAuthor.Account(id) if !people.exists(_.id == id) => PersonChoice(id, "Unknown account", "")
    }
    named ++ unnamed

  def keptFor(view: HistoryView): String =
    val settings = App.altitude.settings.server
    val authors: Set[HistoryAuthor] = view match
      case HistoryView.OfLibrary => Set.empty
      case HistoryView.OfReader => Set(readerAsAuthor)
    val hasExternal = App.altitude.service.libraryHistory.hasExternalEntry(authors)
    HistoryWords.keptFor(settings.libraryHistoryDays, Option.when(hasExternal)(settings.externalFolderHistoryDays))

  private def readerAsAuthor: HistoryAuthor = HistoryAuthor.Account(RequestContext.getAccount.persistedId)

  def codeOf(author: HistoryAuthor): String = author match
    case HistoryAuthor.Account(id) => id
    case HistoryAuthor.Scan => "scan"
    case HistoryAuthor.DailyJob => "daily_job"

  def stateOf(view: HistoryView, query: cask.QueryParams): HistoryState =
    val authors = view match
      case HistoryView.OfLibrary => authorsIn(query)
      case HistoryView.OfReader => Set(readerAsAuthor)
    HistoryState(view, LibraryHistoryFilter(authors, kindsIn(query), spanIn(query), nameIn(query)))

  def firstEntries(state: HistoryState): Html = rendered(state, App.altitude.service.libraryHistory.page(state.filter))

  private def rendered(state: HistoryState, page: LibraryHistoryPage): Html =
    val available = App.altitude.service.undo.available(page.entries.map(_.position.entryId).toSet)
    htmx.html.library_history_entries(
      state,
      page,
      undoable = available.filter((_, change) => mayUndo(change)).keySet,
      mayOpenImports = RequestContext.holds(Permission.Import) && App.altitude.isImportEnabled,
      mayOpenExternalHistory = isAdmin && featuresOff(Some(Feature.Folders)).isEmpty
    )

  private def isAdmin: Boolean = RequestContext.getAccount.accountType == AccountType.Admin

  private def textsIn(query: cask.QueryParams, name: String): Set[String] =
    query.value.getOrElse(name, Nil).filter(_.nonEmpty).toSet

  private def textIn(query: cask.QueryParams, name: String): Option[String] =
    query.value.get(name).flatMap(_.headOption).filter(_.nonEmpty)

  private def authorsIn(query: cask.QueryParams): Set[HistoryAuthor] =
    val named = textsIn(query, F.WHO)
    if named.size > Const.LibraryHistory.MAX_AUTHORS then
      throw ValidationException(s"At most ${Const.LibraryHistory.MAX_AUTHORS} values of ${F.WHO} are read")
    val altitudes = List(HistoryAuthor.Scan, HistoryAuthor.DailyJob)
    named.map(text => altitudes.find(codeOf(_) == text).getOrElse(HistoryAuthor.Account(uuid(text))))

  private def kindsIn(query: cask.QueryParams): Set[HistoryKind] =
    textsIn(query, F.KIND).map {
      code => HistoryGroup.kinds.find(_.code == code).getOrElse(throw ValidationException(s"Unknown ${F.KIND} value"))
    }

  private def spanIn(query: cask.QueryParams): HistorySpan =
    def instant(name: String): Option[OffsetDateTime] =
      textIn(query, name).map(text => timeIn(name, "2024-06-01T10:15:30Z")(OffsetDateTime.parse(text).toInstant))
    val span = HistorySpan(instant(F.FROM), instant(F.TO))
    if span.from.zip(span.to).exists((from, to) => !from.isBefore(to)) then
      throw ValidationException(s"${F.FROM} must be before ${F.TO}")
    span

  private def nameIn(query: cask.QueryParams): Option[String] =
    val name = textIn(query, F.NAME).map(_.trim).filter(_.nonEmpty)
    // PostgreSQL refuses a statement whose text holds a null character
    if name.exists(text => text.length > Const.LibraryHistory.MAX_NAME_LENGTH || text.contains('\u0000')) then
      throw ValidationException(s"${F.NAME} must be a text of at most ${Const.LibraryHistory.MAX_NAME_LENGTH} characters")
    name

  private def positionIn(query: cask.QueryParams): Option[HistoryPosition] =
    textIn(query, F.BEFORE).map {
      _.split(",", 2) match
        case Array(at, id) =>
          val time = timeIn(F.BEFORE, "2024-06-01T10:15:30.123456")(Util.instantOf(LocalDateTime.parse(at)))
          HistoryPosition(time.toLocalDateTime, uuid(id))
        case _ => throw ValidationException(s"${F.BEFORE} must be a time and an ID with a comma between them")
    }

  private def timeIn(name: String, example: String)(read: => Instant): OffsetDateTime =
    try
      val instant = read
      if instant.isBefore(YEAR_ONE) || !instant.isBefore(YEAR_10000) then
        throw ValidationException(s"$name must be in the years 1 to 9999")
      instant.atOffset(ZoneOffset.UTC)
    catch case _: DateTimeException => throw ValidationException(s"$name must be a time, as $example")

class LibraryHistoryController extends BaseController:
  import LibraryHistoryController.*

  @requireLogin()
  @requireAdmin()
  @cask.get(Urls.LibraryHistory.entries.path)
  def entries(repoId: String, query: cask.QueryParams)(using request: Request): Response[String] =
    entriesOf(HistoryView.OfLibrary, query)

  @requireLogin()
  @requireMember()
  @cask.get(Urls.LibraryHistory.ownEntries.path)
  def ownEntries(repoId: String, query: cask.QueryParams)(using request: Request): Response[String] =
    entriesOf(HistoryView.OfReader, query)

  private def entriesOf(view: HistoryView, query: cask.QueryParams): Response[String] =
    answering {
      val history = App.altitude.service.libraryHistory
      val state = stateOf(view, query)
      val page = (positionIn(query), textIn(query, F.ENTRY_ID).map(uuid)) match
        case (Some(_), Some(_)) => throw ValidationException(s"${F.BEFORE} and ${F.ENTRY_ID} are not given together")
        case (before, None) => history.page(state.filter, before)
        case (None, Some(entryId)) =>
          def withEntry(page: LibraryHistoryPage) = Some(page).filter(_.entries.exists(_.position.entryId == entryId))
          withEntry(history.page(state.filter))
            .orElse(withEntry(history.pageThrough(state.filter, entryId)))
            .getOrElse(throw NotFoundException(s"Library history entry [$entryId] is not among those asked for"))
      htmlResponse(rendered(state, page))
    }

  initialize()
