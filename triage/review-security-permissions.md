# Security and user permissions

Review of commit `30cc7aad`, across the whole application. Tested on a scratch instance (prod mode, SQLite, port 8107)
with two Libraries and eleven accounts of every type and several Permission sets, over HTTP with `curl`, plus one
focused controller run and one isolated headless Chromium check. Nothing was sent to port 8080 or to another host.

## 1. Executive summary

The access model is in good health, and better than most applications of this size. I could not get past a gate, a
Library boundary or a per-asset rule in a few hundred hand-made requests, and the reasons are structural, not luck:

- one login gate that reads only the token, one 403, and a 404 for everything an account cannot reach;
- DAOs that add the Library to every generic statement, and hand-written SQL that names it (I sampled 50 statements that
  my scan flagged as naming no Library: each takes it from a shared fragment or is one of the documented exceptions);
- `RouteTableTests`, which fails on a route with no row, on a gate that differs from its row, and on a route that tells
  another Library's ID from an unknown one. I ran it at this commit: 10 of 10 pass;
- account writes that read the actor under a lock, never from the token, and account versions that make a change reach
  a live session at its next request (confirmed: a removed Permission was a 403 on the very next request, with the
  rebuilt cookie in the answer).

Output escaping, the login redirect, the content headers, upload path handling and the logs (no password, token, hash
or email address in the scratch instance's DEBUG logs) all held up under test.

What I found is at the edges, and none of it is a breach of the permission model:

- **Two Medium findings, both before any login.** Setup can be submitted by a page of another site in the installer's
  browser, since it needs no cookie and a body with no content type is read as JSON (SEC-1). And a login token with a
  deeply nested footer overflows the stack of the token library's JSON parser before the token is authenticated: a 500
  and about 130 KB of ERROR log for each anonymous request (SEC-2).
- **Five Low findings**: a Recoverable asset's Preview and Face crop are served under the upper-case spelling of the ID
  on a case-insensitive file system (SEC-3); a Guest's album list is not held to Browse (SEC-4); the "Unknown N"
  numbers of unnamed People are drawn from one sequence for all Libraries (SEC-5); the dev and test compose files
  publish PostgreSQL on every interface with a committed password (SEC-6); the audit line writes usernames and typed
  logins into the log, against the guide's own rule (SEC-7).

`docs/READINESS.md` already records the large gaps honestly (no rate limit, no body caps, no CSRF check beyond
`SameSite`, no security headers, logout that revokes nothing, decoders in process). I did not re-report them. Section 3
ends with the places where I think a record understates its gap.

## 2. Architecture overview

**A request.** `App.mainDecorators` wraps every route in `compress`, `requestResponseLogger` and `repoContext`
(`altitude/src/altitude/core/App.scala:226`). `repoContext` clears the thread's `RequestContext` and sets the Library
from the last `/r/<uuid>` of the path. `requireLogin` then authenticates (`decorators.authenticate`,
`routes/decorators.scala:170`): the dev user in dev alone, else the Bearer header, else the `auth_token` cookie. It puts
the token's Permissions for the path's Library into the context and answers a Library the token gives no access to as
a 404. At most one gate follows: `requirePermission`, `requireMember`, `requireAccountCreator`, `requireLibraryCreator`
or `requireAdmin`.

**The session** is a PASETO v2.local token under a key made anew by each process (`service/PasetoService.scala:46`).
It carries the account, its type, its grants and a version. `AccountVersions` (in memory) holds a current and a
revoked-below version for each account: a stale cookie token is rebuilt from the database, a revoked one refused. The
cookie is `HttpOnly`, `SameSite=Strict`, `Secure` by default, 7 days, built in one place
(`routes/web/SessionController.scala:24`).

**Who may do what.** An Admin holds everything by type. A User holds a bitmask of ten Permissions per Library in
`repository_grant`, a Guest holds access alone and sees Browse alone. Rules that depend on the asset (Curate own,
Recycle against a triaged or a sorted asset) are in `service/AssetRules.scala`, called by the service inside its
write's transaction, over rows read scoped to the Library first. A Guest's view is held by `refusedView` (routes that
take the view) and `visibleOnly` (routes that take an asset's ID).

**Library scoping** is the DAO's default (`repositoryScoped`), backed by composite foreign keys and by a file store
laid out per Library (`service/filestore/FileSystemStoreService.scala:154`).

**Where the complexity lies**

- The route count: 184 endpoints in 40 controllers (two endpoints exist in dev alone). The table test carries the
  proof that each has its gate.
- Content serving (`routes/web/ContentViewController.scala`): four data types, three ways in (session, Guest, signed
  URL), and two branches that serve a file by its ID without reading its row (SEC-3 lives there).
- What happens before the login: the token parser, the login form, Setup, the WebSocket handshake. Both Medium findings
  are here, which is where I would keep looking.
- Rules that exist only in a template. The gates are enforced on the server everywhere I tried, but a business rule
  that only decides whether a button shows is not (FM-2 in `review-face-matching.md` is the one confirmed case).

## 3. Bugs and correctness concerns

### SEC-1. Setup accepts a submission from a page of another site

- **Severity:** Medium. **Confidence:** high for the server's behaviour, medium for how many browsers allow it from a
  public page today. **Confirmed by running the app**, and the request shape in an isolated headless Chromium 160.
- **Where:** `altitude/src/altitude/core/routes/web/partial/SetupFormController.scala:70-76` (no login, by design);
  `altitude/src/altitude/core/routes/BaseController.scala:53-59` (`unscrubbedJson`: a missing `Content-Type` is read as
  JSON); `altitude/src/altitude/core/App.scala:221-224` (the start's WARN).
- **Problem:** `docs/READINESS.md` records that Setup "can be won by whoever reaches a fresh instance first", and the
  start's WARN says to run Setup "before anyone else can reach this address". But reaching the address is not needed.
  Setup needs no cookie, so `SameSite` gives it nothing, and a `fetch` whose body is a `Blob` with no type carries no
  `Content-Type`, so it needs no CORS preflight and `unscrubbedJson` reads it as JSON. Any page open in the installer's
  browser can therefore submit Setup, to an instance bound to `localhost` too (the native jar's default). The form's
  `text/plain` variant is refused (400), so the hole is exactly the missing-content-type case.
- **Failure scenario:** a person starts the jar, and before finishing Setup has another tab open on a page that runs
  `fetch("http://localhost:8080/htmx/setup", {method: "POST", mode: "no-cors", body: new Blob([json])})`. The instance
  is set up with an Admin whose password the page chose. The person then sees "Altitude is already set up. Log in
  instead." With DNS rebinding the same page can go on to act as that Admin, since nothing checks the `Host` header.
- **Impact:** the first Admin is someone else's, on an instance the owner believed unreachable. At the least the owner
  must wipe the database; where the address is reachable by the attacker (a LAN, a rebinding page), the instance is
  theirs. The window is short, which is why this is Medium.
- **Caveat:** Chrome's Local Network Access prompt (rolled out from late 2025) asks before a public page reaches a
  loopback or private address. Other browsers vary. I did not test from a public origin.
- **Recommended solution:** the setup token that READINESS already proposes closes it fully. Cheaper and worth doing
  either way: on `/htmx/setup`, `/login` and `/logout` refuse a request whose `Origin` is present and is not the
  server's own (`decorators.isSameOriginOrNone` already exists for the WebSocket), and make `unscrubbedJson` refuse a
  body that is not empty and has no `Content-Type`. The page's own beacon (`static/js/import/upload-run.js:161`) sends
  no body, so it keeps working.
- **Effort:** S (the `Origin` check and the content type), M with the token.
- **Reproduction** (fresh data directory, prod mode, default settings):

```sh
# 1. What a cross-site form with enctype=text/plain sends: refused
curl -s -o /dev/null -w "%{http_code}\n" -X POST -H 'Content-Type: text/plain' -H 'Origin: http://evil.test' \
  --data-raw '{"adminEmail":"e@evil.test","adminName":"Evil","adminUsername":"evil","repositoryName":"Lib X","password":"<pw>","password2":"<pw>"}' \
  http://localhost:8107/htmx/setup                      # -> 400

# 2. What fetch(..., {mode: "no-cors", body: new Blob([json])}) sends: no Content-Type, cross-site headers
curl -s -D - -o /dev/null -X POST -H 'Content-Type:' -H 'Origin: http://evil.test' -H 'Sec-Fetch-Site: cross-site' \
  -H 'Sec-Fetch-Mode: no-cors' --data-raw '<the same body>' http://localhost:8107/htmx/setup
# -> HTTP/1.1 200 OK, HX-Redirect: /r/<new Library>, Set-Cookie: auth_token=...; Secure; HttpOnly; SameSite=Strict
# 3. A login as "evil" with that password is then a 302 into the Library.
```

  In the headless browser, a `file://` page (an opaque origin) with the `fetch` above answered `sent: opaque`, and the
  server logged `Request START - /htmx/setup, POST` and then `Setup refused: the instance is set up already`, a line
  that is reached only after the body was read as JSON.

### SEC-2. A login token with a deeply nested footer overflows the stack before it is authenticated

- **Severity:** Medium (availability and log volume, with no login). **Confidence:** high.
  **Confirmed by running the app**, and the fix below was tried and reverted.
- **Where:** `altitude/src/altitude/core/service/PasetoService.scala:98-127` (`readToken` parses whatever it is given,
  and catches `Exception` alone); `altitude/src/altitude/core/routes/decorators.scala:170-192` (`authenticate`: the
  Bearer header or the cookie, on every gated route, on `/` and on the WebSocket handshake);
  `build.mill:104-107` (jpaseto 0.7.0, whose `jpaseto-jackson` brings `jackson-databind` 2.13.0).
- **Problem:** a PASETO token may carry a footer, a fourth segment that is not encrypted. It is deserialized with
  Jackson before the token is authenticated (the payload I sent is 80 zero bytes, which cannot decrypt, and the parse
  still ran), and Jackson 2.13.0 has no nesting limit (2.15 added one). A footer of
  `{"a":[[[[…` 40,000 levels deep throws `StackOverflowError` inside `readToken`. It is an `Error`, so the `catch`
  does not take it, and the request ends as a 500 whose 1,024-frame stack trace is logged at ERROR. The server takes a
  header of up to about 1 MB, and `PasetoService.MAX_TOKEN_BYTES` (3,950) is checked only when a token is made, never
  when one is read. The application never writes a footer.
- **Failure scenario:** anyone who can reach the port sends `GET /` (or any gated path) with
  `Authorization: Bearer v2.local.<anything>.<base64url of the nested JSON>`, a 107 KB request. Each one is answered
  500 and adds about 130 KB to the log (12 requests grew the log from 0.39 MB to 1.96 MB). At 20,000 levels the first
  requests after a start failed and later ones did not (the compiled frames are smaller); from 40,000 levels every
  request failed.
- **Impact:** an anonymous client turns each request into a larger ERROR entry. `compose.yaml` sets no log rotation
  (recorded in READINESS), so the log's disk fills, and on a small server that is the Data directory's disk too. A 500
  where a 401 belongs, and every such line drowns the real errors. No data is exposed: Jackson maps to plain maps and
  lists, with no polymorphic typing.
- **Recommended solution:** in `readToken`, before parsing, refuse a token longer than `MAX_TOKEN_BYTES` and one that
  does not have exactly three segments. I tried exactly this line and reverted it:

```scala
if token.length > PasetoService.MAX_TOKEN_BYTES || token.count(_ == '.') != 2 then return None
```

  With it, the 20,000- and 300,000-level tokens were answered 302 with no `StackOverflowError` in the log, and a normal
  login and its next request still worked. Also pin `jackson-databind` to a current 2.x in `build.mill`, and add it to
  the Dependencies list of READINESS, which names jpaseto and Bouncy Castle but not Jackson.
- **Effort:** S.
- **Reproduction:**

```python
import base64, subprocess
b64 = lambda b: base64.urlsafe_b64encode(b).decode().rstrip("=")
n = 40000
token = "v2.local." + b64(b"\x00" * 80) + "." + b64(b'{"a":' + b"[" * n + b"]" * n + b"}")
open("hdr.txt", "w").write("Authorization: Bearer " + token + "\n")
print(subprocess.run(["curl", "-s", "-o", "/dev/null", "-w", "%{http_code}", "-H", "@hdr.txt",
                      "http://localhost:8107/htmx/nav/r/<any Library ID>"], capture_output=True, text=True).stdout)
```

  Observed: `500` three times out of three at 40,000, 80,000, 150,000 and 300,000 levels, and in the log, with no
  account on the line:

```
ERROR [UYLLHA] [] altitude.core.routes.decorators$ - Request FAILED - GET /htmx/nav/r/ef79aa46-…
java.lang.StackOverflowError: null
	at com.fasterxml.jackson.databind.deser.std.UntypedObjectDeserializer$Vanilla.deserialize(UntypedObjectDeserializer.java:710)
	at com.fasterxml.jackson.databind.deser.std.UntypedObjectDeserializer$Vanilla.mapArray(UntypedObjectDeserializer.java:863)
	… (1,024 frames)
```

  The same nesting in a JSON body (Setup, anonymous, 62 KB; own password, as a Guest) is handled: ujson does not
  recurse. Only the token path is affected.

### SEC-3. A Recoverable asset's Preview and Face crop are served under the upper-case spelling of its ID

- **Severity:** Low. **Confidence:** high. **Confirmed by test and by running the app** (macOS, APFS). Not reachable on
  a case-sensitive file system, so not in the Docker image on ext4 or xfs. The native jars for macOS and Windows are
  affected.
- **Where:** `altitude/src/altitude/core/routes/web/ContentViewController.scala:72-79` (Preview) and `:100-103` (Face);
  `altitude/src/altitude/core/service/AssetService.scala:387-392` (`requireNotRecoverable`);
  `altitude/src/altitude/core/dao/jdbc/AssetDao.scala:150-162` (`isRecoverable`);
  `altitude/src/altitude/core/service/filestore/FileSystemStoreService.scala:150-152` and `:167-170`.
- **Problem:** for an account that is no Guest, these two branches do not read the row. They ask only "is this the ID
  of a Recoverable asset?", and then open the file the store builds from the ID as the request spelled it.
  `Validators.isUuid` accepts upper-case hex. The database compares the ID exactly, so the upper-case spelling names
  no row and is not Recoverable; the file system folds case, so the same spelling opens the file.
- **Failure scenario:** an Admin deletes an External folder; its assets become Recoverable and READINESS promises that
  "any of a Recoverable asset" is a 404 "to anyone". A User with access to the Library requests
  `/content/r/<repo>/preview/<ID in upper case>` and gets the Preview, cached `immutable` for a year.
- **Impact:** small. A member of the Library sees a Preview or a Face crop of an asset that was removed, which it could
  see before the removal. A Guest's Preview request reads the asset and fails closed (404, tested). The original and
  the edited images read the row and are 404 too. Another Library's files are out of reach: the path is under the
  request's Library.
- **Recommended solution:** lower-case `itemId` once at the top of `getContent`, as `BaseController.uuidsIn` already
  does for the same reason. Better, make the two branches positive checks (the row exists, in this Library, and is not
  Recoverable) rather than "not known to be Recoverable": one primary-key read, which the Guest path already pays.
- **Effort:** S.
- **Reproduction 1**, appended to `RouteTableTests` (it reuses the suite's `recoverableIn` fixture), run with
  `env -u JAVA_HOME make test-focused-controllers`, then reverted:

```scala
test("PROBE: Recoverable content under another spelling of its ID", Focused) {
  val mine = testApp.service.repository.getById(loginAs(AccountType.User, Permissions.all))
  val user = testContext.user

  withServer(App) {
    host =>
      val fx = recoverableIn(fixtures(mine), user)
      // A Preview of the first Recoverable asset, as an import leaves one
      testApp.service.fileStore.addPreview(altitude.core.models.MimedPreviewData(assetId = fx.asset, data = Array[Byte](1, 2, 3)))
      def get(kind: String, id: String): Int =
        requests.get(s"$host/content/r/${mine.persistedId}/$kind/$id", cookies = testContext.cookies, check = false).statusCode
      println(s"PROBE-SEC preview as stored ${get("preview", fx.asset)}, upper case ${get("preview", fx.asset.toUpperCase)}")
      println(s"PROBE-SEC face as stored ${get("face", fx.face)}, upper case ${get("face", fx.face.toUpperCase)}")
      println(s"PROBE-SEC original upper case ${get("file", fx.asset.toUpperCase)}")
  }
}
```

```
PROBE-SEC preview as stored 404, upper case 200
PROBE-SEC face as stored 404, upper case 200
PROBE-SEC original upper case 404
```

- **Reproduction 2**, in the app: add an External folder of three images, wait for the import, delete the External
  folder (`is_recoverable` is then 1 for the three). As a User with no Permission: `GET /content/r/<repo>/preview/<id>`
  is 404, the same with the ID in upper case is 200 with a WebP body; as a Guest both are 404.

### SEC-4. A Guest's album list is not held to Browse

- **Severity:** Low. **Confidence:** high. **Confirmed by running the app.**
- **Where:** `altitude/src/altitude/core/routes/api/AlbumController.scala:17-22` (`getAlbumList`: `album.getAll`, no
  `refusedView`, no view parameter); compare `routes/api/FolderController.scala:29-31`,
  `routes/api/LocationController.scala:26-31` and `routes/web/partial/PeopleActionController.scala:40-56`, which all
  hide what is only in Triage from a Guest.
- **Problem:** the guide says a Guest sees Browse alone. The folder tree, the Location list and the People list follow
  it. The album list returns every album with a count of all its assets, triaged ones included.
- **Failure scenario:** an Organizer makes an album "Secret project" and adds one sorted and two triaged photos. The
  Guest's `GET /api/album/r/<repo>/list` answers `"numOfAssets":3`, while the Guest's search of that album shows 1. An
  album whose photos are all still in Triage is listed by name with its count.
- **Impact:** names and sizes of work in progress reach a client's Guest account. No image is exposed: the search and
  the content routes hold.
- **Recommended solution:** give the list the Browse count for a Guest and leave out an album with no asset in Browse,
  or decide that album names are a Guest's to see and say so in **Rules past the decorators**
  (`docs/requests-and-access.md`). The count mismatch is worth fixing in either case.
- **Effort:** S to M (a second count in `AlbumDao`).
- **Reproduction:** as above; observed `[{"id":"d23c0507-…","name":"Secret project <b>x</b>","numOfAssets":3}]` for the
  Guest, and `data-results-total="1"` from `GET /htmx/search/r/<repo>?albumId=<id>`.

### SEC-5. The numbers of unnamed People are drawn from one sequence for every Library

- **Severity:** Low. **Confidence:** high. **Confirmed by running the app.**
- **Where:** `altitude/src/altitude/core/dao/jdbc/PersonDao.scala:53`;
  `altitude/resources/migrations/sqlite/all.sql:411-413` (`person_label`, a table with no Library);
  `altitude/resources/migrations/postgres/all.sql:418` (`CREATE SEQUENCE person_label`).
- **Problem:** "Unknown N" takes N from a counter of the whole server. Everything else a Library shows is its own; this
  number moves with the imports of every other Library.
- **Failure scenario:** on the scratch instance Library A got Unknown 1 to 5, Library B Unknown 6 and 7, then Library A
  Unknown 8 and 9. An account of A alone learns that two new faces were imported somewhere else between two of its
  own imports, and over time how busy the other Libraries are.
- **Impact:** a side channel across the Library boundary, of volume only. It matters where Libraries are different
  clients, which is the deployment READINESS names.
- **Recommended solution:** number per Library: a counter row for each Library, taken under the lock the insert already
  holds, or the next free number among the Library's own unnamed People.
- **Effort:** S to M (both `all.sql` files and the two DAOs).

### SEC-6. The dev and test compose files publish PostgreSQL on every interface with a committed password

- **Severity:** Low (developer machines only). **Confidence:** high for the files, not tested (Docker was off limits).
  **Confirmed by reading.**
- **Where:** `compose.dev.yaml:14` and `:20`; `compose.test.yaml:11` and `:17` (keys `ports` and
  `POSTGRES_PASSWORD`). `compose.yaml`, the install's own file, publishes no database port and refuses an empty
  password, which is right.
- **Problem:** `"5432:5432"` binds all interfaces. On a laptop on a shared network, the dev database (accounts, password
  hashes, `system.signing_key`, every name and path) accepts the password that is in the repository.
- **Recommended solution:** `"127.0.0.1:5432:5432"` and `"127.0.0.1:5433:5432"`.
- **Effort:** S.

### SEC-7. The audit line writes usernames and typed logins into the log, against the guide's rule

- **Severity:** Low. **Confidence:** high. **Confirmed by running the app.**
- **Where:** `altitude/src/altitude/core/models/AuditEvent.scala:38-42` (`toString`);
  `altitude/src/altitude/core/service/AuditService.scala:41`;
  `altitude/src/altitude/core/routes/web/SessionController.scala:88`.
- **Problem:** `docs/requests-and-access.md` says an account a log line names is its ID, "never a name, a username or
  an email address". The audit line, at INFO in prod, writes `@username` for the actor and the target, and a failed
  login's line writes the login as typed, which is an email address when the person logs in by one, and a password
  when it was typed into the wrong field (READINESS notes that case for the table, not for the log, where it is
  written twice: the WARN and the INFO).
- **Observed:** `Audit: account_created by [472a1c46-…] @admin on [066b27c1-…] @noperm from [127.0.0.1] {…}` and
  `Audit: login_failed by nobody from [127.0.0.1] {"login":"nosuchuser"}`.
- **Recommended solution:** decide which one is the rule. Either log IDs alone in the audit line (the table keeps the
  snapshot), or write the exception into the guide. For the failed login, log the typed text only when it has the shape
  of a username or an email address.
- **Effort:** S.

### Records that understate their gap (not new findings)

- **The session cookie and other services of the same host** (READINESS, Login and sessions: `__Host-`; Web security:
  CSRF, rated LOW). Both speak of "a sibling subdomain". For the deployment the README describes, a home server reached
  as `http://nas:8080`, the nearer case is another port: cookies are not scoped by port, so every other web service on
  that host name is same-site for `SameSite=Strict`, and it also *receives* `auth_token` in each request the browser
  sends it. That token is good for 7 days as a Bearer header and a logout does not end it (confirmed: a copied cookie
  and the same value as `Authorization: Bearer` both answered 200 after `POST /logout`). `__Host-` does not change
  this. The remedy is a host name of its own for Altitude behind the reverse proxy, which `README-DOCKER.md` should say.
- **What a Guest reads by ID** (READINESS, Permissions: "A Guest is served any Face's crop by its ID", LOW). The same
  holds for names: `GET /htmx/people/r/<repo>/p/<id>/title` answered a Guest the name and cover of a Person seen only in
  Triage, and the search results title and the search panel named a Triaged folder by its ID (all confirmed). The IDs
  are random and I found no page that gives a Guest one, so the rating stands; the fix should cover the three routes.
- **No security headers on pages** (READINESS, MEDIUM) lists framing, `nosniff`, referrer and HSTS. Pages and partials
  also carry no `Cache-Control` at all (confirmed on `/r/<repo>`, `/login` and the partials), so the Users page, search
  results and names are left to each browser's and proxy's defaults, and stay in the back-forward cache after a logout.
  `Cache-Control: no-store` on what `requireLogin` answers belongs in the same decorator.
- **Dependencies** (READINESS, Operations and hygiene) does not list `jackson-databind` 2.13.0 (SEC-2), which is the one
  transitive library that parses input before authentication.
- **`plans/todo`**: nothing there touches access or secrets besides `worked-on/encrypted-libraries.md` (a design, not
  code at this commit) and `worked-on/faster-test-password-hashing.md` (tests only; its plan keeps the cost in prod).

### Findings of the sibling reviews on this subject (cited, not repeated)

- **SR-3** (`review-search.md`): a Guest can exhaust the heap through unbounded Search text. I agree with Medium; it
  is the cheapest denial of service a signed-in account has, next to the unbounded JSON body READINESS records.
- **LF-2** and **LF-4** (`review-library-folders.md`): a folder chain of any depth, and the HTTP 500 for an External
  folder named "Root". I confirmed that the 500 carries no stack trace in prod (`Error 500: Internal Server Error`).
- **FM-2** and **FM-6** (`review-face-matching.md`): Discard's "fewer than 3 photos" rule lives in a template alone.
  It is the one case I know where the server does not enforce a control's condition by itself.
- **WE-6** and **WE-4** (`review-watch-external-folders.md`): a Watch folder's server path is shown to every holder of
  Import; the deletion notice walks any directory an Admin names.

### Small observations, not counted as findings

- `GET /setup` keeps serving the Setup form after Setup (200). The submit is refused; the page could redirect to the
  login (`routes/web/SetupController.scala:9-12`).
- A Library's name is unique on the whole server, so a holder of Create Libraries learns from "name taken" whether a
  Library of that name exists that it cannot see. READINESS accepts the same for email addresses; this one is not
  written down.
- A non-Admin holder of Create Libraries can create up to 35 Libraries, and each one takes a grant slot of every
  account whose new-Library switch is on. Those accounts are then skipped, with a WARN alone, for Libraries an Admin
  adds later. No Library can be deleted.
- The geocoder reads its answer whole into memory and follows redirects (`service/GeocoderService.scala:36`, `:64`).
  The URL is an Admin's Setting and the query is encoded, so only an Admin can point it somewhere.
- Run from class directories, `/static/` and `/static/js/` answer a listing of names (200, `application/octet-stream`).
  Every file there is public, and I did not check whether the packaged jar does the same.

## 4. Improvement opportunities

1. **One "untrusted request" decorator for the anonymous routes.** `/htmx/setup`, `/login`, `/logout` and `/api/logout`
   share nothing today but the body limit. An `Origin` check (the function exists) and a `Content-Type` rule there close
   SEC-1 and the login and logout CSRF that READINESS records as LOW, in one place.
2. **Bound and shape-check the token before the library sees it** (SEC-2). `MAX_TOKEN_BYTES` is already the documented
   budget; using it on the way in costs one line.
3. **Normalize an ID where it enters, once.** `uuidsIn` lower-cases, `uuidsOf`, `uuidOf`, `uuid` and the path
   parameters do not. One `Validators.canonicalUuid` used by all of them removes SEC-3 and the class behind it, and
   pairs with READINESS's open item on IDs that are checked as UUIDs only in some routes.
4. **Make the content route's checks positive.** "The row exists and may be shown" is easier to reason about than "the
   row is not known to be forbidden", and it is what the Guest branch already does.
5. **`Cache-Control: no-store` on authenticated pages and partials**, in the security-headers decorator READINESS plans.
6. **Write the Guest rule down per list.** People, folders and Locations hide what is only in Triage; albums do not
   (SEC-4). A table of "what a Guest's list holds" in `docs/requests-and-access.md` would have caught it.
7. **`README-DOCKER.md`: a host name of its own for Altitude.** One paragraph on why a shared host name with other
   services is not isolation for a cookie.

### Worth preserving

- **`RouteTableTests`.** It reads the gates off the instances cask builds, sends each route every account type, and
  fails on a new route with no row. It is the reason this review found nothing in the route layer. Keep its rule that
  a body field is read by its `Api.Field` name.
- **404, never 403, for what an account cannot reach**, with one message per kind of row. I could not tell another
  Library's ID from a random one on any route I tried, including moves and Curation writes.
- **The token as the only thing a gate reads, and the database as the only thing an account write reads.** The
  ceiling of a non-Admin creator held against nine attempts to pass it (an Admin, a Permission it lacks, another
  Library, an unknown Library, the Create Libraries flag, the new-Library grant, each a 403 in the same words).
- **Account versions.** A removed Permission, a deactivation and a reactivation each behaved as the guide says on the
  next request, and the WebSocket handshake checks Origin, login, Library and Permission in that order.
- **The login's equal answers.** An unknown login and a wrong password each took about 57 ms (three runs each, within
  0.5 ms of one another) and answered the same 401.
- **The content headers** (`nosniff`, `Content-Security-Policy: sandbox`, `private`) and the content-sniffed media type.
  An SVG with a script failed to import ("Cannot decode image"), an HTML file named `.jpg` was "Unsupported media
  type", and a file name holding markup came back escaped in the Import history, the grid, the Detail panel and the
  `Content-Disposition` header.
- **`RelPath`**: `..`, an absolute path, an empty segment and an ignored name were each a 400 before the body was read.
- **The login redirect rule**: eight hostile values, none left the site.
- **The prod error answers**: a bare status line for a 400, a 404 and a 500, and the dev routes answer 404.
- **The Docker image**: UID 1000, read-only root, no capabilities, application files owned by root, the environment
  fixed to prod by a system property, and a `.dockerignore` written to keep config and data out.
- **No secret in the repository.** I found none: the session key is per process, the signing key is made at first use,
  and the only committed credentials are the dev and test database passwords (SEC-6) and the smoke scripts' own.

## 5. Testing gaps

1. **Setup from another origin**: a POST with an `Origin` that is not the server's, and one with a body and no
   `Content-Type`, are refused and set nothing up (`SetupFormControllerTests`). The same two for `/login`.
2. **Token shapes**: `PasetoService.readToken` answers `None`, and the route a 401 or a redirect, for a token with a
   footer, a token over `MAX_TOKEN_BYTES`, and a footer nested 50,000 deep (`LoginTokenTests`,
   `LoginControllerTests`). Today's tests cover expired, stale, revoked and undecryptable tokens only.
3. **ID spelling on the content route**: a Recoverable asset's Preview and Face crop under the upper-case ID are a 404.
   The existing Recoverable probe of `RouteTableTests` sends each ID as stored only. On a case-sensitive file system
   the test passes whether or not the bug is there, so assert it on the ID the store is asked for, or normalize first
   and unit-test the normalizer.
4. **A Guest's album list**: an album with only triaged assets, and one with both kinds, against the count the Guest's
   search shows (`AlbumControllerTests`). `PermissionControllerTests` covers the Guest for search, map, People and the
   tree, not for albums.
5. **Two Libraries and unnamed People**: an import into each leaves each with its own run of numbers
   (`RepositoryIsolationTests`).
6. **A Guest and names by ID**: the Person title, the results title and the search panel for a Person and a folder
   that exist only in Triage.
7. **The old cookie after a logout.** It still answers 200 today, which READINESS records. A test that pins this gives
   the planned fix a test to turn green.
8. **Response headers of a page**: no test asserts any header of an HTML page, so the planned security-headers
   decorator has nothing to hold it in place once written.

## 6. Recommended priorities

1. **SEC-2**, today: one line in `readToken` and a pinned Jackson. It is reachable by anyone, with no account.
2. **SEC-1**: the `Origin` and `Content-Type` checks on the anonymous routes now, the setup token with the rest of the
   install work.
3. **SR-3** and the body caps of READINESS: after SEC-2 these are the remaining ways one request, or one cheap script,
   stops the server. A Guest is enough for SR-3.
4. **The security-headers decorator** READINESS plans, with `no-store` for authenticated answers and tests for it.
5. **SEC-3** with the ID normalization (improvement 3), which also retires a READINESS item.
6. **SEC-4 and SEC-5**, before the first client's Guest account exists: they are the two places a Library tells an
   outsider more than Browse.
7. **SEC-6 and SEC-7**: minutes each.
8. Then the READINESS order as written: rate limiting, server-side sessions, re-authentication for an Admin's account
   writes.

## 7. Remaining uncertainties

- **PostgreSQL.** Everything was run on SQLite. `CHAR(36)` comparison, the trailing-space behaviour READINESS records
  and the sequence of SEC-5 were read, not run.
- **Browsers.** SEC-1 was checked for its request shape in headless Chromium 160 from a `file://` page, not from a
  public origin, where Chrome's Local Network Access prompt applies. The cookie's behaviour across ports is standard
  and was not run in a browser. No XSS check was done in a browser: I verified the server's markup (12 pages and
  partials with hostile file, album and search text, none raw) and read every `innerHTML`, `x-html`, `Html(` and
  Alpine or htmx expression that takes a Twirl value. All take IDs, enum names or server-rendered markup.
- **The Docker image and the jars** were read, not built or run (Docker was off limits). SEC-3 on Windows and the
  `/static/` listing in a packaged jar are inferences.
- **Hand-written SQL.** I scanned 230 statements, read the 50 my scan flagged and found each scoped; I did not read the
  other 180 line by line. `RepositoryIsolationTests` was not run.
- **Admin-only routes and other Libraries.** `RouteTableTests` cannot probe them (its probes are a User's). I counted
  cross-Library tests in the Watch folder, External folder, Users and Settings controller suites but did not audit
  them. An Admin reaches every Library, so a slip there is a consistency bug, not an escalation.
- **Concurrency of account writes** (two Admins at once, a login during a password change) was read and its tests
  noted, not raced by me.
- **Signed URLs and the Curation Undo** were read: constant-time compares, a key per purpose, sealed for the Library
  and the account. An Undo of one account was refused for another (run). Nothing signs a content URL yet.
- **Decoders, pixel bombs and upload size** are READINESS's records and I did not test them.
- **jpaseto's order of work** (footer before decryption) is inferred from the stack trace and the result, not read in
  its source.

### State left behind

- No commit. The two experiments (the probe test and `Focused` tags in `RouteTableTests`, the one-line check in
  `PasetoService`) were reverted with `git checkout --`; `git status --short` prints nothing.
- The scratch instance was stopped by its PID and the worktree's Mill daemon shut down. The branch
  `worktree-agent-acd4fd3a7215ed2af` is checked out again.
- Scratch files (two data directories, logs, cookie jars, a headless browser profile) are under
  `/private/tmp/claude-501/s/657177454947/scratchpad/agents/security-permissions/` and nowhere else.
