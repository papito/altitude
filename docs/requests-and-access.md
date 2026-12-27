# Requests, accounts and access

How a request is handled, answered and logged, and who may do what. This is the security boundary of the app.

In the code an Account is a `User` and a row of `account`, and a Library is a `Repository` and a row of `repository`.
Under `altitude/src/altitude/core/`, the gates are in `routes/decorators.scala`, the answers of a controller in
`routes/BaseController.scala`, and the account writes in `service/UserService.scala`.

## Do

Who may do what:

- **Every route says who may call it.** `@requireLogin()` comes first, then at most one gate, then
  `@rememberRepository()` on a full page of a Library alone: on a partial or an API route it would move where the next
  login lands. A route that changes a Library (any method but GET under `/r/:repoId`, unless it only reads) needs a gate
  past the login, and every new route a row in `RouteTableTests` (**Permissions on routes**).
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
- **Never clear the session cookie with a refusal.** The browser may hold a newer one by now, as when its account changed
  its own password while the refused request was on its way.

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

- **Read a form with `@formPost` and a JSON body with `BaseController.unscrubbedJson`.**
- **Read the JSON body, and its IDs, inside `answering` or `answeringJson`.** Outside them a malformed body is a 500.
- **Check that every ID a request names is a UUID before it reaches a statement or a log line**: `uuidsOf`, `uuidOf`,
  `uuidsIn` or `Validators.isUuid`. On PostgreSQL a text longer than `CHAR(36)` can fail the statement, and a comparison
  ignores trailing spaces, so one ID would have many spellings.
- **Limit a body that anyone can send.** A route with no login that reads its body whole into memory is a `@formPost`,
  which limits it by itself, or takes `@smallBody()` above its endpoint. Without a limit one request of gigabytes
  exhausts the heap and ends the server.
- **Take every URL of a route from `Urls`**, in a template and in a controller's answer (**Route Layout**).
- **`@cachedForever` is for content-hashed names alone.** A file whose name stays when its content changes is
  `@revalidated`.

## Request Lifecycle

`App.mainDecorators` wraps every request in `compress`, then `requestResponseLogger`, then `repoContext`; the route's
own decorators follow.

- They run on WebSocket handshakes too, so a new global decorator passes a `WsHandler`, a `WebsocketResult.Listener` and
  a `WebsocketResult.Response` through, not only a `Raw`.
- `MigrationApp` has no `repoContext`, which is what fills a route's `(using request)`. So its routes take the request as
  a plain parameter.
- Request threads are pooled, so `repoContext` clears `RequestContext`, and `requestResponseLogger` the log context,
  before and after every request. A value kept on the thread anywhere else reaches the next request on it.
- `repoContext` sets `RequestContext.repository` from the path's `/r/:repoId/`, so a route scoped to a Library has that
  in its path.
- Work handed to another thread binds what it reads of the request: **Thread handoffs** (`docs/concurrency.md`). The log
  context stays behind, so what runs there logs no request ID and no user.

**What is logged of a request** (`requestResponseLogger`), under its request ID and its account's ID:

- START and END at DEBUG, with the path and the query. A file (`/static/`, `/assets/`, `/content`) has neither, nor a
  request ID.
- An exception that the route lets out at ERROR with its stack trace, and a request that cask cannot bind at WARN, by the
  names of its arguments. These two never have the query, which can hold a `sig` or a search's text, and escape the path.
- **A failure while the answer's body is written reaches none of this**: cask prints it to stderr, and an answer that
  stated no length ends as if it were whole. So whatever streams a body logs its own failure, and closes the connection
  where it stated no length (`RangeStreaming`, `ExportStreaming`).
- A request that an outage of an Object store refuses is one line at DEBUG, as a page makes dozens of them. The outage is
  logged once, as it begins (**Object stores**, `docs/runtime.md`).

**A request with no login** is answered by its kind (`handleUnauthenticated`): a page with a 302 to the login, an API
request with a JSON 401, an htmx request with a 401 and `HX-Redirect`, since htmx would follow a 302 and swap the login
page in as the partial (**Requests and a refused session**, `docs/ui/wiring.md`).

