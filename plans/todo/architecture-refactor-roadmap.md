# Architecture refactor roadmap

**In a row**

1. `background-task-progress`: first, as you set it.
2. `import-drop-causes`: the only plan that edits the progress plan's lines (`SettleRefreshFlow`), so it goes while that is fresh. Its exhaustiveness flag then covers everything after it.
3. `dialog-form-refusals`: settles `BaseController`, and its group E proves the "class over a case class" pattern that `assets-leave-and-rejoin` also needs.
4. `search-filters-one-value`: adds its one member to `BaseController` after the form plan is done with it.
5. `assets-leave-and-rejoin`: the largest rewrite of `LibraryService`, so it lands after the small drop-cause edits there.
6. `after-a-change`: any position. It is JavaScript only and shares no file with the others. I put it last because the uncommitted results work in the tree touches its area and should land first.

**At the same time**

| Stage | Plans side by side | What they share |
|---|---|---|
| 1 | `background-task-progress` | — |
| 2 | `import-drop-causes` + `dialog-form-refusals` | `Exceptions.scala` only, 60 lines apart |
| 3 | `search-filters-one-value` + `assets-leave-and-rejoin` | Nothing |
| Any | `after-a-change`, beside any stage | Nothing |

The stages follow the same order as the row. Inside a plan, its groups still go in the plan's own order.

**Pairs to keep apart**

- **Progress + drop causes:** the same lines of `SettleRefreshFlow`, and the same small file `ExternalRefreshes`.
- **Form refusals + search:** `BaseController`, `BatchController`, `PersonServiceTests` and `RouteTableTests`.
- **Drop causes + leave-and-rejoin:** both edit `LibraryService`, far apart, and `Exceptions.scala`.
- **Form refusals + leave-and-rejoin:** both add a class at the same spot of `Exceptions.scala`, and the second leans on the first one's proof.

Staging whole plans this way takes about 11 merge rounds, against 8 for the group-level graph and about 20 for a strict row. It is the simplest to run: no stage has two plans editing the same lines.
