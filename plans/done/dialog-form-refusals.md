# Centralize dialog form error responses

## Goals

- One `BaseController` operation re-renders a dialog form in place after submission returns field errors. Today 17
  handlers in 12 controllers build that response in three styles.
- Its rules are decided once: which refusal belongs to a field, where a duplicate name and a missing row are shown, how
  a form names a field that the `service/` layer names, the doctype, the retarget headers and the log line.
- Normal submissions keep the same messages, field placement, and focus behavior (`docs/ui/dialogs.md`).
- The forms with rules of their own keep them: Setup, Add folder, Restore External folder, Purge now.

## In plain words

When a small form such as Rename album is refused, it should come back with what was typed and the reason beside the
field. Today 17 pieces of code each do that in their own way.

This plan moves 15 handlers to `submitting` while preserving the existing form behavior for normal submissions.

```text
Save is pressed
     │
     ▼
Did it work? ── yes ─▶ the dialog closes and the page updates
     │ no
     ▼
Why not?
 ├─ a field is wrong ──────▶ the same form, the reason at that field
 ├─ the name is taken ─────▶ the same form, the reason at the name
 ├─ the thing is gone, or ─▶ at a field if the form names one,
 │  the action is refused    otherwise a plain error message
 └─ anything else ─────────▶ a plain error message
```

## Where this comes from

Controllers duplicate the code that maps exceptions to fields and re-renders the form. `BaseController.answering`
already handles plain-text errors. Paths are under `altitude/src/altitude/core/routes/`, with controllers in
`web/partial/`.

- Seventeen handlers catch `ValidationException` and re-render the form. Six leave exceptions carrying only a message
  to `answering`. Seven re-render the form without displaying that message, including three in `AlbumActionController`
  and one each in the Location, folder, Settings and People controllers. Four show it at their single field.
- `dialogFormValidationResponse` and `dialogOutcomeResponse` take a `String`, so 21 callers write `"<!doctype html>" +`
  themselves. 22 more prefixes are written by hand, 18 of them in a `BaseController` that could call `htmlResponse`.
- `answering` lets a `DuplicateException` out (`docs/requests-and-access.md`: "left to the route"). `BaseService.add`
  and `updateById` raise it for a violation of any unique index. Every form that can encounter a `DuplicateException`
  already handles it at the route. `AlbumActionController` writes the same handler three times.
- Error keys. `AlbumService`, `FolderService`, `LocationService`, `PersonService` and `ShortcutService` already key by
  the form's name (`Api.Field`). `UserService`, `Repository.validName`, `WatchFolderService` and `ExternalFolderService`
  key by `FieldConst`, and three maps translate (`FIELD_OF_ERROR`, `DIALOG_FIELD_OF_ERROR`, `INPUT_OF_ERROR`), mostly a
  name to itself. Three more places translate inline, and `UserService.changeOwnPassword` takes the form's names.
- Refusals told apart by their text: five in `ExternalFolderController`, one in `FolderForm` (`NO_PARENT`), three in
  `WatchFolderService`. `LocationActionController.addPicked` also rewords a field error by comparing its text.

The table shows how each form responds today. **F** means the form re-renders with an error at a field. **F∅** means
the response replaces the form without displaying the validation error. A number is the plain-text status from
`answering`. — marks a case the write does not raise. † marks an outcome absent from the guides, comments, and tests.

