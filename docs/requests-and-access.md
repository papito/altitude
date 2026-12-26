# Requests, accounts and access

What happens to a request between its thread and its answer, how routes are laid out and refuse, and who may do what:
accounts, Libraries, Permissions, the login and the audit log. Read it before you add or change a route, a
decorator, an account write, or anything that decides access. This is the security boundary of the app.

The words used here (Admin, Guest, Library, Permission, Browse, Triage) are in [CONTEXT.md](../CONTEXT.md). In the code
an Account is a `User` and a row of `account`, and a Library is a `Repository` and a row of `repository`. The decorators
are in [decorators.scala](../altitude/src/altitude/core/routes/decorators.scala), what a controller answers with in
[BaseController.scala](../altitude/src/altitude/core/routes/BaseController.scala), and the account writes in
[UserService.scala](../altitude/src/altitude/core/service/UserService.scala).

## Do

Who may do what:

- **Every route says who may call it.** `@requireLogin()` comes first, then at most one gate, then
  `@rememberRepository()` on a full page of a Library. A route that changes a Library (any method but GET under
  `/r/:repoId`, unless it only reads) needs a gate past the login, and every new route a row in `RouteTableTests`
  (**Permissions on routes**).
- **What an account cannot reach is a 404, never a 403**: a Library it has no access to, another Library's ID, an asset
  Browse does not show a Guest. Answer it as one that does not exist, or the two can be told apart. So read every ID
  scoped to the Library first, and check a Permission only over the rows found.
- **A refusal for lack of a Permission is the one 403**, `decorators.forbidden`, logged at WARN and never a redirect. A
  service or a route gives it by throwing a `ForbiddenException` inside `answering` or `answeringJson`.
- **A rule that depends on the asset belongs in `AssetRules`**, called by the service in the transaction of its write.
  One refused asset rolls the whole operation back.
- **A Guest sees Browse alone.** A route that takes the view or `triaged` as a parameter asks `refusedView` first, which
  `searchNamedIn` does for a route that reads a search; one that takes an asset's ID passes the asset it read through
  `visibleOnly`.
- **A gate judges by the login that `requireLogin` read; an account write reads the database again.** A write that
  changes an account, gives access or makes its actor an owner reads the actor under a lock in its own transaction, and
  refuses one that was deactivated, demoted or stripped of the right since the request began. It never trusts the
  account in `RequestContext` for that.
- **A write that changes an account or its grants calls `AccountChanges.tell`** in `TransactionManager.afterCommit`, so
  that the account's open sockets close. A write after which the account must log in again deletes its sessions in the
  same transaction (**Login and sessions**).
- **Never store or log a session's token**, and send it only in its cookie. The database keeps only its hash.
- **Never reuse or renumber a Permission's bit.** The bitmask is stored; a new one takes the next bit.
- **Never let an unknown login, a wrong password and a deactivated account be told apart**, by the answer, its status or
  the time it takes.
- **Every way to sign in ends in `UserService.switchContextToUser`**, the one place a request gets its account and its
  log lines their user. Every session cookie is built by `SessionController.authCookie`.

What is never logged or sent:

- **Never log a password or a signed URL's `sig`.** `requestResponseLogger` logs a request's query, so a path that takes
  signed URLs is among those it writes no START or END line for, as `/content` is.
- **The log context's user is the account's ID**, never a name, a username or an email address, and so is the account a
  log line names.
- **Text a client typed goes into a log line or an audit event through `Util.printable`**, or a line break in it forges
  a line.
- **Never send an asset's owner or importer record to the browser**, as they name an account to anyone who can see the
  Library: use `Asset.toBrowserJson`, not `toJson`.
- **Record an account event with `AuditService.record` in the transaction of its write.** No row of `audit_event` is
  ever updated or deleted.

Requests and their bodies:

- **Read a form with `@formPost` and a JSON body with `BaseController.unscrubbedJson`**, never with `@cask.postForm` or
  `@cask.postJson`: cask's endpoints write the parser's exception and its stack trace into their 400 in every
  environment.
- **Read the JSON body, and its IDs, inside `answering` or `answeringJson`.** Outside them a malformed body is a 500.
- **Check that every ID a request names is a UUID before it reaches a statement or a log line**: `uuidsOf`, `uuidOf`,
  `uuidsIn` or `Validators.isUuid`. On PostgreSQL a text longer than `CHAR(36)` can fail the statement, and a comparison
  ignores trailing spaces, so one ID would have many spellings.
