# Requests, accounts and access

## Do

Who may do what:

- **Every route says who may call it**: `@requireLogin()` first, then at most one gate, then `@rememberRepository()` on a
  full page of a Library only (elsewhere it moves where the next login lands). A route that changes a Library (not a GET
  under `/r/:repoId`, unless it only reads) needs a gate past the login. Every new route gets a row in `RouteTableTests`
  (**Permissions on routes**).
- **A route scoped to a Library has `/r/:repoId/` in its path.** The access check of `requireLogin` reads it from there.
- **What an account cannot reach is a 404, never a 403**, answered as if it did not exist: a Library without access,
  another Library's ID, an asset hidden from a Guest. So read every ID scoped to the Library first, and check Permissions
  only over the rows found.
- **A missing Permission is a 403** (`decorators.forbidden`), logged at WARN, never a redirect. A service or route throws
  `ForbiddenException` inside `answering` or `answeringJson`.
- **A rule that depends on the asset belongs in `AssetRules`**, called by the service in its write's transaction. One
  refused asset rolls back the whole operation.
- **A Guest sees Browse alone**: Triage, the Trash and `triaged=true` are a 403, a triaged or recycled asset a 404. A
  route that takes the view or `triaged` asks `refusedView` first (`searchNamedIn` does it for a route that reads a
  search). A route that takes an asset ID passes the asset it read through `visibleOnly`. A Face's crop is served
  whatever its asset, as it may be the cover of a Person the Guest sees.
- **A gate trusts the login that `requireLogin` read; an account write does not.** A write that changes an account, gives
  access or makes its actor an owner reads the actor again, under a lock in its own transaction (**Lock order**,
  `docs/concurrency.md`), and refuses one deactivated, demoted or stripped of the right since the request began.
- **A write that changes an account or its grants calls `AccountChanges.tell`** in `TransactionManager.afterCommit`, so
  that its open sockets close. A write after which it must log in again, as a password change or a deactivation, deletes
  its sessions in the same transaction.
- **Never store or log a session token, and send it only in its cookie.** The database keeps only its hash.
- **Never clear the session cookie with a refusal**: the browser may hold a newer one by then, from a password change
  made while the refused request was under way.
- **Never let an unknown login, a wrong password and a deactivated account be told apart**, by answer, status or time.
- **Every way to sign in ends in `UserService.switchContextToUser`**, and every session cookie is built by
  `SessionController.authCookie`.
- **Never reuse or renumber a Permission's bit**: the bitmask is stored. A new Permission takes the next unused bit.

What is logged and sent:

- **Never log a password or a signed URL's `sig`.** `requestResponseLogger` logs the query, so a path that takes signed
  URLs gets no START or END line, as with `/content`.
- **Log an account by its ID**, never its name, username or email address. A refused login is the exception: it logs the
  typed login through `UserService.printableLogin`.
- **Text a client typed goes into a log line or an audit event through `Util.printable`**, or a line break in it forges
  a line.
- **Never send an asset's owner or importer record to the browser**: use `Asset.toBrowserJson`, not `toJson`.
- **Record an account event with `AuditService.record` in its write's transaction.** Never update or delete a row of
  `audit_event`.

Requests and their bodies:

- **Read a form with `@formPost`, and a JSON body with `BaseController.unscrubbedJson`.** Read the body and its IDs
  inside `answering` or `answeringJson`: outside them a malformed body is a 500.
- **Check that every ID a request names is a UUID before it reaches a statement or a log line** (`uuidOf`, `uuidsOf`,
  `uuidsIn`, `Validators.isUuid`). On PostgreSQL a text longer than `CHAR(36)` can fail the statement, and a comparison
  ignores trailing spaces, so one ID would have many spellings.
- **Limit a body that anyone can send.** A route with no login that reads its body whole is a `@formPost`, or takes
  `@smallBody()` above its endpoint.
- **`@cachedForever` is for content-hashed names only.** A file whose name stays when its content changes is
  `@revalidated`.

## Request Lifecycle

- A new global decorator also runs on WebSocket handshakes: it passes `WsHandler`, `WebsocketResult.Listener` and
  `WebsocketResult.Response` through, not only `Raw`.
- Request threads are pooled, and only `RequestContext` and the log context are cleared around each request. A value kept
  on a thread anywhere else reaches the next request.
