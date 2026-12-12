package altitude.core.routes.web.partial

import altitude.core.Api
import altitude.core.Const
import altitude.core.DataScrubber
import altitude.core.DuplicateException
import altitude.core.IllegalOperationException
import altitude.core.NotFoundException
import altitude.core.ValidationException
import altitude.core.Validators.ApiRequestValidator

/**
 * The name a form gives a folder (`Api.Field.Folder.NAME`), held to one rule wherever it is typed: Add folder, Rename folder and
 * the new folder of a move (`BatchController.move`). Also what an add refuses, as the errors a form shows at its fields.
 */
object FolderForm:
  private val NAME = Api.Field.Folder.NAME
  private val nameScrubber = DataScrubber(trim = List(NAME))

  /** The form itself, its name trimmed */
  def scrubbed(form: ujson.Obj): ujson.Obj = nameScrubber.scrub(form)

  /**
   * Refuses a name that is empty or of a length no folder's has, and any other field of `required` that is empty. It counts the
   * name as typed; the folder holds it to the same length as stored (`Validators.validName`).
   */
  def validate(form: ujson.Obj, required: List[String], uuid: List[String] = Nil): Unit =
    ApiRequestValidator(
      required = NAME :: required,
      maxLengths = Map(NAME -> Api.Constraints.MAX_FOLDER_NAME_LENGTH),
      minLengths = Map(NAME -> Api.Constraints.MIN_FOLDER_NAME_LENGTH),
      uuid = uuid
    ).validate(form)

  /** Why a name that a folder there holds is refused; the holder being a Triaged folder has words of its own */
  def nameTaken(refused: DuplicateException): String =
    refused.message.getOrElse("Folder name already exists at this level")

  /**
   * What `add` answers for the name and the parent of the form, a scrubbed one, whose parent is under `parentField`. Where the
   * add refuses either it is the errors of the form, by field: of the name, also one refused before the add, or of a parent that
   * is no folder of the repository or is in the Trash. Any other failure is the caller's.
   */
  def added[T](form: ujson.Obj, parentField: String)(add: (String, String) => T): Either[Map[String, String], T] =
    try
      validate(form, required = List(parentField))
      Right(add(form(NAME).str, form(parentField).str))
    catch
      case refused: ValidationException if refused.errors.nonEmpty => Left(refused.errors.toMap)
      case refused: DuplicateException => Left(Map(NAME -> nameTaken(refused)))
      case _: NotFoundException => Left(Map(parentField -> Const.Msg.Err.PARENT_FOLDER_NOT_FOUND))
      case refused: IllegalOperationException if refused.msg == Const.Msg.Err.PARENT_FOLDER_IN_TRASH =>
        Left(Map(parentField -> refused.msg))
