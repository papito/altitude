package altitude.core.unit

import altitude.test.TestFocus
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.models.BackupFormat
import altitude.core.models.BackupRun
import altitude.core.models.BackupSchedule
import altitude.core.models.BackupScheduleKind
import altitude.core.models.BackupState
import altitude.core.util.Util

/** When the schedule of the backups starts the next one */
@DoNotDiscover class BackupScheduleTests extends AnyFunSuite with TestFocus {

  test("The next backup is the first scheduled moment after the save and the last run") {

    /**
     * Setup:
     *
     * A daily and a weekly schedule in Berlin's time zone, each with the time it was saved at and maybe a last run, as UTC times.
     *
     * Assertions:
     *
     * The next backup is at the scheduled time of the first day that has it after the save, and after the last run's start and
     * end. If several were missed, it is the first of those, and once a run has started, the next one to come. One that fell due
     * during a run is skipped. There is none when the schedule is off.
     *
     * Edge cases:
     *
     * A time in the hour that a clock change skips comes once, an hour later by the clock, even where that is past midnight. A
     * time in the hour that it repeats comes once, at the first of the two. A last run in the future, as after the clock was set
     * back, does not put off the next. If the save is in the future too, the next goes by the first check of the schedule that
     * finds it so, on both sides of the scheduled time.
     */
    import BackupScheduleKind.*
    val berlin = "Europe/Berlin"
    val saved = "2026-12-01T10:00:00Z"

    final case class Case(
        name: String,
        next: Option[String],
        kind: BackupScheduleKind = Daily,
        time: String = "03:00",
        saved: String = saved,
        run: Option[(String, Option[String])] = None,
        firstCheck: Option[String] = None,
        now: String = "2026-12-23T12:00:00Z",
        zone: String = berlin)
    def ran(start: String, end: String) = Some((start, Some(end)))

    val cases = List(
      Case("daily, just saved", Some("2026-12-02T02:00:00Z")),
      Case("daily, saved before the time of that day", Some("2026-12-01T11:30:00Z"), time = "12:30"),
      Case("weekly", Some("2026-12-06T02:00:00Z"), Weekly),
      Case(
        "weekly, after a run on that day",
        Some("2026-12-13T02:00:00Z"),
        Weekly,
        run = ran("2026-12-06T02:00:10Z", "2026-12-06T02:20:00Z")),
      Case("several missed", Some("2026-12-04T02:00:00Z"), run = ran("2026-12-03T02:00:10Z", "2026-12-03T02:20:00Z")),
      Case("several missed, and one started since", Some("2026-12-24T02:00:00Z"), run = Some(("2026-12-23T11:59:00Z", None))),
      Case("one due during a run", Some("2026-12-24T02:00:00Z"), run = ran("2026-12-23T01:30:00Z", "2026-12-23T04:00:00Z")),
      Case(
        "an hour skipped",
        Some("2026-03-29T01:30:00Z"),
        time = "02:30",
        saved = "2026-03-28T12:00:00Z",
        now = "2026-03-28T12:00:00Z"),
      Case(
        "an hour skipped, after its run",
        Some("2026-03-30T00:30:00Z"),
        time = "02:30",
        saved = "2026-03-28T12:00:00Z",
        run = ran("2026-03-29T01:30:10Z", "2026-03-29T01:31:00Z")
      ),
      Case(
        "an hour skipped at midnight",
        Some("2024-03-31T01:30:00Z"),
        time = "23:30",
        saved = "2024-03-31T01:10:00Z",
        zone = "America/Nuuk"),
      Case("an hour repeated", Some("2026-10-25T00:30:00Z"), time = "02:30", saved = "2026-10-24T12:00:00Z"),
      Case(
        "an hour repeated, after its run",
        Some("2026-10-26T01:30:00Z"),
        time = "02:30",
        saved = "2026-10-24T12:00:00Z",
        run = ran("2026-10-25T00:30:10Z", "2026-10-25T00:31:00Z")
      ),
      Case("a last run in the future", Some("2026-12-02T02:00:00Z"), run = ran("2030-01-01T02:00:00Z", "2030-01-01T02:20:00Z")),
      Case(
        "a save in the future, before the time",
        Some("2026-12-24T02:00:00Z"),
        saved = "2030-01-01T00:00:00Z",
        firstCheck = Some("2026-12-24T01:58:00Z"),
        now = "2026-12-24T01:59:00Z"
      ),
      Case(
        "a save in the future, after the time",
        Some("2026-12-24T02:00:00Z"),
        saved = "2030-01-01T00:00:00Z",
        firstCheck = Some("2026-12-24T01:58:00Z"),
        now = "2026-12-24T02:01:00Z"
      ),
      Case("off", None, Off)
    )

    def clock(instant: String) = Util.utcClockOf(Instant.parse(instant))
    for (one <- cases) withClue(s"${one.name}: ") {
      val state = BackupState(
        destination = Some("/backups"),
        markerId = Some("marker"),
        format = BackupFormat.Incremental,
        leavesOutPreviews = false,
        includesJsonCopy = false,
        schedule = BackupSchedule(one.kind, DayOfWeek.SUNDAY, LocalTime.parse(one.time)),
        keepCount = 7,
        scheduleSavedAt = Some(clock(one.saved)),
        isRestored = false,
        lastRun = one.run.map((start, end) => BackupRun(clock(start), end.map(clock), None, None, None))
      )
      val passedOver = one.firstCheck.map(Instant.parse).flatMap(state.passedOverAt(_, None))
      state.nextRun(Instant.parse(one.now), ZoneId.of(one.zone), passedOver) shouldBe one.next.map(Instant.parse)
    }
  }
}
