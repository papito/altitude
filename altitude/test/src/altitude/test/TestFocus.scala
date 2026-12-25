package altitude.test

import org.scalatest.Tag

trait TestFocus {

  /**
   * Tags the tests to run alone: `test("work in progress", Focused) { ... }`, then `make test-focused` for every bundle or
   * `make test-focused-sqlite` (or `-psql`, `-unit`, `-controllers`, `-object-store`) for one. A name filter (`-z`) does not
   * reach the suites a bundle nests.
   */
  object Focused extends Tag("focused")

  /**
   * Tags a test that does not pass every time or on every system, with a comment that says why. Only `make test-flaky` runs it,
   * or `make test-focused` if it is tagged [[Focused]] too.
   */
  object Flaky extends Tag("flaky")

  /** Tags a test that takes too long for the jars workflow, which skips it. The make targets run it. */
  object SkipCi extends Tag("skipci")
}