| Form | Field error | Message alone | Duplicate name | Row gone | Refused operation |
|---|---|---|---|---|---|
| Add album; Add category | F | F∅ † | F name | — | — |
| Rename album | F; a bad hidden ID: F∅ † | F∅ † | F name | 404 | — |
| Add to album | F | F∅ † | F name | F album (a) | 409 |
| Rename folder | F; a bad hidden ID: F∅ † | F∅ † | F name | 404 | 409 (b) |
| Add folder; a move's new folder | F | 400 | F name, each of several | F parent | the parent's, by its text: F parent; else 409 |
| Add location | F | F∅ † | F name | F Category | F Category (c) |
| Rename location or category | F; a bad ID: 400 (d) | F∅ † | F name | 404; in the write: F∅ † | — |
| Move location; Add to location | F | F∅ † | — | F its select | F its select (c) |
| Rename person | F | F name (e) | merge offer, else F name | 404 | — |
| New library | F | F name | F name | — | F name (f) |
| Add User; Edit account | F, keys translated | 400 | — | 404 | 409 |
| Set password; Change shortcut | F | F | — | 404 | — |
| Change password | F, by names it passes down | 400 | — | 404 | — |
| Settings; Library overrides | F | F∅ † | — | — | — |
| Watch folder form; External folder form | F, keys translated | 400 | — | 404 (g) | 409 |
| Restore External folder | the confirmation again, each reason | 400 | — | 404 | the confirmation again; purged: History |
| Purge now; a Removal hold's decisions | 400 | 400 | — | 404 | the dialog again with a notice |
| Setup (a page, no dialog) | its form, every error at once | — | — | — | 400 |

Deliberate, and recorded: (a) `respondToAdd`'s comment; (b) the route's comment and `FolderActionControllerTests`;
(c) `LocationActionController.submit`'s comment and its suite's edge cases (the refusal's words carry an ID, but only
a request that no page sends gets them); (d) `withLocation`'s comment; (e) a reserved name, the one message-only
refusal a page reaches; (f) the grant limit, by comment and test; (g) `WatchFolderController.htmxAdd`'s comment. Only
the guard shows that a 400 behind it is deliberate: no comment says why.

In the † cases, the response replaces the form without displaying the validation error. Normal page requests reach none
of these cases today. Request validators intercept inputs that would trigger message-only errors in the `Album`,
`Folder`, and `Location` constructors. For a reserved name, the route displays the message from `PersonService.validName`
at the name field. Pages send valid UUIDs for hidden IDs.

## Decisions

| # | Question | Decision |
|---|---|---|
| D1 | The operation's shape, name and place | `BaseController.submitting(again, fieldOf, taken, refusedAt)(write)`, run inside `answering` |
| D2 | One operation or two | One. `taken`, for a form with a name, is optional |
| D3 | An error with a message and no field | Let `answering` return a plain-text 400. `PersonService` attributes reserved-name errors to the name field. |
| D4 | An error in a hidden field | Validate the hidden ID with `uuidOf` before calling `submitting`. A missing or malformed ID returns HTTP 400. |
| D5 | `DuplicateException` | Stays the route's. A form places it with `taken`. `answering` does not change |
| D6 | A missing row, a refused operation | Plain refusals, unless the form names a field for them (`refusedAt`) |
| D7 | The translation of field names | Data of the route (`fieldOf`), applied by `submitting`. `changeOwnPassword` loses its two field arguments. The three maps keep their names and places |
| D8 | The doctype | `dialogFormValidationResponse` and `dialogOutcomeResponse` take `Html` and write it (21 prefixes go). 18 more hand-built answers go in group F. 4 in plain `cask.Routes` pages stay |
| D9 | Which handlers convert | 15 convert. `FolderForm.orErrors` and `ExternalFolderController.htmxRestore` stay |
| D10 | Does normal form behavior change? | Normal submissions keep their messages, field placement, and focus. **Risks** lists changes for unusual requests or races. |
| D11 | Refusals told apart by text | The parent's in `FolderForm` becomes a type. The other eight stay as they are |
| D12 | Tests | Four unit tests of `submitting`. The controller suites stay as the proof of each form's wiring and rules; one test of mechanics alone goes |
| D13 | The log line | One DEBUG line in `submitting`, on the controller's logger, the field names through `Util.printable` |
| D14 | The two triage items; the pending dialog check; the browser's contract | Out, and unchanged (**Out of scope**) |

## The deepened module

**Interface.** One method of `BaseController`, beside `answering` and run inside it, once the body is read:

```scala
def submitting(
    again: Map[String, String] => Html,        // the form, with the values sent and these errors by field
    fieldOf: Map[String, String] = Map.empty,  // maps service error keys to the corresponding input names
    taken: Option[(String, String)] = None,    // the name field and a fallback message for a duplicate
    refusedAt: Option[String] = None           // the field for a missing record or a rejected operation
)(write: => Response[String]): Response[String]

def dialogFormValidationResponse(payload: Html): Response[String]
def dialogOutcomeResponse(payload: Html, detail: ujson.Obj): Response[String]
```

| `write` raises | `submitting` answers |
|---|---|
| nothing | what `write` answers |
| `ValidationException` with field errors | the form again, each error at `fieldOf` of its key, or at its key |
| `ValidationException` with a message alone | let `answering` return the error |
| `DuplicateException`, and `taken` is given | the form again, at the name's field: the refusal's own words, else `taken`'s |
| `NotFoundException` or `IllegalOperationException`, and `refusedAt` is given | the form again, at that field: `userMessage`, or the refusal's words |
| anything else | propagate the exception to `answering` or the route |

Call `submitting` inside `answering` after validating hidden IDs and other inputs the user cannot fix in the dialog.
If `again` reads the database and fails, `answering` handles the exception.

`submitting` maps error keys to form fields and prefers a duplicate exception's own message over the form's fallback.
Use `NotFoundException.userMessage` when displaying a missing-record error. The response includes the doctype,
`HX-Retarget: this`, and `HX-Reswap: outerHTML settle:0` so the browser can replace the form. Log the field names at DEBUG.
Unit tests call the method directly because every dependency runs in process.

**With the callers.** The template and the values (`again`). Which field a name, a missing row and a refused operation
belong to, as data. What a success answers. A check before the write, thrown inside `write` as a field error. A rule of
their own, kept in their own `write`, as Rename person's merge offer is.

## Changes

### A. The operation (M)

1. **`BaseController.dialogFormValidationResponse` and `dialogOutcomeResponse` take `Html`** and write the doctype by
   calling `htmlResponse` with their headers. Their 22 call sites, in 12 controllers of `web/partial/`, drop the 21
   `"<!doctype html>" +` prefixes; the `again` of `ExternalFolderController.htmxPurgeNow` answers `Html`. A refactor:
   the whole controller bundle stays green as it is.
2. **Tests first, `BaseControllerTests`**: the four tests of **Tests**, each as `answering { submitting(…) { … } }` with
   an `again` that writes out the errors it is given. They do not compile until task 3.
3. **`BaseController.submitting`**, as **The deepened module** has it, with one DEBUG line that names the refused fields
   through `Util.printable`. It names no `Api.Field`, and keeps the parameter names above (**Risks**).
4. **Guides.** `docs/requests-and-access.md`: the `routes/web/partial/` row of **Route Layout** names the two response
   functions beside `htmlResponse`; **Refusals and their statuses** gains `submitting` with its table, the rule of D4,
   and one sentence on keys (a `service/` class names a refused field by `FieldConst`, or by `Api.Field` where every
   form shares the name; a form that calls it otherwise gives `fieldOf`); the table's last row adds that a form places a
   `DuplicateException` with `taken`. `docs/ui/dialogs.md`, **Adding a dialog**, step 6: its first sentence becomes "the
   route runs its write in `BaseController.submitting`, which re-renders the same form in place with the submitted
   values and field errors", citing that section. The rest of the step stays.

Run `make test-unit` and `make test-controllers`. No group changes a message: `docs/ui/user-facing-messages.md` stays.

### B. The explorer's forms (M)

5. **Tests first**, one in `AlbumActionControllerTests` and one in `FolderActionControllerTests`. Verify that a rename
   with a missing or malformed ID returns plain-text 400 and leaves the row unchanged, as the Location test already
   does. Today both routes return the form with no visible error.
6. **`AlbumActionController`**: `htmxAddAlbum`, `htmxRenameAlbum` and the two adds of `htmxAddAssets` run in
   `submitting` with one `taken`, a private value of `Api.Field.Album.NAME` and "Album already exists", written once.
   The two adds also give their album field as `refusedAt`. `respondToAdd` and the two local
   `responseWithValidationErrors` go. `htmxRenameAlbum` reads its ID with `uuidOf(json, Api.Field.ID)` before
   `submitting`, and its validator no longer names the ID.
