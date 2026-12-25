package altitude.core.models

/** What a step tells users. It names no table, path or Library. */
final case class StepMessage(title: String, detail: Option[String] = None)
