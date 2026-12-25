# Architecture refactor roadmap

`background-task-progress` is built, and so is `background-task-display`, which shows the progress in the footer. Both are in `plans/done/`. Every plan below starts from their code.

**In a row**

1. `import-drop-causes`: the only plan that edits lines of the progress work (`SettleRefreshFlow`), so it goes while that is fresh. Its exhaustiveness flag then covers everything after it.
2. `dialog-form-refusals`: settles `BaseController`, and its group E proves the "class over a case class" pattern that `assets-leave-and-rejoin` also needs.
3. `search-filters-one-value`: adds its one member to `BaseController` after the form plan is done with it.
4. `assets-leave-and-rejoin`: the largest rewrite of `LibraryService`, so it lands after the small drop-cause edits there.
5. `after-a-change`: any position. It is JavaScript only and shares no file with the others. I put it last because the uncommitted results work in the tree touches its area and should land first.

**At the same time**

| Stage | Plans side by side | What they share |
|---|---|---|
| 1 | `import-drop-causes` + `dialog-form-refusals` | `Exceptions.scala` only, 60 lines apart |
| 2 | `search-filters-one-value` + `assets-leave-and-rejoin` | Nothing |
| Any | `after-a-change`, beside any stage | Nothing |

The stages follow the same order as the row. Inside a plan, its groups still go in the plan's own order.

**Pairs to keep apart**

- **Form refusals + search:** `BaseController`, `BatchController`, `PersonServiceTests` and `RouteTableTests`.
- **Drop causes + leave-and-rejoin:** both edit `LibraryService`, far apart, and `Exceptions.scala`.
- **Form refusals + leave-and-rejoin:** both add a class at the same spot of `Exceptions.scala`, and the second leans on the first one's proof.

**What the progress work changed for them**

- **Drop causes:** the refresh queue now counts its assets for a Background task. The plan says how to keep that count right, in its tasks 13 and 16 and in its **Risks**.
- **Form refusals, search:** nothing but a rebase. `BaseController` has a new member, `feedSocket`, directly above `dialogFormValidationResponse`, and `RouteTableTests` has a new `Access`, `MemberInRoute`, with a row for the progress feed.
- **Leave-and-rejoin:** nothing. The purge's Background task starts where assets are marked for purging, which that plan leaves alone.
- **After a change:** no shared code. The page now knows when an Import or a refresh has ended, and `afterChange` would suit a caller that acts on it (that plan's **Out of scope**).

With the progress plan's four groups merged, staging whole plans this way takes about 7 merge rounds, against about 16 for a strict row. It is the simplest to run: no stage has two plans editing the same lines.
