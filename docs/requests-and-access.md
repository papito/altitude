# Requests, accounts and access

Only what the code does not show: rules that a new route or write can break unnoticed, and traps.

## Do

- **What an account cannot reach is a 404 that reads as if it did not exist, never a 403**: a Library without access,
  another Library's ID, an asset hidden from a Guest. So read every ID scoped to the Library first, and check
  Permissions only over the rows found. Raise the 404 with `NotFoundException.ofRow`. A missing Permission is a 403.
- **A Guest sees Browse alone, and only the latest version of an asset** (`maySeeOlderVersions`). Pass each asset read
  by ID through `visibleOnly`, and ask `refusedView` before using a view or `triaged` (`searchNamedIn` does). A Face's
  crop is served whatever its asset: it may be the cover of a Person the Guest sees.
- **A route scoped to a Library has `/r/:repoId/` in its path**: without it, `requireLogin` checks no access to the
  Library.
- **Put `@rememberRepository()` on full pages only**: it moves where the next login lands.
- **A gate trusts the login read as the request began; an account write must not.** Read the actor again, under a lock
  in the write's transaction (**Lock order**, `docs/concurrency.md`).
- **A write that changes an account or its grants calls `AccountChanges.tell`** in `afterCommit`: open sockets read
  their access only once. One after which the account must log in again also deletes its sessions, in the same
  transaction.
- **Do not cache sessions, accounts or grants**: a change holds from the next request on.
- **Never clear the session cookie with a refusal**: the browser may already hold a newer one, from a password change
  made meanwhile.
- **Never let an unknown login, a wrong password and a deactivated account be told apart**, by answer, status or time.
- **Never reuse or renumber a Permission's bit**: the bitmask is stored.
- **Never log a session token, a password or a signed URL's `sig`.** `requestResponseLogger` logs queries, so exempt a
  new path that takes signed URLs, as `/content` is.
- **Log an account by its ID only**, and text a client typed through `Util.printable`. Only a refused login logs what
  was typed (`UserService.printableLogin`).
- **Send an asset to the browser with `toBrowserJson`**: `toJson` names its owner and importer.
- **Never update or delete a row of `audit_event`**, and record an event in its write's transaction.
- **Read the body and its IDs inside `answering` or `answeringJson`**: outside them a malformed body is a 500.
- **Check that an ID is a UUID before it reaches a statement or a log line.** On PostgreSQL a longer text can fail the
  statement, and trailing spaces are ignored, so one ID would have many spellings.
- **Limit a body that anyone can send**: `@formPost`, or `@smallBody()` above the endpoint.

## Traps

- A global decorator also runs on WebSocket handshakes, whose results are not `Raw`: pass them through.
- Request threads are pooled, and only `RequestContext` and the log context are cleared between requests.
- A request with a valid signature has no account, so nothing that the content route calls may need one.
- A failure while a body is written reaches no logger, and an answer that stated no length ends as if it were whole. So
  whatever streams a body logs its own failure, and closes the connection where it stated no length.
- A new feed goes through `feedSocket`, and closes its sockets on `AccountChanges` (`FeedSockets.closeAllFor`).
- `RepositoryService.getById` caches Libraries for good. A change that edits or deletes one must drop it from
  `Altitude.repositoriesById`.
- Do not trim or scrub a Library's name before `Repository.validName`: that hides control characters it refuses.
- `Altitude.isInitialized` alone must not decide whether Setup may run: two submissions can both pass it. The `system`
  row decides, in the transaction's first statement.

## Route Layout

- A partial that only reads is a GET, unless its request can be longer than a URL: then a POST with a JSON body.
- Declare a route that the server links to in `Urls`; one that only client modules call, in its annotation alone.

**While the database migrates**, `MigrationApp` answers. An active Admin's password starts the Migration.

- Nothing it uses, templates included, may ask for `App.altitude`: the request would wait for the start, which waits for
  the Migration. Nor may it use the database after the Migration, as its connections are closed then.
- `MigrationService.adminOf` must work on every older schema version. No audit event is recorded, as that table may be
  older too.
- Its feed is open to anyone, so it must name no account, Library or reason for a failure.

## Refusals and their statuses

`BaseController`'s `answering` and `answeringJson` map exceptions to statuses, and differ:

- An `IllegalOperationException` is a 409 from `answering`, a 400 from `answeringJson`.
- `answeringJson` does not catch a `QueryTimeoutException`, and neither catches a `DuplicateException`: uncaught, each
  is a 500. A form places a duplicate with `submitting`'s `taken`.
- A `NotFoundException`'s own message is for the log. The person reads "Not found." unless it is raised by `ofRow` or
  `forUser`.

## Permissions on routes

`RouteTableTests` lists every route and who may call it. It has two blind spots:

- It finds a body's ID fields by their `Api.Field` names. Never read one by a string literal, an import rename or a
  local alias. Give a helper object's member a distinctive name: one called `read` is reached by every `ujson.read`.
- Its probes come from a User, whom an Admin's route refuses before it reads an ID. Test the Library scoping of an
  Admin's route in its controller's tests.

## Rules past the decorators

These depend on the request or the asset, so no gate shows them:

- A Batch op's dialog and its submit take the same Permissions, by `BatchOp.anyOf`; an Undo takes those of the change it
  undoes, as held now (`LibraryChange.anyOf`).
- Rules on the asset are in `AssetRules`. The service calls them in its write's transaction, and one refused asset rolls
  back the whole operation. Every way to recycle or restore calls them: a folder's delete, a move out of the Trash,
  whole searches and Undo too.
- An upload with a destination folder also takes Organize.
- A new value becomes a Preset of its Custom field only with Manage metadata.
- An Export of picked assets leaves out what a Guest cannot see, without an error.

## Account management

- **One active Admin is always left.** A write that can take an Admin away locks the active Admins first, requires its
  actor among them, and never lets the actor remove itself.
- **What hangs off an account follows it, in every Library**: its importer records, assets, Watch folders and External
  folders (`UserService.update`, `changeActive`, `delete`). A reactivation leaves its folders paused.
- **A creator who is no Admin stays within its ceiling.** The service refuses (`withinCeiling`) and the form does not
  offer it (`UserActionController.ceilingOf`): change both together. An unknown Library is refused in the same words as
  one the creator holds nothing in.
- **Add a field that the account form comes to show to `UserService.editState`**, or a stale form overwrites another
  Admin's change of it.
