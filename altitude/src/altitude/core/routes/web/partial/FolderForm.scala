package altitude.core.routes.web.partial

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.FolderNamesRefusedException
import altitude.core.NotFoundException
import altitude.core.ParentFolderRefusedException
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Folder
import altitude.core.service.Added

object FolderForm:
  private val NAME = Api.Field.Folder.NAME
  private val PARENT_ID = Api.Field.Folder.PARENT_ID
  private val nameScrubber = DataScrubber(trim = NAME :: Api.Field.Folder.ADDITIONAL_NAMES)

  def scrubbed(form: ujson.Obj): ujson.Obj = nameScrubber.scrub(form)

  def validate(form: ujson.Obj, required: List[String], uuid: List[String] = Nil, names: List[String] = List(NAME)): Unit =
    ApiRequestValidator(
      required = names ++ required,
      maxLengths = names.map(_ -> Api.Constraints.MAX_FOLDER_NAME_LENGTH).toMap,
      minLengths = names.map(_ -> Api.Constraints.MIN_FOLDER_NAME_LENGTH).toMap,
      uuid = uuid
    ).validate(form)

  def nameTaken(refused: DuplicateException): String =
    refused.message.getOrElse(Const.Msg.Err.FOLDER_NAME_EXISTS)

  def added[T](form: ujson.Obj, parentField: String)(add: (String, String) => T): Either[Map[String, String], T] =
    orErrors(parentField, List(NAME)) {
      validate(form, required = List(parentField))
      add(form(NAME).str, form(parentField).str)
    }

  def addedAll(form: ujson.Obj, fromTriage: Boolean): Either[Map[String, String], List[Added[Folder]]] =
    val additional = Api.Field.Folder.ADDITIONAL_NAMES.filter(form.value.get(_).exists(!_.strOpt.contains("")))
    val fields = NAME :: additional

    def asked[T](names: List[String])(ask: (List[String], Option[String]) => T): Either[Map[String, String], T] =
      orErrors(PARENT_ID, names)(ask(names.map(form(_).str), Some(form(PARENT_ID).str)))

    val folders = App.altitude.service.folder
    orErrors(PARENT_ID, fields)(validate(form, required = List(PARENT_ID), names = fields, uuid = List(PARENT_ID))) match
      case Right(_) => asked(fields)(folders.addAll(_, _, fromTriage))
      case Left(errors) if errors.contains(PARENT_ID) => Left(errors)
      case Left(errors) =>
        val others = asked(fields.filterNot(errors.contains))(folders.requireAddable(_, _, fromTriage))
        Left(errors ++ others.left.getOrElse(Map.empty))

  private def orErrors[T](parentField: String, nameFields: List[String])(add: => T): Either[Map[String, String], T] =
    try Right(add)
    catch
      case refused: ValidationException if refused.errors.nonEmpty => Left(refused.errors.toMap)
      case refused: DuplicateException => Left(Map(NAME -> nameTaken(refused)))
      case refused: FolderNamesRefusedException =>
        Left(refused.refusals.map {
          case (place, invalid: ValidationException) => nameFields(place) -> invalid.message
          case (place, taken: DuplicateException) => nameFields(place) -> nameTaken(taken)
        })
      case _: NotFoundException => Left(Map(parentField -> Const.Msg.Err.PARENT_FOLDER_NOT_FOUND))
      case refused: ParentFolderRefusedException => Left(Map(parentField -> refused.msg))

  def adoptedNames(added: List[Added[Folder]]): (String, ujson.Value) =
    Api.Field.ADOPTED_NAMES -> added.filter(_.adopted).map(_.row.name)
