package altitude.core.routes

import java.time.LocalTime

import altitude.core.Api
import altitude.core.Const
import altitude.core.ValidationException
import altitude.core.models.CaptureDateSource
import altitude.core.util.CaptureDate
import altitude.core.util.DateRange
import altitude.core.util.Util

object DateTakenForm:

  def takenIn(form: ujson.Obj): CaptureDate =
    val refused = ValidationException()

    def entered[T](field: String, error: String)(parse: String => Option[T]): Option[T] =
      form.value.get(field).filterNot(_.strOpt.exists(_.isBlank)).flatMap {
        value =>
          val parsed = value.strOpt.flatMap(parse)
          if parsed.isEmpty then refused.errors += field -> error
          parsed
      }

    val date = entered(Api.Field.TAKEN_DATE, Const.Msg.Err.DATE_INVALID)(DateRange.parseDay)
    val time = entered(Api.Field.TAKEN_TIME, Const.Msg.Err.TIME_INVALID)(Util.parseHourAndMinute)
    if date.isEmpty then refused.errors.getOrElseUpdate(Api.Field.TAKEN_DATE, Const.Msg.Err.VALUE_REQUIRED)
    refused.trigger()

    CaptureDate(
      date.get.atTime(time.getOrElse(LocalTime.MIDNIGHT)),
      if time.isDefined then CaptureDateSource.Manual else CaptureDateSource.ManualDateOnly)