7. **`FolderActionController.htmxRenameFolder`**: the same, with `taken` of `Api.Field.Folder.NAME` and
   `Const.Msg.Err.FOLDER_NAME_EXISTS`, which is what `FolderForm.nameTaken` says, and the ID read first.
   `htmxAddFolder` keeps `FolderForm.addedAll`.
8. **`LocationActionController`**: `respond` becomes one call of `submitting`, with `taken` for the name and
   `refusedAt` for its `operationField`, now an `Option`. `add` and `move` give the Category's field, the two adds of
   `addAssets` their Location's, and `addCategory` and `rename` none: a refusal keyed `id` showed nothing. `invalid`
   goes. `withLocation` goes too, since its catch would answer a message-only refusal of the write as an invalid ID.
   Each route reads its Location with `getById(uuid(id))` inside `answering` and before `submitting`, the body's ID
   still by `Api.Field.ID`; `delete` and the three dialog reads gain `answering`.

Stay green: the three suites of these controllers except the test that **Tests** deletes, among them "Missing or
malformed action IDs return 400…" and "Explorer routes return 409 for writes to External folders…";
`BatchControllerTests`; `RouteTableTests`. No guide changes. Run `make test-controllers`.

### C. Accounts, Libraries, shortcuts and Settings (M)

9. **Test first**, `AccountManagementTests`, "Changing your password requires the current password and invalidates
   existing tokens": the calls pass no field names, and the two refusals are keyed `FieldConst.User.CURRENT_PASSWORD`
   and `FieldConst.User.PASSWORD`.
10. **`FieldConst.User.CURRENT_PASSWORD`**, beside `PASSWORD`, a key with no column. **`UserService.changeOwnPassword`**
    loses `currentField` and `newField`, and keys its refusals by those two, as `setPassword` keys its own.
11. **`OwnPasswordController.htmxChange`** runs in `submitting`. Its `fieldOf` maps the two service error keys to
    `Api.Field.User.CURRENT_PASSWORD` and `NEW_PASSWORD`. The mismatch is thrown in `write`, as now.
12. **`UserActionController`**: `submitted` becomes `submitting` with `fieldOf = FIELD_OF_ERROR`; its own two checks
    raise their errors, with those of `users.fieldErrors`, inside `write` (`trigger()`). `htmxSetPassword` runs in
    `submitting`, and its template, which has one place for a reason, gets `errors.values.mkString(" ")`.
13. **`LibraryActionController.htmxNewLibrary`**: `fieldOf` of `FieldConst.Repository.NAME` to
    `Api.Field.Library.NAME`, `taken` of that field and `LIBRARY_NAME_TAKEN` with the name, and `refusedAt` the same
    field, with the comment of the grant limit beside it.
14. **`ShortcutController.htmxChange`**, as `htmxSetPassword`. **`SettingsFormController.saveAndAnswer`**: its type
    check, save and answer are the `write`.

Stay green: `UsersControllerTests`, `LibraryActionControllerTests`, `ShortcutControllerTests`,
`SettingsControllerTests`, `RouteTableTests`. No guide changes. Run task 9's test with `make test-focused-sqlite`, then
`make test-controllers`.

### D. Rename person, Watch folders and External folders (S)

15. **Test first**, `PersonServiceTests`, "Names in the reserved format for unnamed people are refused": the refusal
    also carries its message as the error of `Api.Field.Person.NAME`, as a name of a wrong length does.
16. **`PersonService.validName`** raises the reserved name so. Its message stays, so the Face corrections of
    `AssetActionController` answer as before.
