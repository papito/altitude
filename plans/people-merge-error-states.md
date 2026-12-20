# People merge error states

## Goal

From the Trello card "Fix people merge dialog error states"
(https://trello.com/c/ln0w7k6P/1085-fix-people-merge-dialog-error-states), which carries the report of
https://trello.com/c/HPLc9xnJ/769-what-happens-when-error-happens-upon-merge-of-two-people and asks to plan and execute
fixes from its findings. The user picked six:

1. **A stale merge says "People merged".** A person already merged away in another tab can still be dropped: the modal
   shows them at "(0 faces)", Merge answers 204, and the snackbar reports a merge that changed nothing.
2. **Merge shows a raw 404.** Merging into a person merged away or deleted meanwhile reads "Error for request to
   /htmx/people/r/…/src/…/dest/…. HTTP 404", and the dialog stays open for a merge that can never succeed.
3. **Opening the dialog shows a raw 404.** A drop on a person deleted meanwhile opens nothing, shows the raw path and
   status, and the stale tile stays in the People tab.
4. **The Detail panel's face merge words its errors badly.** A 403 hides the server's reason behind "Could not change
   the face", and a 404 shows an internal message with a UUID ("People [8772d57d-…] are not live").
5. **Merge shows a raw 500.** "Error for request to …. HTTP 500" instead of a plain message.
6. **A merge from the People tab logs nothing at INFO**, where the Detail panel's merge does.

## What happens today

- `PersonService.mergeLocked` refuses a destination that is not live (`NotFoundException`, 404) but lets a source that
  is not live through: the merge then moves no Face and answers as a success. `showMergePeopleModal` reads both people
  with `getById`, which finds merged-away people and bad matches, so the modal opens for them.
- The rename dialog's routes already read the person with `getLiveInRepository`, and answer 404 for one merged away or
  a bad match ("The rename dialog and its save are 404s for a merged-away Person and for a bad match").
- Every failure of the two merge requests goes to the shared rule (`reportFailure`, `common/request-failure.js`): only
  a plain-text 403, 409 or 503 shows its text; anything else reads as the path and status. The text of a 404 is
  internal and never shown, by design (**Event Flow**, `docs/ui/wiring.md`).
- The face merge (`search-results/face-corrections.js`) shows the text of a 400, 404 and 409; any other status,
  a 403 among them, reads "Could not change the face". `lockedNamelessFacePerson` refuses a Person not live with
  `"People [<ids>] are not live"`.
- `PeopleActionController.mergePeople` logs at DEBUG only; `AssetActionController.mergeFacePerson` logs the merge at
  INFO.

## Decisions

Each is argued in the **Grilling session** below.

- A merge refuses a source that is not live, as it refuses such a destination: one rule, under the people's locks.
- The Merge people modal opens only for two live people (`getLiveInRepository`), as the rename dialog does.
- Every stale case of the People tab's merge is then a 404 of one of the two merge requests. The server keeps its 404s
  (what an account cannot reach stays a 404), and the client, which knows what a 404 of a merge means, words it: a
  warning "One of the two people was merged or removed meanwhile", the People panes read again, and the dialog closed.
- A failure the server does not word (a 500) reads "Could not merge the people".
- The client hooks are general but small: `reportFailure` takes a `fallback` for the unworded statuses; a `modal`
  fragment may declare `data-app-failure-event`, dispatched with the failure in place of the shared report; and a
  modal's open by `htmx.ajax` may pass `onFailure`, as it passes `isStale` and `onStale` today.
- The face merge treats a 403 as it treats a 400: the server's text, nothing changed. Its not-live refusal is worded
  for the user.

## Tasks

### A merge needs two live people (server)

1. `PersonService.mergeLocked` refuses a source that is not live with a `NotFoundException`, as it does a destination,
   before anything is written. The name rule then drops its own liveness check, which can no longer fail. Update the
   Scaladoc of `merge` and `mergeLocked`. Why: finding 1, race-free under the locks the merge already takes.
2. `showMergePeopleModal` reads both people with `getLiveInRepository`: a person merged away, a bad match or deleted is
   a 404 and no modal. Why: finding 1 at its root, so a stale tile never opens a modal that offers a no-op.
3. `mergePeople` logs the merge at INFO once done: both IDs and names, as `mergeFacePerson` does (stored names, already
   validated). The DEBUG line stays. Why: finding 6.
4. `lockedNamelessFacePerson` words its refusal: `C.Msg.Err.PERSON_GONE` ("This person was merged or removed
   meanwhile") when the Face's own Person is not live, else `C.Msg.Err.MERGE_DEST_GONE` ("The person to merge into was
   merged or removed meanwhile"). Still a `NotFoundException`, so an unknown or another Library's ID gets the same
   answer as a deleted one. Why: finding 4's UUID message.

### The client words a failed merge (frontend)

5. `common/request-failure.js`: `reportFailure` takes an optional `fallback`, shown in place of "Error for request to
   …" for statuses the server does not word; the path and status then go to `console.error`. Update its comment.
6. `fragments/dialog-operations.js`: a `modal` fragment's `data-app-failure-event` names an event dispatched on a failed
   submit, with `{ failure: { status, contentType, text, path }, close }`, in place of `reportRequestFailure`. `close`
   closes the dialog only if it is still the active one. Update the header comment.
7. `listeners/dialogs.js`: a modal open whose request context has `onFailure` (an option of `htmx.ajax`) calls it with
   the failure in place of the shared report.
8. `listeners/people.js`: one function settles a failed merge, used by the modal's open (`onFailure`) and its submit
   (`PERSON_MERGE_FAILED_EVENT`, a new `Const.events.personMergeFailed`). A 404: warning "One of the two people was
   merged or removed meanwhile", `peopleChanged`, and `close()`. Anything else: `reportFailure` with the fallback
   "Could not merge the people", so a plain-text 403, 409 or 503 keeps its own text. Why: findings 2, 3 and 5.
9. `merge_people_modal.scala.html` declares `data-app-failure-event="PERSON_MERGE_FAILED_EVENT"`. Update its comment.
10. `search-results/face-corrections.js`: a 403 is refused as a 400 is (allowed by `validateStatus`, its text shown,
    nothing changed). Update the module comment. Why: finding 4's hidden reason.

### Docs

11. `docs/faces.md` **Merging two people**: a source that is not live is refused too. **Corrections**: the 403 row.
12. `docs/ui/dialogs.md` **What a dialog submits**: `data-app-failure-event`. `docs/ui/wiring.md` **Event Flow**: a
    caller's fallback for unworded failures; `personMergeFailed` if the shared events table needs it.
13. `docs/ui/user-facing-messages.md` **Merge people**: the two new snackbar messages. The face correction messages, if
    listed there.
14. `docs/ui/detail.md` **Face corrections**, if it lists which statuses show their text.

### Check

15. Browser check on the worktree's instance (SQLite, its own port and data directory): import the sample people, then
    in two tabs (a) merge a person away in one and drop them in the other, (b) merge into a person merged away in the
    other tab, (c) drop onto a person deleted meanwhile (remove their last Face in the Detail panel), (d) force a 500 with
    a temporary change, reverted after, and (e) the Detail panel's face merge into a person merged away meanwhile. Both
    themes; screenshots in the scratchpad.

### A face moved or removed meanwhile (added after review)

16. Every Face correction reads its Face through one helper (`PersonService.faceToCorrect`), and `lockedFace` refuses a
    Face given to someone else since with the same message: `C.Msg.Err.FACE_GONE` ("This face was moved or removed
    meanwhile"), still a `NotFoundException`, so the section still reloads. Why: the user asked to fix in this PR what
    the run found ("Face [<id>] of person [<id>] not found", and the database's "Cannot find record in 'face'…" for a
    Face removed meanwhile, both shown in the snackbar). Tested by extending the two existing `AssetActionControllerTests`
    that refuse a removed and a moved Face.

## Tests

Integration tests, red first. Client modules that `make test-js` imports get a test there.

- `PersonServiceTests`: rewrite "A stale merge takes no name from a source that is no longer live" as "A merge of a
  source that is no longer live is refused, and changes nothing". Setup: a source merged away and one marked a bad
  match, each with an unnamed destination. Assertions: each merge is a `NotFoundException`; the destination keeps its
  name, count and Faces.
- `PersonServiceTests`: "A merge waits for a concurrent merge of its source…" now ends with the second merge refused:
  exactly one of the two raises `NotFoundException`, the first destination takes the name and the second stays as it
  was.
- `PeopleActionControllerTests`: "The merge modal and the merge are 404s for a merged-away Person and for a bad match",
  modelled on the rename test. Assertions: the modal is a 404 with no form for each as source or destination; the merge
  is a 404 and neither person changes.
- `AssetActionControllerTests` (the face merge test): the 404s for a destination not live and for a Person not the
  Face's carry the worded messages.
- `scripts/test-js/dialog-operations.test.mjs`: "A refusal of a dialog that declares a failure event is announced with
  the failure, and not reported" — the event carries the status and text, and the dialog stays open until `close`.

The INFO line and the face merge's 403 are not tested (a log line; a status the client alone maps). The People listener
touches the DOM and htmx, so it is checked in the browser (task 15).

## Glossary

No new term. Messages say "merged or removed", not "deleted" or "not live": the user removes Faces and marks bad matches,
and never deletes a person.

## Grilling session

1. **Which findings are fixed?** All six, as the user picked in the Inbox. Other options: the four that users hit in
   normal use (the user also ticked the 500 and the log line).
2. **Fix the no-op merge at the service or at the route?** At the service, in `mergeLocked`, beside the destination's
   check. Preferred because the people are locked there, so no merge between a check and the write slips through, and
   every caller gets the rule. Other options: a liveness check in `mergePeople` before calling the service (racy, and a
   second rule for the same thing); leaving it a no-op and changing only the message (the success still lies).
3. **Does refusing a dead source break a caller that relies on the no-op?** No. The only callers are the People tab's
   route and `mergeFacePerson`, which already refuses a Person not live. Two tests lock the no-op in ("A stale merge
   takes no name…", "A merge waits for a concurrent merge…") and change with it; they were about the name, which a
   refusal settles too.
4. **Should the modal open for a person who is not live?** No: `getLiveInRepository`, as the rename dialog. Preferred
   because the modal would offer a merge that is then refused, and the rename routes set the precedent. Other option:
   open it and refuse at Merge (one more step to the same message).
5. **Should a stale merge be a 404 or a worded 409?** A 404, worded by the client. Preferred because a person deleted
   outright, or another Library's, is a 404 by the **Do** of `docs/requests-and-access.md`, so the client has to word a
   404 anyway; one status for every stale case keeps one path. Other options: a worded 409 for people merged away and a
   404 for the deleted (two answers to one situation, and the deleted case stays raw); a 409 for all (breaks the 404
   rule for another Library's IDs).
6. **Why not show the text of every plain 404 in the shared rule?** The server's 404 texts are internal ("Person […]
   not found") across the app; showing them would leak IDs and jargon everywhere. Only the caller knows what a 404
   means for it. Other option: word every `NotFoundException` in the app (far beyond this card).
7. **How does the merge's caller get its failures?** The submit by a `data-app-failure-event` on the fragment, beside
   `data-app-success-event`; the open by an `onFailure` option of `htmx.ajax`, beside `isStale` and `onStale`. Preferred
   because both follow a hook that already exists, and keep merge logic in `listeners/people.js`. Other options: a
   second `htmx:after:request` listener that matches the merge URL (a double report, and URL matching); special cases
   for the merge inside `dialog-operations.js` (feature logic in a shared module).
8. **What does a stale merge do on screen?** A warning, the People panes read again (`peopleChanged`), and the dialog
   closed. Preferred because the merge can never succeed, and the reloaded panes show why. Other options: an error that
   stays (it is no failure of the app); keeping the dialog open (a Merge that is sure to fail again).
9. **What does a 500 say?** "Could not merge the people", with the path and status in the console. Preferred because it
   matches "Could not change the face" and keeps the debugging detail where developers look. Other options: a general
   change of the shared rule for every request (beyond the card; the path helps diagnose other routes); "Something went
   wrong" (says less).
10. **Who words a failure the server does word, such as a 403?** The server, as today: the merge's handler passes every
    status but 404 to `reportFailure`, which keeps the plain-text 403, 409 and 503. Other option: the handler words them
    all (drops the server's reason).
11. **How does the face merge show a 403?** As a 400: allowed by `validateStatus`, its text shown, nothing changed.
    Preferred because the server's 403 text names the missing Permission, and a 400 already has this path. Other
    option: `reportFailure` in the `catch` (would show the raw path for a 500, worse than today's message).
12. **How is the face merge's not-live refusal worded?** Two constants: one for the Face's own Person, one for the
    destination, both "merged or removed meanwhile". Still a `NotFoundException`, so the client's stale path (reload
    the section, show the text) is unchanged. Other option: one message for both (cannot say which person went).
13. **What does the INFO line say?** Both IDs and names, as the face route's line. Preferred for one grep across both
    ways of merging. Other option: IDs only (the names are what a reader of the log looks for).
14. **Is the hang case (a second press queued, then dropped) in scope?** No: the user did not pick it, and htmx's queue
    already drops the press once the dialog closes.