**A signed URL** opens the content route without a login (`@requireLoginOrSignature()`; **Signed URLs**,
`docs/import.md`). A request with both `exp` and `sig` is judged by its signature alone, never by the login. It has no
account, so nothing that the route calls may need one.

**A WebSocket endpoint checks everything itself**, since no `RawDecorator` can wrap it. A feed goes through
`BaseController.feedSocket`, which checks the Origin first (a page of another site could otherwise open the socket with
the visitor's session), then the login, the Library, that the account is no Guest, and the Permission that the feed
names. The progress feed names none: what it sends to whom is **Who sees what** (`docs/progress.md`).

**A feed closes an account's sockets when the account changes** (`FeedSockets.closeAllFor`, on what `AccountChanges`
tells). The account's access is read once, as the socket opens, and the socket would otherwise outlive it.

The migration feed (`MigrationController.feed`) is open to anyone, as its page is, and checks the Origin alone. So its
sockets are `MigrationSocket`s, which limit what a page can cost the server.

## Route Layout

`routes/web/` has the full pages, uploads, feeds, stored content and Exports, `routes/web/partial/` the htmx partials
under `/htmx/`, and `routes/api/` the JSON API under `/api/`.

- **A partial that only reads is a GET**, unless its request can be longer than a URL, as with a list of asset IDs or of
  Exclusions: then it is a POST with a JSON body. The archive of an Export is a POST of a plain form, since the browser
  itself has to receive the file.
- **`Urls` declares each route that the server links to, once.** The controller's annotation takes its `path`, and a
  template, a redirect or an `HX-` header calls it. A query string goes through `Urls.withQuery`, which encodes the
  values. A route that only the client modules call is declared by its annotation alone.

**From the Migration of the database until the app is served**, `MigrationApp` answers in place of `App`: the health
check, `/static/`, `/assets/`, the submit of the Start form and the migration feed (**The migration feed**,
[migrations.md](migrations.md)). Any other path or method is a 503: JSON for an API request, else the migration page.

- No code or template that it uses may ask for `App.altitude`: the request would wait for the start, which waits for the
  Migration. Nor may it use the database once the Migration is done, as its connections are closed then.
- The health check answers 200 throughout, with the status `migrating`, then `starting` once the Migration is done. Only
  the app answers `ok`.
- The Start form checks a login as the login page does (`UserService.checkLogin`), against an `account` table that may be
  of an older schema version (`MigrationService.adminOf`). Everyone but an active Admin with the right password gets the
  same refusal, logged at WARN. No audit event is recorded, as that table may be older too.
- On PostgreSQL the Admin must also confirm a backup, until the Migration has begun.

**Refusals and their statuses.** `answering` answers in plain text and `answeringJson` as `{"error": ...}`. The page
shows the text of a plain 403, 409 or 503 alone; any other failure shows plain words and leaves its path and
status to the console (**Event Flow**, `docs/ui/wiring.md`).

- The two differ: an `IllegalOperationException` is a 409 from `answering`, which the page shows as a warning, and a 400
  from `answeringJson`, where an Undo that is gone is a 410. A read past its time limit (`QueryTimeoutException`) is a 503
  from `answering` alone; a JSON route catches it itself.
- **Neither answers a `DuplicateException`.** A form places it with `submitting`'s `taken`; any other route catches it, or
  it is a 500.
- A dialog form runs its write in `BaseController.submitting`, inside `answering`, once it has read the body and its
  hidden IDs. A refusal that the form can show re-renders the form in place, with the submitted values and the reason at a
  field (**Adding a dialog**, `docs/ui/dialogs.md`). A `service/` class names a refused field by `FieldConst`, or by
  `Api.Field` where every form shares the name. A form that names the field differently gives `fieldOf`.
- A `NotFoundException` has two messages: its own, for the log, which may name a table, an ID or a path, and the one a
  person reads. Raise it by `NotFoundException.ofRow` for a row that a request names, also where the row is hidden from
  the account, so that the two read alike, and by `forUser` with a message written for people. Any other reads "Not
  found."
- What a route lets out is cask's to answer, with the status line alone. Only in dev (`debugMode`) does it have the stack
  trace, which holds SQL and paths.