- **Limit a body that anyone can send.** A route with no login that reads its body whole into memory is a `@formPost`,
  which limits it by itself, or takes `@smallBody()` above its endpoint. Without a limit one request of gigabytes
  exhausts the heap and ends the server.
- **Take every URL of a route from `Urls`**, in a template and in a controller's answer, and never write its path there
  (**Route Layout**).
- **`@cachedForever` is for content-hashed names alone.** A file whose name stays when its content changes is
  `@revalidated`.

## Request Lifecycle

`App.mainDecorators` wraps every request in `compress`, then `requestResponseLogger`, then `repoContext`; the route's
own decorators follow. They run on WebSocket handshakes too, so a new global decorator passes a `WsHandler`, a
`WebsocketResult.Listener` and a `WebsocketResult.Response` through, not only a `Raw`. `MigrationApp` has the first two
alone, so its routes take the request as a plain parameter: `repoContext` is what fills a route's `(using request)`.

- Request threads are pooled, so `repoContext` clears `RequestContext`, and `requestResponseLogger` the log context,
  before and after every request. A value kept on the thread anywhere else reaches the next request on it.
- `repoContext` sets `RequestContext.repository` from the path's `/r/:repoId/`, so a route scoped to a Library has that
  in its path. An unknown ID, or one that is no UUID, sets none.
- `requireLogin` sets the account, its Permissions in that Library, its grants and the session's expiry, all read from
  the database once for the request. It answers a path whose Library was not found, or is not the account's to see, with
  the same 404.
- Work handed to another thread binds what it reads of it: **Thread handoffs** (`docs/concurrency.md`). The log context
  stays behind, so what runs there logs no request ID and no user.

**What is logged of a request** (`requestResponseLogger`), under its request ID and, once it has one, its account's ID:

| Request | Lines |
|---|---|
| Any but a file | START and END, with the path and the query, at DEBUG |
| An exception the route lets out | ERROR, with the stack trace. cask's own report of it is dropped (`App.handleEndpointError`) |
| One cask cannot bind | WARN, naming the arguments it got wrong but not their values: the client's mistake |
| A file, under `/static/`, `/assets/` or `/content` | Its failure alone, with no request ID |

A failure's line names the method and the path, escaped, never the query, which can hold a signed URL's `sig` or a
search's text. What cask still reports itself, a failure of a WebSocket's actor, goes to logback at WARN through
`App.log` (`CaskLog`): most often a send to a socket that had just closed. A failure while the answer's body is written
reaches only cask's own handler, which prints it to stderr, and an answer that stated no length then ends as if it were
whole. So `RangeStreaming` and `ExportStreaming` log their own failures, and the latter also closes the connection, as an
archive states no length.

A request that an outage of an Object store refuses is one line at DEBUG, as a page makes dozens of them. The outage
itself is logged once, as it begins (**Object stores**, `docs/runtime.md`). An archive that it cuts off is one WARN.

A request with no login is answered by its kind:

| Request | Answer |
|---|---|
| A page | 302 to the login, with the page as `redirect` |
| An API request: a path under `/api/`, or one that accepts JSON | a JSON 401 |
| An htmx request | 401 with `HX-Redirect`, since htmx's fetch would follow a 302 and swap the login page in as the partial (**Requests and a refused session**, `docs/ui/wiring.md`) |

**The session cookie on an answer.** A login, Setup and a change of one's own password set it, and a logout clears it.
No refusal does: the browser may hold a newer cookie by now, as when its account changed its own password while the
refused request was on its way.

**A signed URL** opens the content route without a login (`@requireLoginOrSignature()`; **Signed URLs**,
`docs/import.md`). A request with both `exp` and `sig` is judged by its signature alone: a 403 when it is bad or
expired, never the login. It has no account, so nothing that route calls may need one.

**A WebSocket endpoint checks everything itself**, since no `RawDecorator` can wrap it. For a feed,
`BaseController.feedSocket` does it, in this order: the Origin (`isSameOriginOrNone`, 403), the login (401), the Library
(404), a Guest (403), then the Permission that the feed takes, if any (403). Without the Origin check, a page of another
site could open the socket with the visitor's session. `ImportController.pipelineStatus` takes Import.
`ProgressController.feed` takes none, and sends each socket what its account's Permissions let it see (**Who sees
what**, `docs/progress.md`). Both read the account's access once, as the socket opens. So an account's sockets close
when it changes (`FeedSockets.closeAllFor`). Otherwise a socket would outlive the access that opened it.

