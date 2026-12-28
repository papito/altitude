package altitude.core.routes

import altitude.core.Api
import altitude.core.Const
import altitude.core.FieldConst
import altitude.core.models.Feature
import altitude.core.util.BoundingBox
import altitude.core.util.DateRange
import altitude.core.util.PeopleMatch
import altitude.core.util.SearchQuery
import altitude.core.util.SearchText
import altitude.core.util.TriageSubset

object SearchRequestParser:

  val MAX_IDS = 10
  val MAX_FIELD_VALUES = 50

  private val FIELD_VALUE = "([^:]+):([^:]+)".r

  case class Params(
      view: String = Const.Search.View.DEFAULT,
      folderId: Option[String] = None,
      personId: Option[String] = None,
      albumId: Option[String] = None,
      locationId: Option[String] = None,
      peopleMatch: Option[String] = None,
      fieldValues: Option[String] = None,
      takenFrom: Option[String] = None,
      takenTo: Option[String] = None,
      importedFrom: Option[String] = None,
      importedTo: Option[String] = None,
      subset: Option[String] = None,
      bbox: Option[String] = None,
      triaged: Option[Boolean] = None,
      q: Option[String] = None,
      describe: Option[String] = None):

    def asSpelled: Seq[(String, String)] =
      productElementNames
        .zip(productIterator)
        .collect {
          case (name, Some(value)) => name -> value.toString
          case (name, value: String) => name -> value
        }
        .toSeq

  case class Scope(
      request: Params,
      query: SearchQuery,
      description: Option[String],
      personIds: List[String],
      locationIds: List[String])

  private val searchParameters: Seq[(String, (Params, String) => Either[String, Params])] = Seq(
    Api.Field.Search.VIEW -> ((search, value) => Right(search.copy(view = value))),
    Api.Field.Search.FOLDER_ID -> ((search, value) => Right(search.copy(folderId = Some(value)))),
    Api.Field.Search.PERSON_ID -> ((search, value) => Right(search.copy(personId = Some(value)))),
    Api.Field.Search.ALBUM_ID -> ((search, value) => Right(search.copy(albumId = Some(value)))),
    Api.Field.Search.LOCATION_ID -> ((search, value) => Right(search.copy(locationId = Some(value)))),
    Api.Field.Search.PEOPLE_MATCH -> ((search, value) => Right(search.copy(peopleMatch = Some(value)))),
    Api.Field.Search.FIELD_VALUES -> ((search, value) => Right(search.copy(fieldValues = Some(value)))),
    Api.Field.Search.TAKEN_FROM -> ((search, value) => Right(search.copy(takenFrom = Some(value)))),
    Api.Field.Search.TAKEN_TO -> ((search, value) => Right(search.copy(takenTo = Some(value)))),
    Api.Field.Search.IMPORTED_FROM -> ((search, value) => Right(search.copy(importedFrom = Some(value)))),
    Api.Field.Search.IMPORTED_TO -> ((search, value) => Right(search.copy(importedTo = Some(value)))),
    Api.Field.Search.SUBSET -> ((search, value) => Right(search.copy(subset = Some(value)))),
    Api.Field.Search.BBOX -> ((search, value) => Right(search.copy(bbox = Some(value)))),
    Api.Field.Search.TRIAGED -> (
      (search, value) =>
        value.toBooleanOption
          .map(triaged => search.copy(triaged = Some(triaged)))
          .toRight(s"${Api.Field.Search.TRIAGED} must be true or false")),
    Api.Field.Search.QUERY_TEXT -> ((search, value) => Right(search.copy(q = Some(value)))),
    Api.Field.Search.DESCRIBE -> ((search, value) => Right(search.copy(describe = Some(value))))
  )

  val parameterNames: Seq[String] = searchParameters.map((name, _) => name)

  def paramsNamedBy(valueOf: String => Option[String]): Either[String, Params] =
    searchParameters.foldLeft[Either[String, Params]](Right(Params())) {
      case (read, (name, set)) => read.flatMap(search => valueOf(name).fold(Right(search))(set(search, _)))
    }

  def featuresOf(request: Params): Set[Feature] =
    val named = List(
      request.folderId -> Feature.Folders,
      request.personId -> Feature.People,
      request.albumId -> Feature.Albums,
      request.locationId -> Feature.Locations
    ).collect { case (Some(_), feature) => feature }
    val ofTriage = Option.when(request.view == Const.Search.View.TRIAGE || request.subset.isDefined)(Feature.Triage)
    named.toSet ++ ofTriage ++ request.subset.flatMap(TriageSubset.fromApiValue).flatMap(_.feature)

  def parse(request: Params, layout: Option[String] = None): Either[String, Scope] =
    val view = request.view
    val triaged = request.triaged
    if view == Const.Search.View.TRIAGE && triaged.contains(false) then
      return Left(s"The ${Const.Search.View.TRIAGE} view holds only triaged assets")

    val params: Map[String, Any] = view match
      case Const.Search.View.TRIAGE => SearchQuery.TRIAGE_VIEW
      case Const.Search.View.TRASHBIN =>
        Map(FieldConst.Asset.IS_RECYCLED -> true, FieldConst.Asset.IS_PURGED -> false) ++
          triaged.map(FieldConst.Asset.IS_TRIAGED -> _)
      case _ => SearchQuery.repositoryView(withTriaged = triaged.contains(true))

    val description = request.describe.map(descriptionOf(request, layout, _)) match
      case Some(Left(message)) => return Left(message)
      case Some(Right(description)) => Some(description)
      case None => None

    val text = request.q.filter(SearchText.parse(_).isDefined)
    val isTrash = view == Const.Search.View.TRASHBIN
    if text.isDefined && isTrash then return Left("Search text does not search the trash")

    val personIds = idsOf(request.personId)
    val locationIds = idsOf(request.locationId)
    if personIds.size > MAX_IDS then return Left(s"A search names at most $MAX_IDS people")
    if locationIds.size > MAX_IDS then return Left(s"A search names at most $MAX_IDS Locations")
    val names = personIds.size > 1 || locationIds.size > 1
    if isTrash && names then return Left("Several people or Locations do not search the trash")

    val matched = request.peopleMatch.map(PeopleMatch.fromApiValue) match
      case None => PeopleMatch.All
      case Some(None) => return Left(s"Unknown ${Api.Field.Search.PEOPLE_MATCH} value")
      case Some(Some(found)) => found

    val fieldValues = fieldValuesOf(request) match
      case Left(message) => return Left(message)
      case Right(values) => values
    if isTrash && fieldValues.nonEmpty then return Left("Field values do not search the trash")

    val takenRange =
      DateRange.parse(Api.Field.Search.TAKEN_FROM, request.takenFrom, Api.Field.Search.TAKEN_TO, request.takenTo) match
        case Left(message) => return Left(message)
        case Right(range) => range
    val importedRange =
      DateRange.parse(
        Api.Field.Search.IMPORTED_FROM,
        request.importedFrom,
        Api.Field.Search.IMPORTED_TO,
        request.importedTo) match
        case Left(message) => return Left(message)
        case Right(range) => range
    val dates = takenRange.isDefined || importedRange.isDefined
    if isTrash && dates then return Left("A date range does not search the trash")

    val box =
      try request.bbox.map(BoundingBox.parse)
      catch case ex: IllegalArgumentException => return Left(s"Invalid bbox: ${ex.getMessage}")

    val triageSubset = request.subset.map(TriageSubset.fromApiValue) match
      case None => None
      case Some(None) => return Left(s"Unknown ${Api.Field.Search.SUBSET} value")
      case Some(found) => found

    val places = Seq(text.isDefined, request.folderId.isDefined, personIds.nonEmpty, locationIds.nonEmpty).count(identity)
    if (dates || names || places > 1) && (request.albumId.isDefined || triageSubset.isDefined) then
      return Left("A search by several filters takes no album and no subset")

    Right(
      Scope(
        request = request,
        query = new SearchQuery(
          params = params,
          text = text,
          folderIds = request.folderId.toSet,
          personIds = personIds.toSet,
          peopleMatch = matched,
          albumIds = request.albumId.toSet,
          locationIds = locationIds.toSet,
          fieldValues = fieldValues,
          takenRange = takenRange,
          importedRange = importedRange,
          bbox = box,
          subset = triageSubset
        ),
        description = description,
        personIds = personIds,
        locationIds = locationIds
      ))

  private def descriptionOf(request: Params, layout: Option[String], written: String): Either[String, String] =
    val description = written.strip
    if description.isEmpty then return Left("A description cannot be blank")
    if description.length > Const.Search.MAX_DESCRIPTION_LENGTH then
      return Left(s"A description has at most ${Const.Search.MAX_DESCRIPTION_LENGTH} characters")

    if request.view == Const.Search.View.TRASHBIN then return Left("A description does not search the trash")

    val notTaken = request.copy(
      q = None,
      folderId = None,
      personId = None,
      locationId = None,
      peopleMatch = None,
      fieldValues = None,
      takenFrom = None,
      takenTo = None,
      importedFrom = None,
      importedTo = None,
      triaged = None,
      describe = None
    )
    val refused = notTaken.productElementNames.zip(notTaken.productIterator).collect { case (name, Some(_)) => name }.toList ++
      layout.filter(_ == Const.Search.Layout.MAP).map(layout => s"${Api.Field.Search.LAYOUT}=$layout")
    Either.cond(refused.isEmpty, description, s"A description takes no ${refused.mkString(", ")}")

  private def fieldValuesOf(request: Params): Either[String, Map[String, Set[String]]] =
    val pairs = idsOf(request.fieldValues)
    val picks = pairs.collect { case FIELD_VALUE(fieldId, valueId) => fieldId -> valueId }
    if picks.size < pairs.size then Left(s"${Api.Field.Search.FIELD_VALUES} must be a list of fieldId:valueId pairs")
    else if picks.size > MAX_FIELD_VALUES then Left(s"A search names at most $MAX_FIELD_VALUES Field values")
    else Right(picks.toSet.groupMap(_._1)(_._2))

  private[routes] def idsOf(value: Option[String]): List[String] =
    value.toList.flatMap(_.split(",")).filter(_.nonEmpty).distinct