- A signed URL opens the content route without a login (`@requireLoginOrSignature()`; **Signed URLs**,
  `docs/import.md`). A request with both `exp` and `sig` is judged by the signature alone, never by the login. It has no
  account, so nothing that the route calls may need one.
- `requestResponseLogger` logs START and END at DEBUG with the path and query, but not for a file (`/static/`,
  `/assets/`, `/content`). Its lines for a failure never have the query.
- **A failure while the answer's body is written reaches no logger**: cask prints it to stderr, and an answer that stated
  no length ends as if it were whole. So whatever streams a body logs its own failure, and closes the connection where it
  stated no length (`RangeStreaming`, `ExportStreaming`).
- A request refused for an Object store outage is logged at DEBUG only, as a page makes dozens. The outage itself is
  logged once, as it begins.

**WebSockets.** No `RawDecorator` can wrap a WebSocket endpoint, so it checks everything itself.

- A Library's feed goes through `BaseController.feedSocket`, which checks the Origin, the login, the Library, that the
  account is no Guest, and the Permission that the feed names.
- A socket reads its account's access once, as it opens. So a new feed closes its sockets on what `AccountChanges` tells
  (`FeedSockets.closeAllFor`): after `Changed` the client reconnects and is checked again; after `SignedOut`, when every
  session has ended, it does not.
- The migration feed is open to anyone, like its page, and checks only the Origin. So its sockets are `MigrationSocket`s,
  which limit what a page can cost the server.

## Route Layout

- A partial that only reads is a GET, unless its request can be longer than a URL (a list of asset IDs or of Exclusions):
  then it is a POST with a JSON body. An Export's archive is a POST of a plain form, as the browser itself has to receive
  the file.
- **`Urls` declares each route that the server links to, once.** The controller's annotation takes its `path`; templates,
  redirects and `HX-` headers call it. Add a query with `Urls.withQuery`, which encodes the values. A route that only the
  client modules call is declared by its annotation alone.

**While a set-up server migrates its database**, `MigrationApp` answers instead of `App`: the health check, `/static/`,
`/assets/`, the Start form's submit and the migration feed (**The migration feed**, [migrations.md](migrations.md)). All
else is a 503.

- Nothing it uses, templates included, may ask for `App.altitude`: the request would wait for the start, which waits for
  the Migration. Nor may it use the database after the Migration, as its connections are closed then.
- It has no `repoContext`, which fills `(using request)`, so its routes take the request as a plain parameter.
- The Start form takes an active Admin's password, and on PostgreSQL a confirmed backup. `MigrationService.adminOf` reads
  `account` with its own query, which must work on every older schema version. No audit event is recorded, as that table
  may be older too. Every refused login gets the same answer, logged at WARN.

## Refusals and their statuses

`BaseController`'s `answering` (plain text) and `answeringJson` turn exceptions into statuses. What the page shows of
each is in **Event Flow** (`docs/ui/wiring.md`).

- An `IllegalOperationException` is a 409 from `answering`. From `answeringJson` it is a 400, except where a subclass
  has its own status (`FeatureOffException` 409, `UndoGoneException` 410).
- A read past its time limit is a 503 from `answering` only (**Connections and transactions**, `docs/database.md`).
- Neither catches a `DuplicateException`: a form places it with `submitting`'s `taken`; any other route catches it, or it
  is a 500.
- A service names a refused field by `FieldConst`, or by `Api.Field` where every form shares the name. A form with
  another name for it passes `submitting` a `fieldOf`.
- A `NotFoundException`'s own message is for the log. For a row that a request names, raise it by `ofRow`, also where the
  row is hidden from the account, so that the two read alike. Otherwise use `forUser` with words for people, or the
  person reads "Not found."

## Accounts and access

An Admin reaches every Library with no `repository_grant` row. Write grants only through `RepositoryService.setGrant` and
`replaceGrants`, which hold the rules of each account type.

**Setup** (`POST /htmx/setup`) needs no login. Never decide by `Altitude.isInitialized` alone whether it may run: the
`system` row decides, marked by the transaction's first statement, so that a second submission is refused.

### Permissions on routes

`RouteTableTests` lists every route and who may call it. Where a gate's name does not say:

- `@requireMember()` (no Guest): what a Guest does not see but no Permission covers, and routes whose Permissions depend
  on the request.
- `@requireAccountCreator()`: Create Users or Create Guests in **any** Library passes, not only in the path's.

Which Permission:

