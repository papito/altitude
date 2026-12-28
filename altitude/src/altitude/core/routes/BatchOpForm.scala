package altitude.core.routes

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

import scala.util.Try

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.IllegalOperationException
import altitude.core.ValidationException
import altitude.core.models.BatchCounts
import altitude.core.models.Feature
import altitude.core.models.PurgeBound
import altitude.core.routes.SearchRequestParser.Scope
import altitude.core.routes.decorators.requireFeatures
import altitude.core.util.BatchOp
import altitude.core.util.SearchQuery

object BatchOpForm:

  sealed trait Subject:
    def fields: Seq[(String, String)]
    def exceptIds: Set[String]
    def reachesTriaged: Boolean

  case class PickedAssets(assetIds: Set[String], beside: Seq[(String, String)] = Nil, reachesTriaged: Boolean = false)
    extends Subject:

    def fields: Seq[(String, String)] = (Api.Field.ASSET_IDS -> assetIds.mkString(",")) +: beside

    def exceptIds: Set[String] = Set.empty

    def counted(op: BatchOp, targetId: Option[String] = None): CountedSubject =
      CountedSubject(this, App.altitude.service.librarySearch.countPicked(op, assetIds, targetId))

  case class WholeSearch(exceptIds: Set[String], scope: Scope) extends Subject:

    def fields: Seq[(String, String)] = scope.request.asSpelled

    def query: SearchQuery = scope.query.withExceptIds(exceptIds)

    def refuseDescription(): Unit =
      if scope.description.isDefined then throw IllegalOperationException(Const.Msg.Err.WHOLE_SEARCH_DESCRIBED)

    def counted(op: BatchOp): CountedSubject = CountedSubject(this, App.altitude.service.librarySearch.countFor(op, query))

    def reachesTriaged: Boolean = !scope.query.params.get(FieldConst.Asset.IS_TRIAGED).contains(false)

  case class CountedSubject(subject: Subject, count: Int, external: Int = 0, hidden: Int = 0)

  object CountedSubject:
    def apply(subject: Subject, counts: BatchCounts): CountedSubject =
      CountedSubject(subject, counts.taken, counts.external, counts.hidden)

  def statesCount(form: ujson.Obj): Boolean = form.value.contains(Api.Field.IS_COUNTED)

  private val VIEWS = Set(Const.Search.View.DEFAULT, Const.Search.View.TRIAGE, Const.Search.View.TRASHBIN)

  def wholeSearch(form: ujson.Obj, op: BatchOp, refuseOff: Iterable[Feature] => Unit = requireFeatures): WholeSearch =
    if form.value.contains(Api.Field.ASSET_IDS) then throw pickedBesideASearch

    val view = textOf(form, Api.Field.Search.VIEW)
      .filter(VIEWS.contains)
      .getOrElse(throw ValidationException(s"${Api.Field.Search.VIEW} must be one of ${VIEWS.mkString(", ")}"))

    if !op.actsIn(view) then throw ValidationException(s"${op.apiValue} does not act in the $view view")

    def refusal(message: String) = throw ValidationException(message)
    val params = SearchRequestParser
      .paramsNamedBy {
        name => Option.unless(name == Api.Field.Search.TRIAGED && view == Const.Search.View.TRIAGE)(name).flatMap(textOf(form, _))
      }
      .fold(refusal, identity)
    List(
      Api.Field.Search.PERSON_ID -> params.personId,
      Api.Field.Search.LOCATION_ID -> params.locationId,
      Api.Field.Search.FIELD_VALUES -> params.fieldValues
    ).foreach {
      (name, ids) =>
        if ids.isDefined && SearchRequestParser.idsOf(ids).isEmpty then throw ValidationException(s"$name must name an ID")
    }

    refuseOff(SearchRequestParser.featuresOf(params))

    WholeSearch(
      exceptIds = textOf(form, Api.Field.EXCEPT_IDS).map(BaseController.uuidsIn(_, Api.Field.EXCEPT_IDS)).getOrElse(Set.empty),
      scope = SearchRequestParser.parse(params).fold(refusal, identity)
    )

  def namesPickedAssets(form: ujson.Obj, op: BatchOp): Boolean =
    val picked = form.value.contains(Api.Field.ASSET_IDS)
    val ofSearch = List(Api.Field.EXCEPT_IDS, Api.Field.TARGET_ID) ++ SearchRequestParser.parameterNames
    if picked && ofSearch.filterNot(fieldsBesidePickedAssets(op)).exists(form.value.contains) then throw pickedBesideASearch
    picked

  private def fieldsBesidePickedAssets(op: BatchOp): Set[String] = op match
    case BatchOp.Move => Set(Api.Field.TARGET_ID, Api.Field.Search.VIEW, Api.Field.Search.TRIAGED)
    case BatchOp.AddToLocation => Set(Api.Field.TARGET_ID, Api.Field.Search.TRIAGED)
    case BatchOp.AddToAlbum | BatchOp.RemoveFromAlbum | BatchOp.RemoveFromLocation => Set(Api.Field.TARGET_ID)
    case _ => Set.empty

  def fieldsOf(bound: PurgeBound): Seq[(String, String)] =
    Seq(Api.Field.CONFIRMED_DIGEST -> bound.digest, Api.Field.RECYCLED_UP_TO -> bound.recycledUpTo.toString)

  def purgeBound(form: ujson.Obj): PurgeBound =
    PurgeBound(
      digest = requiredIn(form, Api.Field.CONFIRMED_DIGEST)(text => Option.when(text.matches("[0-9a-f]{64}"))(text)),
      recycledUpTo = dateIn(form, Api.Field.RECYCLED_UP_TO)
    )

  def dateShift(form: ujson.Obj): Long =
    val minutes = ChronoUnit.MINUTES.between(dateIn(form, Api.Field.SHIFT_FROM), dateIn(form, Api.Field.SHIFT_TO))
    if minutes == 0 then throw ValidationException(s"${Api.Field.SHIFT_FROM} and ${Api.Field.SHIFT_TO} are the same")
    minutes

  private def dateIn(form: ujson.Obj, name: String): LocalDateTime =
    requiredIn(form, name)(text => Try(LocalDateTime.parse(text)).toOption.filter(at => at.getYear > 0 && at.getYear <= 9999))

  private def requiredIn[T](form: ujson.Obj, name: String)(parse: String => Option[T]): T =
    textOf(form, name).flatMap(parse).getOrElse(throw ValidationException(s"$name is missing or malformed"))

  private def textOf(form: ujson.Obj, name: String): Option[String] =
    form.value.get(name).map(_.strOpt.getOrElse(throw ValidationException(s"$name must be text")))

  private def pickedBesideASearch: ValidationException =
    ValidationException(s"${Api.Field.ASSET_IDS} and a search cannot be sent together")