The migration feed (`MigrationController.feed`) is open to anyone, as its page is, and checks the Origin alone. So its
sockets are `MigrationSocket`s, which limit what a page can cost the server.

The log's formats are **Logging** (`docs/runtime.md`), and the content route's caching headers **Serving**
(`docs/import.md`).

## Route Layout

| Directory | What it answers |
|---|---|
| `routes/web/` | Full pages, the upload and status routes of an Import, the progress feed, stored content, and an Export |
| `routes/web/partial/` | HTMX partials under `/htmx/`, through `BaseController.htmlResponse`, which writes the doctype, as do `dialogFormValidationResponse` and `dialogOutcomeResponse` for a dialog that stays open; `noContentResponse` is a 204 with nothing to swap |
| `routes/api/` | The JSON API, under `/api/` |

**From the Migration of the database until the app is served**, `MigrationApp` answers in place of `App`. Its routes are the
health check, `/static/`, `/assets/`, the submit of the Start form and the migration feed (**The migration feed**,
[migrations.md](migrations.md)). Any other path or method is a 503: JSON for an API request, else the migration page. No code
or template that it uses may ask for `App.altitude`: the request would wait for the start, which waits for the
Migration. Nor may it use the database once the Migration is done, as its connections are closed then. The health check
answers 200 throughout. Its status is `migrating` from the wait for an Admin until the Migration is done, and then
`starting`. From then on the feed refuses a new socket with a 503. Only the app answers `ok`.

The Start form checks a login as the login page does (`UserService.checkLogin`), against an `account` table that may be of
an older schema version (`MigrationService.adminOf`). It gives everyone but an active Admin with the right password the
same refusal, and logs it at WARN. No audit event is recorded, as that table may be older too. On PostgreSQL the Admin
must also confirm a backup, until the Migration has begun. While a Migration runs, a Start checks and changes nothing.

**Refusals and their statuses.** `answering` answers in plain text and `answeringJson` as `{"error": ...}`. The page
shows the text of a plain 403, 409 or 503 alone; any other failure reads as its path and status (**Event Flow**,
`docs/ui/wiring.md`):

| Thrown | `answering` | `answeringJson` |
|---|---|---|
| `ValidationException` | 400 | 400 |
| `ForbiddenException` | 403 | 403 |
| `NotFoundException` | 404 | 404 |
| `IllegalOperationException` | 409, which the client shows as a warning | 400 |
| `UndoGoneException`, an Undo that the server no longer has (**Undo**, `docs/library-operations.md`) | 409 | 410 |
| `FeatureOffException`, a request for something of a Feature that the Library has off (**Features**, `docs/runtime.md`) | 409 | 409 |
| `LibraryBusyException`, a bounded write that gave up (**Write timeouts**, `docs/concurrency.md`) | 409 | 409 |
| `ObjectStoreException`, as the Library's files cannot be reached | 503, in words that name no Object store | 503 |
| `QueryTimeoutException`, a read past its time limit | 503 | left to the route |
| Anything else, a `DuplicateException` too | left to the route; a form places a `DuplicateException` with `submitting`'s `taken` | left to the route |

A `NotFoundException` carries two messages: its own, for the log, which may name a table, a column, an ID or a path,
and the one a person reads (`userMessage`). A missing row of a table a route reads by ID reads as its kind does
(`NotFoundException.Row`), and so does a refusal that hides a row, a Guest's of an asset Browse does not show or one of a
Recoverable asset, so it tells nothing an unknown ID does not. A raiser whose message is written for people uses
`NotFoundException.forUser`; any other reads "Not found."

A route that submits a dialog form runs its write in `BaseController.submitting`, inside `answering` and after it has
read the body. A refusal that the form can show re-renders the form in place, with the submitted values and the reason
at a field (**Adding a dialog**, `docs/ui/dialogs.md`):

| `write` raises | `submitting` answers |
|---|---|
| `ValidationException` with field errors | The form, each error at `fieldOf` of its key, else at its key |
| `ValidationException` with a message alone | Nothing: `answering` returns the 400 |
| `DuplicateException`, and the form gives `taken` | The form, at the name's field: the refusal's own message, else `taken`'s |
| `NotFoundException` or `IllegalOperationException`, and the form gives `refusedAt` | The form, at that field: `userMessage`, or the refusal's message |
| Anything else | Nothing: it propagates to `answering` or the route |