- Organize: folders, albums, Locations (the geocoder too), moves, sorts, and a Person's merge, merge suggestions,
  cover, hide, show and delete.
- Edit metadata: a Person's name, whose Face it is, removing a Face, date shifts, Custom field values.
- Manage metadata: the Custom fields themselves.
- Curate own or Curate all: Curation. With Trash (`Recycle`) they also open recycle and restore, and with Organize
  the changes of a Stack; `AssetRules` then judges each asset.
- Import: the Watch folders' cards too.

**A new route's row** in `RouteTableTests` says what it takes (`none`, or `probed` with requests that send another
Library's IDs) and who may call it. The tests have two blind spots:

- They find a body's ID fields by the `Api.Field` names in the controllers and in the helpers under `routes/`, followed
  by name. Never read a field by a string literal, an import rename or a local alias (a class or object
  `val fields = Api.Field.…` is followed). Give a helper object's member a distinctive name (`AccountForm.submittedIn`):
  one called `read` would be reached by every `ujson.read`.
- Their probes come from a User, whom an Admin's route refuses before it reads an ID. Test the Library scoping of an
  Admin's route in its controller's tests.

### Rules past the decorators

| Rule | Where it is checked |
|---|---|
| A Batch op's confirm dialog takes the Permissions of the op its body names | `decorators.requireAnyOf` with `BatchOp.anyOf`, which the submit route's gate uses too |
| An Undo takes the Permissions of the change it undoes, as held now | `UndoController`: `requireAnyOf` with `LibraryChange.anyOf` |
| An upload with a destination folder also takes Organize | `ImportService`, at the opening and for each file |
| Recycling a sorted asset takes Trash; a triaged one, or one recycled from Triage, a Curate Permission. A restore takes what the recycle did | `AssetRules.requireRecycle`, `requireRestore`, also for a folder's delete, a move out of the Trash, whole searches and Undo |
| Curate own reaches only the account's own assets (`owner_user_id`) | `AssetRules.requireCurate`, over the triaged Picks of a resolve or a reopen |
| A new value becomes a Preset of its Custom field only with Manage metadata | `CustomFieldValueService.heldIn` |
| An Export of picked assets leaves out what a Guest cannot see | `ExportService.contents` |

### Login and sessions

- Each request reads its session, account and grants from the database. Do not cache them: a logout or a change of the
  account or its grants holds from the next request on.
- A login stores its session under the account's row lock, which the writes that end sessions take too, so that no
  session begins on a password that has just changed.

### Account management

- **What hangs off an account follows it, in every Library.** An edit of its name, username or email address rewrites the
  importer records of its assets. A demotion from Admin or a deactivation pauses its Watch folders and External folders
  (**Status and owner**, `docs/watch-folders.md`), and a reactivation leaves them paused. A delete passes them and its
  assets to the acting Admin, and keeps the importer records.
- **One active Admin is always left.** Every account write but a create and a change of one's own password or keyboard
  shortcuts is an Admin's. It locks the active Admins' rows first, requires its actor among them, and never lets the
  actor deactivate, delete or demote itself. A new write that can take an Admin away does all three.
- **A creator who is no Admin stays within its ceiling**: a User only where it holds Create Users, a Guest only where it
  holds Create Guests, no Permission it lacks there, never an Admin, the Create Libraries flag or the new-Library grant.
  The service refuses with a 403 (`withinCeiling`), and the form does not offer it (`UserActionController.ceilingOf`):
  change both together. A Library it holds nothing in is refused in the same words whether or not it exists.
- Such a creator sees only the non-Admin accounts it created, and of their grants those in Libraries it has a grant in
  (`accountsVisibleTo`).
- **An edit is refused over a change since its form opened.** Add a field that the form comes to show to
  `UserService.editState`, or a stale form overwrites another Admin's change of it.

## Libraries

- **`Repository.validName` is the one rule for a Library's name.** Do not trim or scrub a name before it: a trim hides
  the control characters that the rule refuses.
- **Add a Library through `RepositoryService.preparing`.** It checks the Storage outside any transaction, so Setup runs
  its own transaction inside it. It deletes the marker in the bucket only where the add is refused: after any other
  failure the commit may have gone through, and a Library without its marker is never Reachable.
- `RepositoryService.getById` caches each Library and never drops one. A change that edits or deletes a Library must drop
  it from `Altitude.repositoriesById`.