## Accounts and access

An Admin reaches every Library by its type and holds every Permission, with no grant. A User or a Guest reaches the
Libraries it holds a `repository_grant` in: a User's carries its Permissions there, a Guest's carries none. Grants are
written only through `RepositoryService.setGrant` and `replaceGrants`, which hold those rules.

**Setup** (`POST /htmx/setup`) needs no login and makes the first Admin and Library. Never decide by
`Altitude.isInitialized` alone whether it may run: the `system` row decides, marked by the first statement of the
transaction, so of two submissions at once the second is refused.

### Permissions on routes

`RouteTableTests` has the exact list of the routes and who may call each. What a gate is for, where its name does not say:

| Gate | Who passes | For |
|---|---|---|
| none | Anyone | What runs before or without a login. `/` checks the login itself, and `/migration/start` an Admin's password |
| `@requireLoginOrSignature()` | As the next row, or the holder of a signed URL | `/content/` |
| `@requireLogin()` alone | Any account with access to the path's Library, a Guest too | What Browse shows, an Export, one's own account and password |
| `@requireMember()` | No Guest | What a Guest does not see but no Permission covers, such as Library statistics and Triage's summary and rows; a route whose Permissions depend on its request (**Rules past the decorators**) |
| `@requirePermission(...)` | The holder of any one of them in the path's Library | See below |
| `@requireAccountCreator()` | An Admin, or Create Users or Create Guests in any Library, not only the path's | The Users page, adding an account |
| `@requireLibraryCreator()` | An Admin, or the Create Libraries flag | The New library dialog |
| `@requireAdmin()` | An Admin | Settings, Backup, External folders, Watch folders but their cards, the state of a Library's files, every other write of another's account |

- **Import** covers the Watch folders' cards too.
- **Organize** covers the folders, albums and Locations with the geocoder, moves and sorts, and a Person's merge, merge
  suggestions, cover, hide, show and delete.
- **Edit metadata** covers a Person's name, whose Face it is and the removal of a Face, date shifts, and changes to the
  values of Custom fields. **Manage metadata** covers the Custom fields themselves. Searching by the values, in the
  explorer's Fields tab, needs neither.
- **Curate own or Curate all** opens Curation. With **Trash** (`Recycle`) as a third choice they open recycle and restore,
  and with **Organize** the changes of a Stack: `AssetRules` then judges each asset.
- **Purge** covers emptying the Trash.

**A new route's row in `RouteTableTests`** says what the route takes (`none`, or `probed` with requests that send another
Library's IDs) and who may call it. The tests compare that with the decorators, and hold the answers to a foreign ID to
those of an unknown one. Two things they cannot see:

- They find the ID fields of a body by the `Api.Field` names in the controllers' sources, and follow the helpers under
  `routes/` by name. Never read a field by a string literal or through an alias of `Api.Field`, and give a helper object's
  member a name of its own (`AccountForm.submittedIn`): every `ujson.read` would reach one called `read`.
- The probes are sent by a User, whom an Admin's route refuses before it reads an ID. Test the scoping of an Admin's
  route in its own controller's tests.

### Rules past the decorators

| Rule | Where it is checked |
|---|---|
| The dialog that confirms a Batch op takes the Permissions of the op its body names | `decorators.requireAnyOf` with the op's `BatchOp.anyOf`, which its submit route's gate takes too |
| The Undo of a change takes the Permissions of the change that its ID names, as the account holds them now | `decorators.requireAnyOf` with the change's `LibraryChange.anyOf`, in `UndoController` before the change is undone |
| An upload with a destination folder also takes Organize, as its files arrive sorted | `ImportService.openUpload`, once it has read the folder |
| Recycling a sorted asset takes Trash; a triaged one, or one recycled from Triage, a Curate Permission. A restore takes what the recycle did | `AssetRules.requireRecycle` and `requireRestore`, also in a folder's delete, a move out of the Trash, a whole search and the Undo of each |
| Curate own reaches only assets whose `owner_user_id` is the account | `AssetRules.requireCurate`, over the triaged Picks of a resolve and a reopen |
| A new value given to assets becomes a Preset of its Custom field only with Manage metadata | `CustomFieldValueService.heldIn`, in `add` and in `change`, once they have read the assets and the field |
| A Guest is refused Triage, the Trash and `triaged=true` with a 403, and a triaged or recycled asset with a 404. An Export of picked assets leaves those out | `refusedView`, `visibleOnly`, `ExportService.contents` |