17. **`PeopleActionController.renamePersonInDialog`** runs in `submitting` with `taken` of the name's field and
    `PERSON_NAME_ALREADY_EXISTS`. Its `write` keeps the route's own rule: a duplicate whose live holder is found answers
    the dialog with the merge offer through `dialogFormValidationResponse`. Rethrow duplicate exceptions that the route
    cannot turn into a merge offer. Remove `RenameRefusal` and `renamePerson`.
18. **`WatchFolderController.saving`** becomes `submitting` with `fieldOf = DIALOG_FIELD_OF_ERROR`, the missing
    destination thrown inside `write`. **`ExternalFolderController.saving`** is inlined as `submitting` with
    `fieldOf = INPUT_OF_ERROR`. `BaseController.invalid` loses `private`, for the checks that throw one field error.

Stay green: `PeopleActionControllerTests` ("A duplicate Person name offers to merge…"), `AssetActionControllerTests`,
`WatchFolderControllerTests`, `ExternalFolderControllerTests`, `RouteTableTests`. No guide changes. Run task 15's test
with `make test-focused-sqlite`, then `make test-controllers`.

### E. A typed exception for rejected parent folders (S)

19. **`Exceptions.scala`**: Represent a rejected parent-folder choice with `ParentFolderRefusedException`, a subclass of
    `IllegalOperationException`. Use a regular class because Scala disallows case-class inheritance. Raise it for both
    rejections in `FolderService.parentOfAdd`.
    **`FolderForm.orErrors`** matches the type, and `NO_PARENT` goes. Outside `FolderForm` it is still a 409.