- Read a hidden ID with `uuidOf` before `submitting`. The user cannot correct it in the dialog and the form shows no
  error for it, so a missing or malformed one is a 400.
- A `service/` class names a refused field by `FieldConst`, or by `Api.Field` where every form shares the name. A form
  that names the field differently gives `fieldOf`.

What a route lets out is cask's to answer: with the status line alone (`Error 500: Internal Server Error`), and only in
dev, where `App.debugMode` is on, with the stack trace, which holds SQL and paths.

**A partial that only reads is a GET**, unless its request can be longer than a URL: the TODO and Location rows (up to
500 asset IDs) and the dialog of a Batch op (the Exclusions, or the picked assets) are POSTs with a JSON body, as is the
check that the page makes before an Export's download. The archive of an Export is a POST too, of a plain form, since the
browser itself has to receive the file.

**URLs the server builds.** `Urls` declares each route that the server links to, once. The controller's annotation takes
its `path` (`@cask.get(Urls.Album.tab.path)`), and a template, a redirect or an `HX-` header calls it
(`Urls.Person.rename(id)`), in the request's Library unless another's ID is given. A query string goes through
`Urls.withQuery`, which encodes the values. A route that only the client modules call is declared by its annotation
alone, until the server links to it.

## Accounts and access

An Admin reaches every Library by its type and holds every Permission, with no grant. A User or a Guest reaches the
Libraries it holds a `repository_grant` in: a User's carries its Permissions there, a Guest's carries none. Grants are
written only through `RepositoryService.setGrant` and `replaceGrants`, which hold those rules.

An account's email address and its username are each unique by name key (`account_01`, `account_02`; **Names**,
`docs/organizing.md`), the column a login compares.

**Setup** (`POST /htmx/setup`) needs no login and makes the first Admin and Library. Never decide by
`Altitude.isInitialized` alone whether it may run: the `system` row decides, marked by the first statement of the
transaction, so of two submissions at once the second is refused. The check of the Library's Object store comes before
that transaction (**Libraries**).

### Permissions on routes

| Decorator | Who passes | Routes |
|---|---|---|
| none | Anyone | `/login`, `/logout`, `/api/logout`, `/setup`, `/htmx/setup`, `/api/health`, `/static/`, `/assets/`, `/migration/feed`; `/` checks the login itself, and `/migration/start` an Admin's password |
| `@requireLoginOrSignature()` | As the next row, or the holder of a signed URL | `/content/` |
| `@requireLogin()` alone | Any account with access to the path's Library, a Guest too | What Browse shows: the main and asset pages, searches and their panel, the explorer's tabs and lists, the map, Asset detail, the nav, an Export; one's own account and password |
| `@requireMember()` | No Guest | Library statistics, the Triage summary, the TODO and Location rows, the dialog that confirms a Batch op, the Undo of a change; the progress WebSocket checks the same itself |
| `@requirePermission(Import)` | Its holder in the path's Library | The Import page, its history and uploads, the Watch folders' cards; the status WebSocket checks the same itself |
| `@requirePermission(Organize)` | Its holder | Every dialog and write of folders, albums and Locations, the geocoder; move and sort; a Person's merge, merge suggestions, cover, hide, show and delete |
| `@requirePermission(EditMetadata)` | Its holder | A Person's name; whose Face it is, and removing a Face; a date shift; the values that assets have in Custom fields, the lists of values to pick from, and the explorer's Fields tab |
| `@requirePermission(ManageMetadata)` | Its holder | The Custom fields page, its list, and every dialog and write of a Custom field and its Presets |
| `@requirePermission(EditImages)` | Its holder | The Edit (`/api/edit/`) |
| `@requirePermission(CurateOwn, CurateAll)` | The holder of either | Curation |
| `@requirePermission(Recycle, CurateOwn, CurateAll)` | The holder of any; then `AssetRules` per asset | Recycle and restore |
| `@requirePermission(Purge)` | Its holder | Purge, and emptying the Trash |
| `@requireAccountCreator()` | An Admin, or Create Users or Create Guests in any Library, not only the path's | The Users page, its cards, adding an account |
| `@requireLibraryCreator()` | An Admin, or the Create Libraries flag | The New library dialog |
| `@requireAdmin()` | An Admin | Settings; the Backup page; why a Library's files cannot be reached, and taking them over from another server; Watch folders but their cards; External folders; every other write of another's account |