- **The crop of a Face is served to a Guest whatever its asset**, as it may be the cover of a Person the Guest sees.
- **A new read of Curation takes `AssetRules.curatedOwner`**, so that a set never holds a frame its outcome would be
  refused for (**Curation**, `docs/sequences.md`).
- A template offers an action only where the account may take it, by the same values: **Controls follow Permissions**
  (`docs/ui/pages.md`).

### Login and sessions

A session is a row of `account_session`. Its token is 32 random bytes, which only the client holds: a browser in its
cookie, any other client to send as a Bearer header. `UserService.startSession` begins a session, and `checkToken` is the
one place a token is read.

- **Each request reads its session, account and grants from the database, with no cache.** So a logout, a change of the
  account and a change of its grants hold from the next request on, and a restart logs nobody out.
- A password change and a deactivation delete every session of the account, so a copied token does not outlive them.
- A login stores its session under the account's row lock, which the writes that end sessions take too. So no session
  begins on a password that has just changed.
- `AccountChanges` tells the open sockets of the account, which outlive the request that read its login. `Changed` closes
  them with 1013, after which the client connects again and the handshake checks the login. `SignedOut`, for a write that
  ended every session, closes them with 1008, after which it does not.

### Account management

`UserService` holds the account writes, each one transaction with its audit event.

- **What hangs off an account follows it, in every Library.** An edit of the name, username or email address rewrites the
  importer records of its assets. A demotion from Admin or a deactivation pauses its Watch folders and External folders,
  whose owner must be an active Admin (**Status and owner**, `docs/watch-folders.md`), and a reactivation leaves them
  paused. A delete passes them and its assets to the acting Admin, and leaves the importer records as they are.
- **One active Admin is always left.** Every write but a create and the change of one's own password or keyboard
  shortcuts is an Admin's. It locks the active Admins' rows first, its actor must be among them, and it may not
  deactivate, delete or demote that actor. A new write that can take an Admin away needs all three (**Lock order**,
  `docs/concurrency.md`).
- **A creator who is no Admin stays within its ceiling**: a User only where it holds Create Users, a Guest only where it
  holds Create Guests, with no Permission it lacks there; never an Admin, the Create Libraries flag or the new-Library
  grant. The service refuses the rest with a 403 (`withinCeiling`), and the form does not offer it
  (`UserActionController.ceilingOf`): change the two together. A Library it holds nothing in is refused in the same words
  whether or not it exists.
- A creator who is no Admin sees only the non-Admin accounts it created, and of their grants those in Libraries it holds
  one in itself (`accountsVisibleTo`).
- **An edit is refused over a change since its form opened.** A field that the form comes to show is added to
  `UserService.editState`, or a stale form overwrites another Admin's change of it.
- **A new Library gives access in the transaction that adds it** (`RepositoryService.grantNewLibrary`): to each non-Admin
  account whose new-Library switch is on, the Permissions it names, and to a creator who is no Admin, every Permission.

## Libraries

A Library belongs to the server, not to an account, so deleting an account never deletes one.

- **`Repository.validName` is the one rule for a Library's name**, for Setup and the New library dialog alike. Do not
  trim or scrub a name before it: a trim hides the control characters at its ends that the rule refuses.
- **The Storage is checked before the Library's row is written, outside any transaction** (`RepositoryService.preparing`),
  so Setup runs its own transaction inside it. A check that fails adds nothing and is an error at the Storage. Where the
  add is refused after the check, the marker in the bucket is deleted again. After any other failure it stays, as the
  commit may have gone through though its answer was lost: a marker without a Library harms nothing, and a Library without
  its marker is never Reachable.
- **`RepositoryService.getById` caches every Library it has found and never drops one**, as nothing changes a Library once
  it is created. A change that edits or deletes one must drop it from `Altitude.repositoriesById`.