A refactor. Stay green: `FolderServiceTests`, `LibraryServiceTests`, `FolderActionControllerTests` ("Adding a folder
under a folder in Trash re-renders the form with an error"), `BatchControllerTests`. No guide changes. Run
`make test-sqlite` and `make test-controllers`.

### F. Replace manually assembled HTML responses (S)

20. The 18 answers built as `"<!doctype html>" + …` with a bare 200 in controllers that are `BaseController`s become
    `htmlResponse(…)`: `AlbumActionController` (3), `PeopleActionController` (5), `AssetActionController` (2), and one
    each in `FolderActionController`, `NavController`, `TrashActionController`, `ViewSettingsActionController`,
    `SetupFormController`, `ImportController`, `UsersController` and `StyleGuideController`. Preserve the exact response
    bodies. Run `make test-controllers`.

### G. Verification

21. `make lint`, then `make test`. A browser pass of one refused form in each place: a popover dialog (Rename album, a
    taken name), the general modal (Add location, no pin), a form of several fields (Add User) and the Settings page.
    Each form preserves the submitted values, displays errors next to the relevant inputs, and focuses the first invalid
    field.

## Tests

- **Exists.** `BaseControllerTests` proves `answering` with no server. Each controller suite proves its own forms.
- **New, unit, `BaseControllerTests`** (task 2), through the interface:
  1. Field errors return HTTP 200 with the doctype and both htmx headers. The form replaces itself, displays both the
     translated error and the error keyed directly by the input name, and emits no success detail.
  2. A refusal with a message and no field is a plain-text 400, and the form is not drawn.
  3. A duplicate name is shown at the form's name field, in the refusal's words or else the form's. Edge: with no
     `taken` the exception leaves `submitting`.
  4. Show missing-record and rejected-operation errors at the field configured by `refusedAt`. Use the exception's
     `userMessage` for the missing record. With no `refusedAt`, `answering` returns 404 or 409. A `ForbiddenException`
     returns 403 either way.
- **New, controller** (task 5): the two renames with a bad ID. **Changed** (tasks 9, 15): two integration tests.
- **Deleted**: `FolderActionControllerTests`, "Rename folder validation error replaces the dialog form in place". It
  proves the mechanics alone. The test after it proves that the rename form comes back, and test 1 the rest.
- **Kept**: every other controller test. Each proves which template, values and field a route gives, or a rule of the
  route: a taken name's words, the merge offer, the grant limit, a 404, a 409. No new test asserts the app's copy.

## Risks

- **`RouteTableTests` reads names, not types.** It resolves a bare name to every member of that name in
  `BaseController`, the controller and every object under `routes/`, and collects the ID-shaped `Api.Field` values it
  finds. So `submitting` names no field. The three maps keep three names: under one name, each route would be handed
  the others' `destFolderId` and `libraryIds`. A new member or parameter is checked against the names under `routes/`.
- **Changes that no page reaches.** A rename of an album or a folder with a bad hidden ID is a 400, not a silent form.
  A message-only refusal in the seven unguarded forms is a 400. A Location deleted between a rename's read and its
  write is a 404. A bad Location ID is a 400 in other words, which no page shows. A Location's delete and dialog reads
  answer a slow read as `answering` does, not as a 500. In Add to album a refused operation would show at the album's
  field, and in New library a missing row at the name: neither is raised today.
- **Parallel plans edit the same methods**: the adds over a whole search in `AlbumActionController`,
  `LocationActionController` and `BatchController`, and `ExternalFolderController`. Merge each group whole.
- **`submitting` outside `answering`** would make a message-only refusal a 500. Its comment and the unit tests say so.
- **Group E.** If the compiler or linter rejects the subclass of `IllegalOperationException`, keep the existing message
  comparison.
- **Over-generalizing.** The optional parameters stop at three. A form with another rule keeps it in its `write`, or
  stays out.

## Rejected

Three interfaces were designed. The one kept has the most behavior behind one entry point, keeps every form's answer
as it is, and sits at the seam where `answering` already is. The other two come first:

- **Attribution at the raising call**: a bare `submitting`, with `taken(field, words)(f)` and `at(field)(f)` around the
  calls that raise. More local, but three entry points. It turns a missing row into a `ValidationException`, a 400
  wherever it is used outside a form, and it changes where forms show a missing row.
- **The form as a value**: a `DialogForm` with `opened`, `refused` and `submit`. The widest interface and the least
  depth, at a new seam with one adapter. `again` depends on the request anyway, so nothing is declared once.
- **A partial function of the other refusals** as a parameter: each controller's catch, moved into an argument.
- **`answeringForm` as a third top-level wrapper.** `answering` must read the body first, so it would still nest.
- **Duplicates and missing rows raised as field errors by the `service/` layer.** It changes what five classes throw,
  and two forms name one rule's field differently (Setup and the account form).
- **A default field `name` for a duplicate**: a coincidence of strings. **One name for the three maps**: a broken
  `RouteTableTests`. **A notice above the form** for a message alone: a place in every template, and no page needs it.

## Out of scope

- **Setup**: a page with no login, three validators merged, a plain 200. **`FolderForm.orErrors` and `addedAll`**: an
  `Either` for a check in two steps, and a refusal for each of several names. **Restore, Purge now, the Removal hold's
  decisions**: a refusal there opens another dialog or lists reasons. They only lose their doctype prefix.
- **The eight other comparisons of text.** The five in `ExternalFolderController` compare constants that one raiser
  owns, and typing them edits the External folder recovery code. One gets a type in
  `plans/todo/assets-leave-and-rejoin.md` (`ContentImportedMeanwhileException`), which `htmxRestore` can then match.
  Two of `WatchFolderService`'s are import drop causes (`plans/todo/import-drop-causes.md`). The third, in its
  `validated`, rewords a refused destination for the Watch folder form; that plan leaves it out, and so does this one.
- **`triage/bugs.md`, "409 messages still show IDs": out.** The fix is the wording at the raising sites in
  `FolderService` and `LocationService`. This plan keeps where those words are shown, at a field in the Location forms.
- **`triage/improvement.md`, "Show the server's words for a 400 or 404 in failure snackbars": out.** It changes what
  the browser shows for every request (`js/common/request-failure.js`, **Event Flow**). It would make D3's 400 readable.
- **`plans/todo/dialog-base-unreached-dialogs.md`**: a browser check of eleven dialogs' look and focus. The two plans
  share no file. Run after this one, its "A refusal" checks also cover Restore and Purge now for task 21.
- **The browser**: no script and no JS test changes. The headers, `div.error` and `data-app-refusal` stay as they are.

## Open questions for Andrei

1. **Should `answering` answer a `DuplicateException` that no route placed?** Options: leave it out, a 500 with its
   ERROR line (recommended); a plain-text 409 in new, generic words. `BaseService` raises it for any unique index, so
   one that nobody placed is a defect, and a 409 would hide it. No route forgets one today.
2. **Group F in this plan?** Options: yes, last (recommended); leave the 18 answers. It deletes lines and changes no
   byte, but it is not needed for the goals, and it touches 11 files that other plans may be editing.
3. **Should the six comparisons of text left within this plan's reach become types** (five in
   `ExternalFolderController`, one in `WatchFolderService.validated`)? Options: no
   (recommended); a plan of its own. Each compares a constant that one raiser owns, so the hazard is hypothetical, and
   the change lands in the code of External folder recovery.