An Admin passes every gate. A gate throws when `requireLogin` did not run before it, and comes before
`@rememberRepository()`, so that a refused page records nothing.

**What `RouteTableTests` asks of a new route.** Its table is the exact list: a row for every route of `App.allRoutes` and
`MigrationApp.allRoutes`. A row is `none(METHOD, path)` for a route that takes no entity ID, or
`probed(METHOD, path)(fx => List(Probe(404, ...)))`, then its access (`.needs(Permission...)`, `.forMembers`,
`.forAccountCreators`, `.forLibraryCreators`, `.forAdmins`). It fails:

- a route with no row, and a row with no route;
- a row whose access is not what the decorators declare, and a route that changes a Library with no gate. One that only
  reads, but is no GET, says why in its row (`.onlyReading`). A route that checks access itself has a `LoginInRoute`,
  `MemberInRoute` or `HolderInRoute` row with the reason;
- an ID parameter (`id`, `...Id`) or an ID field of the body that no probe sends, unless the row says why it names no
  row of a Library (`Ids.NotEntity`) or why the route ignores it (`.ignoring`). A route that takes its whole query
  string (`cask.QueryParams`) reads such a field from it, so a probe may send the field in its query;
- a probe that expects other than a 404 without a `why`;
- a route that answers another Library's ID otherwise than an unknown one, names anything of that Library, or changes a
  row of either;
- a route that is not `Public` and lets in a request with no login, one that answers a 403 to other accounts than its
  row refuses, and one of a Library that answers an account with no grant there other than a 404;
- a route in `Urls` that is not registered, and a Batch op whose submit route takes other Permissions than its
  `BatchOp.anyOf`.

It finds the body's ID fields by the `Api.Field` names in the controllers' sources, so never read one by a string
literal, which it cannot see. Its probes are sent by a User, whom an Admin's route refuses before it reads an ID: test
the scoping of an Admin's route in its own controller's tests. The style guide's routes exist in dev alone and are not
in the table.

### Rules past the decorators

| Rule | Where it is checked |
|---|---|
| The dialog that confirms a Batch op takes the Permissions of the op its body names | `decorators.requireAnyOf` with the op's `BatchOp.anyOf`, which its submit route's gate takes too |
| The Undo of a change takes the Permissions of the change that its ID names, as the account holds them now | `decorators.requireAnyOf` with the change's `LibraryChange.anyOf`, in `UndoController` before the change is undone |
| An upload with a destination folder also takes Organize, as its files arrive sorted | `ImportService.openUpload`, once it has read the folder |
| Recycling a sorted asset takes Recycle; a triaged one, or one recycled from Triage, a Curate Permission. A restore takes what the recycle did | `AssetRules.requireRecycle`, in a recycle, a folder's delete, a restore and a move out of the Trash, over a whole search too, and in the Undo of each |
| Curate own reaches only assets whose `owner_user_id` is the account, the one rule that reads the owner | `AssetRules.requireCurate`, over the triaged Picks of a resolve and a reopen |
| A new value given to assets becomes a Preset of its Custom field only with Manage metadata | `CustomFieldValueService.heldIn`, in `add` and in `change`, once they have read the assets and the field |
| A Guest is refused Triage, the Trash and `triaged=true` with a 403, and a triaged or recycled asset with a 404. The crop of a Face that the Library has is served, as it may be the cover of a Person the Guest sees. An Export of picked assets leaves out what the Guest does not see | `refusedView`, `visibleOnly`, `ExportService.contents` |

With Curate own alone, Curation shows the account its own frames and no others. A new read of Curation takes
`AssetRules.curatedOwner` too, so that a set never holds a frame its outcome would be refused for (**Curation**,
`docs/sequences.md`).

A template offers an action only where the account may take it, by the same values: **Controls follow Permissions**
(`docs/ui/pages.md`).

### Login and sessions

A session is a row of `account_session`: its account, its expiry, 7 days on, and the SHA-256 of its token. The token is
32 random bytes, which only the client holds: a browser in its cookie, any other client to send as a Bearer header.
`UserService.startSession` begins a session, and `checkToken` is the one place a token is read.

- **Each request reads its session, account and grants from the database**, three lookups by key in one transaction, with
  no cache. So a logout, a change of the account and a change of its grants hold from the next request on, and a restart
  logs nobody out.
