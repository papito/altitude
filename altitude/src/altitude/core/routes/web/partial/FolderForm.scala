package altitude.core.routes.web.partial

import altitude.core.Api
import altitude.core.App
import altitude.core.Const
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.FolderNamesRefusedException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator
import altitude.core.models.Folder
import altitude.core.service.Added

/**
 * The name a form gives a folder (`Api.Field.Folder.NAME`), held to one rule wherever it is typed: Add folder, Rename folder and
 * the new folder of a move (`BatchController.move`). Add folder alone takes additional names
 * (`Api.Field.Folder.ADDITIONAL_NAMES`) and holds each to the same rule. Also what an add refuses, as the errors a form shows at
 * its fields, and the folders it says it adopted.
 */
object FolderForm:
  private val NAME = Api.Field.Folder.NAME
  private val PARENT_ID = Api.Field.Folder.PARENT_ID
  // Why an add refuses the parent as no place for a folder: the two refusals of `FolderService.parentOfAdd` that are so worded
  private val NO_PARENT = Set(Const.Msg.Err.PARENT_FOLDER_IN_TRASH, Const.Msg.Err.EXTERNAL_FOLDER_READ_ONLY)
  private val nameScrubber = DataScrubber(trim = NAME :: Api.Field.Folder.ADDITIONAL_NAMES)

  /** The form itself, its names trimmed */
  def scrubbed(form: ujson.Obj): ujson.Obj = nameScrubber.scrub(form)

  /**
   * Refuses a name that is empty or of a length no folder's has, and any other field of `required` that is empty. `names` are the
   * fields of the names: the one, but for Add folder. It counts a name as typed; the folder holds it to the same length as stored
   * (`Validators.validName`).
   */
  def validate(form: ujson.Obj, required: List[String], uuid: List[String] = Nil, names: List[String] = List(NAME)): Unit =
    ApiRequestValidator(
      required = names ++ required,
      maxLengths = names.map(_ -> Api.Constraints.MAX_FOLDER_NAME_LENGTH).toMap,
      minLengths = names.map(_ -> Api.Constraints.MIN_FOLDER_NAME_LENGTH).toMap,
      uuid = uuid
    ).validate(form)

  /**
   * Why a name that a folder there holds is refused; a Triaged folder and an External folder as the holder have words of their
   * own
   */
  def nameTaken(refused: DuplicateException): String =
    refused.message.getOrElse(Const.Msg.Err.FOLDER_NAME_EXISTS)

  /**
   * What `add` answers for the name and the parent of the form, a scrubbed one, whose parent is under `parentField`. Where the
   * add refuses either it is the errors of the form, by field ([[orErrors]]), also of a name refused before the add.
   */
  def added[T](form: ujson.Obj, parentField: String)(add: (String, String) => T): Either[Map[String, String], T] =
    orErrors(parentField, List(NAME)) {
      validate(form, required = List(parentField))
      add(form(NAME).str, form(parentField).str)
    }

  /**
   * Adds the folders the Add folder form names, a scrubbed one, all of them or none (`FolderService.addAll`): the first name,
   * which is required, and the additional ones but those left empty. Where any is refused, or the parent is, it answers the
   * errors of the form, by field. They are of every refused name at once, so the names the form has nothing against are still
   * asked of the service when it has something against another, and the parent with them, by a read that waits for no writer.
   */
  def addedAll(form: ujson.Obj, fromTriage: Boolean): Either[Map[String, String], List[Added[Folder]]] =
    // One that is sent as no text at all is no empty field: it is left in, for `validate` to refuse as it does the first name
    val additional = Api.Field.Folder.ADDITIONAL_NAMES.filter(form.value.get(_).exists(!_.strOpt.contains("")))
    val fields = NAME :: additional

    def asked[T](names: List[String])(ask: (List[String], Option[String]) => T): Either[Map[String, String], T] =
      orErrors(PARENT_ID, names)(ask(names.map(form(_).str), Some(form(PARENT_ID).str)))

    val folders = App.altitude.service.folder
    orErrors(PARENT_ID, fields)(validate(form, required = List(PARENT_ID), names = fields, uuid = List(PARENT_ID))) match
      case Right(_) => asked(fields)(folders.addAll(_, _, fromTriage))
      case Left(errors) if errors.contains(PARENT_ID) => Left(errors)
      case Left(errors) =>
        // Also where the form refuses every name: what is left to ask is the parent, one row
        val others = asked(fields.filterNot(errors.contains))(folders.requireAddable(_, _, fromTriage))
        Left(errors ++ others.left.getOrElse(Map.empty))

  /**
   * What `add` answers, or the errors of the form it refuses, by field: of the names, which it was given in the order of
   * `nameFields`, or of a parent that is no folder of the repository, is in the Trash or is of an External folder. Any other
   * failure is the caller's.
   */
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
      case refused: IllegalOperationException if NO_PARENT.contains(refused.msg) => Left(Map(parentField -> refused.msg))

  /**
   * The field of a success detail that names the Triaged folders an add took into Browse in place of adding some of their names,
   * each as it is stored, not as it was typed; empty when it adopted none
   */
  def adoptedNames(added: List[Added[Folder]]): (String, ujson.Value) =
    Api.Field.ADOPTED_NAMES -> added.filter(_.adopted).map(_.row.name)