## Grilling session

1. **What is the module, and where is its seam?** A method of `BaseController` beside `answering`. Others: a class for
   each form; a third top-level wrapper. Why: `BaseController` already holds the response writers and the logger, and
   `BaseControllerTests` tests there with no server. A form cannot be drawn before `answering` has read the body.
2. **What is it called?** `submitting`. Others: `answeringForm`, `redrawing`. Why: it replaces `saving`, `submitted` and
   `respond`, and the `answering…` names are the top-level wrappers.
3. **One operation or two?** One, `taken` optional. Others: a second for forms with a name; a helper around the raising
   call. Why: 9 of the 15 place a duplicate, all by one rule: the refusal's words, else the form's.
4. **A refusal with a message and no field?** On to `answering`: a 400. Others: under a default field; a notice above
   the form; the silent form of today. Why: six handlers do so already, no template has a place for it, and the one
   such refusal a page reaches belongs at the name's field, where task 16 raises it.
5. **An error at a field the form does not draw?** Read the hidden ID before `submitting`. Others: tell the operation
   which fields are drawn; search the HTML for an error. Why: `withLocation` is the precedent, and it adds no parameter.
6. **Does `DuplicateException` get a default field, or go into `answering`?** Neither. Others: a default `name`; a 409.
   Why: the words differ by kind, and an unplaced one is a defect that should keep its ERROR line.
7. **A missing row and a refused operation?** One optional field for both. Others: two parameters; each route's own
   catch. Why: the Location forms place both at one field; a second parameter would only separate cases no page reaches.
8. **Where does the translation live?** With the route, as data, and the three maps stay where they are. Others: the
   `service/` layer keys by `Api.Field`; one registry; one name for the maps. Why: Setup and the account form name one
   rule's field differently, and `RouteTableTests` would hand each route the others' ID fields.
9. **Does `changeOwnPassword` keep its field arguments?** No. Why: it is the one method that takes a form's names.
   Keyed as `setPassword` is, its route translates as every other form's does.
10. **Who writes the doctype?** The two response functions, through `htmlResponse`. Of the other 22 prefixes, 18 go in
    group F and 4 stay. Others: all in A; none. Why: every caller changes in task 1 anyway, F is mechanical, and the 4
    are in classes with no `htmlResponse`.
11. **Which handlers convert?** 15, Settings among them, though it is no dialog. `FolderForm.orErrors` and `htmxRestore`
    stay. Why: the first answers an `Either` for a check in two steps, and the second lists reasons with no field.
12. **Does any form change for a person, or the browser's contract?** No. Why: the changes of **Risks** need a request
    that no page sends, and the headers, `div.error` and `data-app-refusal` stay as they are.
13. **Which comparisons of text become types?** The parent's. Why: `EXTERNAL_FOLDER_READ_ONLY` is raised for every
    write of an External folder, so there two refusals do share words, and the comparison decides a form's field.
14. **Which tests move to the unit bundle?** The mechanics, as four new tests. Others: trim every suite's header
    checks. Why: the suites are the safety net of this refactor, and each still proves its route's wiring.
15. **What does the log line say?** The refused fields, escaped. Why: a key can be a name that the client sent.