- A logout deletes the token's row alone. A password change and a deactivation delete every row of the account, so a
  copied token does not outlive them and a reactivated account logs in again.
- A login stores its session under the account's row lock, which the writes that end sessions take too. So no session
  begins on a password that has just changed.
- An account's expired sessions are deleted as its next one begins. Until then they are refused by their expiry.
- `AccountChanges` tells the open sockets of the account, which outlive the request that read its login:

| Change | The account's sockets |
|---|---|
| `Changed`: an account write, a grant, the logout of one session | Close with 1013. The client connects again, and the handshake checks the login |
| `SignedOut`: a password change, a deactivation | Close with 1008, and the client does not connect again |

### Account management

`UserService` holds the account writes, each one transaction with its audit event. What hangs off an account follows it.
The owner of a Watch folder or an External folder must be an active Admin (**Status and owner**,
`docs/watch-folders.md`), and the database refuses to delete an account that still owns an asset.

| Write | Sessions | Assets and their importer records | Watch folders and External folders |
|---|---|---|---|
| Edit | Go on | The records are rewritten in every Library when the name, username or email address changed | Paused by a demotion from Admin |
| Password | End. A change of one's own begins a new one | | |
| Deactivation | End | | Paused, and still so after a reactivation |
| Delete | Go with the row | The assets go to the acting Admin; the records stay as they are | Go to the acting Admin |

- **One active Admin is always left.** Every write but a create and the change of one's own password or keyboard
  shortcuts is an Admin's. It
  locks the active Admins' rows first, its actor must be among them, and it may not deactivate, delete or demote that
  actor. A new write that can take an Admin away needs all three (**Lock order**, `docs/concurrency.md`).
- **A creator who is no Admin stays within its ceiling** (`withinCeiling`): a User only where it holds Create Users, a
  Guest only where it holds Create Guests, with no Permission it lacks there; never an Admin, the Create Libraries flag
  or the new-Library grant. A Library it holds nothing in is refused in the same words whether or not it exists. The
  form offers nothing above the ceiling (`UserActionController.ceilingOf`), and a request above it is a 403.
- A creator who is no Admin sees only the non-Admin accounts it created, and of their grants those in Libraries it holds
  one in itself (`accountsVisibleTo`).
- **An edit is refused over a change since its form opened.** A field that the form comes to show is added to
  `UserService.editState`, or a stale form overwrites another Admin's change of it.

### New-Library grants

`RepositoryService.addRepository` gives access to the Library it adds in the same transaction: to each non-Admin account
whose new-Library switch is on, the Permissions it names, and to a creator who is no Admin, every Permission.

### Audit log

`audit_event` holds logins, failed ones too, every write of **Account management**, a change of one's own password
refused for a wrong one, the Admin that Setup makes and each grant a new Library gives. Its actors and targets are
snapshots, since accounts change and are deleted, and an event's type is stored by `AuditEventType.dbValue`.

## Libraries

A Library belongs to the server, not to an account, so deleting an account never deletes one.

**The name rule.** `Repository.validName` is the one rule for a Library's name, applied by
`RepositoryService.addRepository` for Setup and the New library dialog alike. The name is stored normalized, and is
unique on the server by its name key (`repository_01`). Do not trim or scrub a name before the rule: a trim hides the
control characters at its ends that the rule refuses.

**The Storage.** A form names it (`RepositoryService.validStorage`), and only a server with an Object store has a form
ask for it. `RepositoryService.preparing` has the Object store checked before the Library's row is written, outside any
transaction, so Setup runs its own transaction inside it. A check that fails adds nothing and is an error at the
Storage. Where the add is refused after the check, as for a name that is taken, the marker is deleted again. After any
other failure it stays, as the commit may have gone through though its answer was lost: a marker without a Library harms
nothing, and a Library without its marker is never Reachable. So what may be left of a Library that was not created is
one small file below its ID in the bucket. A WARN names it where the delete itself failed.

**Where a login lands.** A login with no page to come back to, and `/`, open the account's last active Library while it
can still see it, else the first it can see by name (`landingRepositoryOf`). `@rememberRepository()` records it once a
full page of it has answered 200. Never put that on a partial or an API route: a nav reload or a search would move where
the user lands.

**The Library cache.** `RepositoryService.getById` caches every Library it has found and never drops one, as nothing
changes a Library once it is created. A change that edits or deletes one must drop it from `Altitude.repositoriesById`.
