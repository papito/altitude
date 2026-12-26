# Readiness for live use

What a self-hosted digital asset manager like Altitude (images and video; tens of thousands of assets; Libraries reached
by Admins, and by Users and Guests through Permissions granted per Library) needs before live use, and where the code
stands on each item. It covers security, data safety and operations, not the product feature set.

"Ready for live use" means that strangers, signed-in users with limited roles and uploaded files cannot get what they
shouldn't, and that people's photos and videos do not get lost. Losing data counts as seriously as a security breach.

## Deployment

Altitude targets:

- **Self-hosted, on a LAN or VPN only**, not exposed to the public internet. Login rate limiting and 2FA drop to
  Strongly preferred; authorization and file hardening do not.
- **A semi-pro user who shares with clients.** Share links, the audit log and roles per repository are must-haves.

A client cannot reach a LAN/VPN-only server. Either clients join the VPN (Tailscale node sharing, for example), which
makes them real accounts and puts [User management](#user-management) and [Permissions](#permissions) on the critical
path, or only the share-link path is exposed (Tailscale Funnel, Cloudflare Tunnel). The second is less work and the
usual choice.

## How to read this

- ✅ holds in the code. `[ ]` is a gap, followed by its severity where one is assigned: `[CRITICAL]`, `[HIGH]`,
  `[MEDIUM]` or `[LOW]`.
- `(unconfirmed)` marks a finding that the code makes plausible but nobody has demonstrated.
- `Fix:` gives the recommended fix first, then newer alternatives. `Effort:` is S, M or L.
- Evidence names files and symbols, not line numbers. A change that closes or opens an item updates it here. A closed
  item keeps one or two lines: what holds and what proves it. How it works belongs in its topic guide.

## Scorecard

Graded 2026-11-14 at commit `d76f1aac`, from reading the code; no tests were run. The uncommitted Describe search was
not graded. The grades change only with a new audit, not as items close, so the summaries below are of that day. The
previous audit, 2026-10-11 at `a041215d`, is the "Was" column.

| Grade | Score | Was |
|---|---|---|
| **Ready for live use** (the must-haves) | **4 / 10** | 3 |
| **Engineering quality** of what is built | **8 / 10** | 7 |

The core is excellent: search, the import pipeline, crash recovery, content serving, the Permission model and the tests.
Missing is most of what live use needs around it: sharing, backup, upgrades and installing. Two real defects could lose
photos: a Watch folder that deletes its files does so before the Library's copy is sure to be on the disk, and nothing
finds drift between the database and the files. For a single owner on a LAN with no clients, readiness would be about 5.

| Area at grading | Score | Was | Summary at grading |
|---|---|---|---|
| [Permissions](#permissions) | 8 | 7 | Everything is scoped to the Library, and every route declares and tests who may call it. Left: a repository cache never invalidated, and a Guest is served any Face's crop. |
| [Web security](#web-security) | 7 | 6 | Escaping, SQL and content serving are strong. No security headers or CSP on pages, CSRF rests on `SameSite` alone, and the map attribution renders as HTML. |
| [User management](#user-management) | 6 | 2 | Accounts and grants are managed, audited and race-tested. No way back in for the last Admin, no re-authentication before an Admin's account writes, no groups or account expiry. |
| [Login and sessions](#login-and-sessions) | 5 | 4 | Argon2id, no enumeration, strict cookies, changes reach sessions at once. A mistyped `ENV` turns dev on, no account recovery, and two setups at once can race. |
| [Video](#video) | 5 | 5 | Import, seeking and the player are careful. Only H.264 plays everywhere, nothing transcodes, and a video that cannot play fails with a snackbar. |
| [Malicious files](#malicious-files) | 4 | 4 | Types come from the content, and paths are safe. No size cap, no pixel cap, every image and video subtype accepted, and decoders in the server process with no timeout. |
| [Data safety](#data-safety) | 4 | 3 | SHA-256 duplicates, excellent crash recovery, careful Watch folders. No schema migrations in use, no backup story, and nothing finds drift between the database and the files. |
| [Running and upgrading](#running-and-upgrading) | 3 | 3 | Import failures are recorded. No image, releases or shutdown hook, accepted uploads lost on restart, stack traces in errors, and no search time limit on SQLite. |
| [Sharing with clients](#sharing-with-clients) | 2 | 2 | The URL-signing primitive is solid, but nothing issues, scopes, caps or revokes a share link. |
| Strongly preferred: data and operations ([Library and media](#library-and-media), [Operations and hygiene](#operations-and-hygiene)) | 3 | 3 | Uploads survive a dropped connection, and time handling is good. No export, no phone layout, no HEIC or WebP, no CI, LICENSE or SECURITY.md. |
| Strongly preferred: [Identity and access](#identity-and-access) | 2 | 2 | Failed logins are logged with the client IP and audited. Nothing slows guessing, and there is no 2FA, OIDC, personal API token or group. |

On a separate scale, how well the design leaves room for the [optional](#optional--later) and
[newer](#newer-options-worth-a-look) options: **6 / 10** (was 6). The seams for the login, the queries, the file store,
vector search and read-only mode are clean; much state lives in one process.

---

## Must-have

### Login and sessions

How it works: `docs/requests-and-access.md`.

- ✅ Passwords are hashed with Argon2id at OWASP's minimum cost, at most four at once, so a flood of logins cannot
  exhaust the heap; a bcrypt hash still matches and is replaced at the next login ([PasswordHash], [UserService]
  `rehash`).
- [ ] [LOW] The 50-character limit ([Api] `MAX_PASSWORD_LENGTH`) is tight for passphrases.
- ✅ Altitude writes no bound value, a password hash included, into a log line or an exception's message ([BaseDao]
  `statementFailed`, `trace`; [SqlExplainer] `runnable`). PostgreSQL's own message is the next item.
- [ ] [LOW] PostgreSQL's own error message, which the rethrow keeps, can quote a bound value: the key of a unique
  violation (an email address or a username), the whole row of a NOT NULL or CHECK violation (a password hash included),
  and a value of the wrong type. The account rules and the types are checked before the write, so no known path reaches
  the last two (unconfirmed).
  - Fix: pgjdbc's `logServerErrorDetail=false` on the pool's connections ([TransactionManager] `postgresPool`), as a
    Server restore's connection has it. A value of the wrong type stays quoted.
- ✅ Accounts cannot be enumerated: an unknown login, a wrong password and a deactivated account answer the same 401
  after the same work ([UserService] `loginAndSetUser`). The exception is an account still on a bcrypt hash, which takes
  bcrypt's time.
- ✅ Session cookies are `HttpOnly`, `SameSite=Strict` and, unless configured otherwise, `Secure`, all through
  [SessionController] `authCookie`. A token is 32 random bytes, of which the database keeps only the SHA-256
  ([UserService] `startSession`). Logout is POST-only.
- ✅ Accepted exposure: with `server.secure_cookies=false`, for plain HTTP on a LAN or VPN, the session cookie crosses
  the network in the clear. Every start then logs a WARN ([App] `logStart`), and [README-DOCKER] documents it beside
  HTTPS.
- ✅ A logout, a password change, a deactivation and any other account change reach the account's sessions at their next
  request, and its open sockets at once; a restart logs nobody out ([UserService] `checkToken`, [AccountChanges],
  [LoginSessionTests]). A session lasts 7 days.
- [ ] [LOW] A session has no idle timeout and no sliding renewal, and an account cannot see its active sessions or log
  out everywhere without changing its password.
  - Fix: a `last_seen` on `account_session`, written at most once every few minutes, for idle expiry, and a list of an
    account's sessions on its own page and on the Users page.
- ✅ Setup is refused once the instance is set up, and of two submissions at once only one sets it up ([SystemService]
  `initializeSystem`, [SystemMetadataDao] `setInitialized`, [SystemServiceTests]).
- [ ] [MEDIUM] Whoever reaches a fresh instance first wins Setup: there is no setup token. The start says so in a WARN
  while no Admin exists ([App] `logStart`), and [compose.yaml] publishes the port on every interface of the host.
  - Fix: a one-time setup token printed to the log on an uninitialized start.
- [ ] [HIGH] No way back in for the last Admin: an instance whose only Admin forgets the password has no CLI or variable
  way in, only an edit of the hash in the database. Nor can anyone but an Admin who knows the password start a database
  upgrade ([MigrationService] `adminOf`); until it has begun, the previous version still opens the database.
  - Fix: a CLI (`java -jar altitude.jar reset-admin-password <email>`) or a startup variable that resets an Admin's
    password.
- ✅ The dev login bypass (`dev.user`, `dev.password`) works only in the dev environment ([UserService] `devCredentials`,
  [EnvironmentTests]).
- ✅ No start runs as dev by mistake: an unknown environment name stops the start, `ENV` is not read, and the image
  passes prod as a property, which wins ([Environment] `resolve`, [Dockerfile]).
- ✅ The post-login redirect is a path of this site ([SessionController] `isValidRedirectUrl`).
- [ ] [LOW] Login and logout CSRF are not prevented: another site's form can log a visitor in as another account, or
  POST `/logout`, whose answer clears the cookie. `SameSite=Strict` stops neither.
  - Fix: the `Sec-Fetch-Site` check on writes ([Web security](#web-security)) covers `/login` and `/logout` too.
- [ ] [LOW] The session cookie is `auth_token`, so another service on the same host, or a sibling subdomain, can set or
  shadow it.
  - Fix: the `__Host-` prefix, which `Secure`, `Path=/` and no `Domain` already satisfy.
- [ ] [LOW] A password is 8 to 50 characters with no check against breached or common passwords ([Api] `Constraints`).
  - Fix: a k-anonymity range check against Have I Been Pwned, or a bundled list of the most common passwords, wherever a
    password is set.

Login rate limiting is under [Identity and access](#identity-and-access).

### Permissions

How it works: `docs/requests-and-access.md`, and `docs/database.md` for the scoping of rows.

- ✅ One login and access gate for `/r/:repoId`: an Admin passes for every Library, anyone else for one it holds a grant
  in, read from the database at each request, and an invisible Library is the same 404 as a missing one ([decorators]
  `requireLogin`, `accessibleRepositoryOnly`). Threads inherit no request context ([PipelineUtils] `withContext`,
  [PipelineUtilsTests]).
- ✅ The routes without login are deliberate, and listed as public in [RouteTableTests]. The content route also answers a
  valid signature ([decorators] `requireLoginOrSignature`), though nothing signs a URL yet.
- ✅ Every read and write by ID is scoped to the Library by default ([BaseDao] `repositoryScoped`), and foreign keys over
  the Library and the ID back it up ([all.sql]), but for four references that the code alone checks (**Schema guards**,
  `docs/database.md`). Another Library's ID gets the 404 of an unknown one ([RepositoryIsolationTests],
  [RouteTableTests]).
- ✅ Originals, Previews, edited images and Faces sit behind the same gate, and what is marked for purging is a 404 to
  everyone ([ContentViewController], [AssetService] `requireNotMarkedForPurging`, [ContentViewControllerTests]).
- ✅ Search results, counts, map pins and names all read one scoped relation ([SearchQueries] `matching`); so do People
  lists, bulk actions and an Export ([PersonDao], [ExportService] `contents`).
- ✅ Both WebSockets, the import status feed and the progress feed, open through one handshake that checks the login, the
  Library, the Permission and the `Origin`, and send a socket only what its account may see ([BaseController]
  `feedSocket`, [decorators] `isSameOriginOrNone`, [Progress] `Viewer`). The check trusts the `Host` header, so a
  reverse proxy must pass it through.
- ✅ IDs are UUIDv4 ([BaseDao] `genId`), but they travel in URLs, logs and the DOM, so the scoping above is what blocks
  ID guessing.
- ✅ Every route declares who may call it by a decorator, and one test sends every route every kind of account, an
  anonymous request and another Library's IDs ([decorators], [RouteTableTests]). A Guest sees Browse alone ([decorators]
  `refusedView`, `visibleOnly`), but for the Face crops below.
- ✅ Rules that depend on the asset are checked in the service, in the transaction of the write, and one refused asset
  fails the whole operation ([AssetRules], [AssetPermissionTests]).
- ✅ One active Admin is always left, also under races ([UserDao] `lockActiveAdmins`, [AccountManagementTests]).
  `setPassword`'s use of the lock is not raced by a test.
- [ ] [LOW] The repository cache is never invalidated ([RepositoryService] `getById`). It holds only the Libraries
  found, so it cannot grow from a request's input.
- ✅ The asset API's and Curation's writes refuse an ID that is no UUID before any read ([BaseController] `uuidsOf`,
  `uuidOf`).
- [ ] [LOW] Other IDs from a path or a body (albums, Locations, people, folders) reach a `CHAR(36)` comparison
  unchecked, which PostgreSQL makes as `bpchar`, so an ID padded with spaces finds its row. Each is read after the login
  and scoped to the Library, so no access is gained; the cost is a read per spelling.
- [ ] [LOW] A Guest is served any Face's crop by its ID, one on a triaged or recycled asset too ([ContentViewController]
  `content`), so a Person's cover on a triaged asset is shown in a Guest's People list (unconfirmed for the cover).
  - Fix: answer a Guest a Face's crop only for an asset Browse shows (`visibleOnly` over the Face's asset), and give a
    Guest's People list a cover it may see.

### Web security

- ✅ No GET route changes data but the account's last active Library ([decorators] `rememberRepository`). Every PUT and
  DELETE needs a CORS preflight.
- [ ] [LOW] No CSRF token, and no `Origin` or `Sec-Fetch-Site` check on HTTP writes. `SameSite` does not stop a
  same-site page, such as a sibling subdomain's, and a JSON POST needs no preflight, since a body with no `Content-Type`
  is read as JSON ([BaseController] `unscrubbedJson`). Such a page can save Settings, add an account or resolve a
  Curation set as a signed-in visitor, given the Library ID in the path.
  - Fix: refuse a non-safe method whose `Sec-Fetch-Site` is present and not `same-origin`, and require
    `Content-Type: application/json` on a JSON body.
- ✅ Output is escaped: Twirl escapes by default, raw `Html(...)` is fixed markup and the style guide's own scan, and
  client JS uses `textContent` and `x-text`. Tested for the Import history, the import feed, the search panel's options
  and the page title; the grid, the Detail panel and the album, Location and People lists have no test
  ([ImportControllerTests], [ImportStatusWsActorTests]).
- [ ] [LOW] The Leaflet attribution Setting renders as HTML on both maps ([map-view.js], [location-editor.js]), so an
  Admin could store script that runs for every user.
- [ ] [MEDIUM] No security headers on pages: `nosniff` is set only on content and an Export's downloads, nothing sets
  `frame-ancestors`, `Referrer-Policy` or HSTS, and the reverse proxy recipe of [README-DOCKER] adds none. A cross-site
  frame gets no session, so clickjacking a signed-in page (Purge, Settings) takes a same-site page.
  - Fix: one `securityHeaders` decorator in `mainDecorators` ([App]): `nosniff`;
    `Content-Security-Policy: frame-ancestors 'self'` (an Export's archive is posted into a frame, where Safari drops
    even a download under `'none'`) with `object-src 'none'; base-uri 'none'`; `Referrer-Policy: same-origin`;
    `Cross-Origin-Opener-Policy: same-origin`; `Cross-Origin-Resource-Policy: same-origin` on `/content`; HSTS behind a
    setting. Tests for the headers and for framing.
- [ ] No strict CSP. The standard Alpine build and htmx trigger filters (`hx-trigger="click[…]"` in
  [result_cell.scala.html] and the Import page's) evaluate expressions, 2 templates have inline scripts (`index`,
  `style_guide`), and templates carry inline `style` attributes.
  - Fix: the `@alpinejs/csp` build, the trigger filters rewritten, inline scripts moved into modules or given nonces,
    `script-src 'self'` (all JS is self-hosted), later `require-trusted-types-for 'script'`.
- ✅ Content carries the MIME type that Tika detected, `nosniff` and `CSP: sandbox`, so SVG and HTML are never active
  documents ([ContentViewController] `withContentHeaders`). `text/*` is refused at import, and no ImageIO reader takes
  an SVG.
- [ ] Nothing rejects SVG explicitly, and no test covers it.
  - Fix: reject `image/svg+xml` explicitly. For defense in depth, serve originals from a cookieless sandbox origin
    through the existing signed URLs.
- ✅ Content is never cached by a shared cache, and no URL is ever answered another image's bytes
  ([ContentViewControllerTests], `docs/import.md`).
- ✅ SQL is parameterized: values are bound ([Columns] `literal`), column names checked against the schema, sorts
  whitelisted ([SearchResultsController] `parseSort`).
- ✅ No `X-Forwarded-*` header is read, so none can be spoofed.

### Malicious files

- ✅ Nobody can exhaust the heap with a request body without signing in: the login's and Setup's are limited to 64 KB
  ([decorators] `formPost`, `smallBody`).
- [ ] [HIGH] No size cap on any other body but an Export's form ([ExportController] `MAX_FORM_BYTES`), and no disk-space
  check before an import. [HttpServer] sets no Undertow `MAX_ENTITY_SIZE`. A JSON body is read whole into memory
  ([BaseController] `unscrubbedJson`), so any account, a Guest too, can exhaust the heap with one request and end the
  process. An upload is streamed into staging with no per-file cap ([ImportController] `uploadFile`), and a Watch
  folder's scan copies a file of any size ([WatchFolderService] `take`). Upload threads wait without limit on an import
  queue that backpressures ([ImportService] `upload`), and every route shares them, so enough waiting uploads stall
  every page.
  - Fix: Undertow `MAX_ENTITY_SIZE`, a per-file cap, and a free-space check against a reserve; a test with an oversized
    upload.
- ✅ Types come from the content, by Tika on the UUID-named staged file ([MetadataExtractionService] `detectAssetType`).
- [ ] [MEDIUM] Every `image/*` and `video/*` subtype is accepted, so the decoder surface is wider than needed: JPEG
  2000, HDR, PxM, JBIG2 and PCX (`tika-parser-image-module` brings `jai-imageio-core` and `jbig2-imageio`), plus every
  FFmpeg demuxer. The test media type `"x-none"` is in the production allowlist ([IntakeService]
  `SUPPORTED_MEDIA_TYPES`).
  - Fix: allow named formats only, run FFmpeg with a format whitelist, and drop the JBIG2 and JAI plugins.
- [ ] [HIGH] Pixel and decompression bombs. Dimensions are read from the header before decoding ([AssetService]
  `getDimensionsAndDuration`) but never limited, nor are GIF frames, video dimensions and duration, or the Maximum
  sampled frames Setting. OpenCV's own limit is about 1 gigapixel, 3–4 GB of native memory per decode. An import decodes
  each image three times (faces, measurement, Preview), one per import thread at a time; an Edit's render, a Preview
  after a Server restore, auto-straighten and an Export of an edited photo decode it again, each in a pool of a quarter
  of the cores. The ImageIO fallback, which decodes every GIF, is unbounded, and [AssetWithData] `bytes` reads the whole
  file: one over 2 GiB typed as an image throws an `OutOfMemoryError` whatever the heap (unconfirmed). The stage guard
  catches only non-fatal failures ([PipelineUtils] `guarded`), so that error probably hangs the Library's import
  (unconfirmed), or, on a Pekko dispatcher's thread, stops the JVM.
  - Fix: maximum pixels and side length as Settings, checked in [ExtractMetadataFlow]; the same for video dimensions,
    duration and GIF frames. Set `OPENCV_IO_MAX_IMAGE_PIXELS` to match, size-check the ImageIO fallback, and decode once
    instead of three times. Tests with a large-canvas PNG, a huge GIF canvas and a GIF with millions of frames.
- ✅ No path traversal: staged and stored files are named by server-made UUIDs, and an upload's relative path names
  folders of the Library, never a path on disk ([StagingService] `freshPath`, [RelPath] `segments`). There is no archive
  or sidecar import.
- [ ] File names have no length cap, and neither has the relative path an upload gives a file ([ImportController]
  `uploadFile`).
- [ ] [HIGH] Decoders are not hardened. OpenCV and FFmpeg run in the server process through JNI with no timeout, so a
  crafted file can hang an import, a render or an Export, and a segfault kills the server. FFmpeg opens files with every
  demuxer and protocol ([VideoService] `withGrabber`), and the bundled build has OpenSSL, SRT and libxml2. A hung decode
  holds an import thread, which every Library shares, for good, and stalls its Library's import. The Java parsers have
  no timeout either ([MetadataExtractionService] `extract`, [AssetService] `getDimensionsAndDuration`, [ImageUtil]
  `gifPlayingTimeMs`). For decoder versions, see [Dependencies](#operations-and-hygiene).
  - Fix: a per-asset timeout and `protocol_whitelist=file` now; then decoding in a separate worker process with time and
    memory limits (cgroups or rlimits, seccomp), where `PipelineUtils.stage` is the seam. Newer: libvips through its
    `vips` command, decoders compiled to WASM (Wasmtime, or Chicory on the JVM), gVisor for a decoder container.
- ✅ A file that fails to decode drops only that asset ([PipelineUtils] `guarded`), a crash does not leave the import
  looping, and a staged file does not outlive an upload that fails ([ImportPipelineServiceTests], [ImportServiceTests]).

### Data safety

#### Upgrades of the database

- [ ] [CRITICAL] Nothing tests that an upgraded database has the same schema as a fresh one. A change goes into both
  `all.sql` files and into the steps of a new version (`docs/migrations.md`). `make check` fails when a changed
  `all.sql` comes without a new version ([schema.test.mjs]), but nothing compares the two results except the
  `make-migration` skill's `compare-schemas.sh`, run by hand. [MigrationTests] upgrades a small database of version 1 on
  both engines, then searches it and writes to it. A database from before the freeze is stamped 1 like a frozen one: it
  refuses to start where its `system` table has no `upgrading_to` column or a Setting is missing ([SettingsService]
  `load`), and otherwise fails at runtime on what is missing; the READMEs say to start anew. No test upgrades the
  database of a real release, as there is none yet.
  - Fix: test on both engines that a database upgraded from the frozen `all.sql` files of version 1, which are test
    resources (`schema-scripts/version-1`), has the same schema and seeds as a fresh one.
- ✅ The server upgrades a database that is behind in steps, after an active Admin's login, and goes on where it was cut
  off. SQLite is copied first, and a database that a newer version has touched is refused ([MigrationService] `migrate`,
  `state`; [DatabaseSnapshot]; [MigrationTests], [MigrationServerTests]). How it works: `docs/migrations.md`.
- [ ] [MEDIUM] Nothing makes or checks a backup of a PostgreSQL database before an upgrade: the page shows a `pg_dump`
  command, and an Admin only ticks a box ([MigrationController] `asksForBackup`). On neither engine does the page ask
  for a backup of the Libraries' files, which a step can change too.
  - Fix: show on the page when the last Backup was made, from the `backup` table, and have the server run `pg_dump`
    where it is installed.
- ✅ Startup refuses to create its schema in a database that holds other tables. See
  [Schema migrations](database.md#schema-migrations).

#### External folders and Recoverable assets

How it works: `docs/external-folders.md` and `docs/external-recovery.md`.

- ✅ The Library reads External originals in place and leaves the directory untouched. See
  [The folders are read-only](external-folders.md#the-folders-are-read-only).
- ✅ Before deleting a source, a Watch folder checks listings from every External folder on the server. A missing listing
  blocks deletion, and a possible match protects the file. See
  [Beside an External folder](watch-folders.md#beside-an-external-folder).
- [ ] [LOW] That evidence is as good as what the External folder's own path shows. Where a Watch folder that deletes
  imported files reaches an External folder's directory by a second path that the overlap check misses, a file of it is
  deleted in the cases below. Its content is kept, in the Library that imported it.
  1. The mount shows an outdated listing for longer than the 90 seconds that a file to be deleted rests. Linux's SMB
     client does so while something reads the directory through that mount every half minute (measured: no new file
     listed for ten minutes), and so does a FUSE mount that caches listings, as rclone's does for 5 minutes by default.
  2. A volume is away, the External folder's own or one mounted in its directory, and nothing remembered shows it: the
     volume was never scanned while there, and its mount point has a file of its own; or the file came to the volume
     since, and what stands at its path has the volume's other files (a copy, the other disks of a pool); or a scan took
     its few files for deleted; or another volume has files at the same paths, and a scan took those for the ones it
     knew.
  3. The server may read the directory by the Watch folder's path but never could by the External folder's, as with two
     accounts of one share.
  4. The share hides files from the External folder's path without an error (Samba's `veto files` or `hide unreadable`,
     an access list by account), and no scan ever found them.
  5. The two paths show the file with both a different name and a different time.
  6. The External folder began to show the Watch folder's directory only after it was last listed (a minute before, or
     five times the length of a listing that takes over 12 seconds), or a directory above the file is moved within the
     External folder's while that is being listed.
  - Fix: none in the server. [README-DOCKER] says to give such a Watch folder no second path to an External folder's
    files, which is the remedy for all six, and to mount a share without a cache of its directories (`nohandlecache` for
    SMB on Linux, checked to close the first case; `noac` for NFS, not tried), by an account that may read everything.
- [ ] [MEDIUM] An asset whose file in an External folder is no picture any more, or has become a copy of another
  asset's, stays as it was: an Admin can only delete the file, restore it, or delete the External folder. A directory
  whose files were all rewritten this way also stops the deletion of imported files for good, on the whole server, as
  another volume may be in it. Files rewritten as pictures stop it only until the scans have refreshed their assets, a
  deleted or emptied directory until the scans have removed them, and a Removal hold or a directory that the server may
  no longer list until an Admin decides. Deleting the External folder ends each of these with its Recovery window, or
  sooner by Purge now. Nothing is lost: the imported files stay, and the Watch folder's card and the log say so.
  - Fix: a way to let go of these assets in the dialog of an External folder ([ExternalFolderController]), whose
    note counts them and names the first, and which offers "Retry reading" alone.
- ✅ A walk reports absence only where it had enough visibility to look. See
  [What a walk vouches for](watch-folders.md#what-a-walk-vouches-for).
- ✅ External folder removal requires repeated evidence of absence. Ambiguous moves, unavailable volumes and large losses
  hold removal for review. See
  [Files that moved, changed or are gone](external-folders.md#files-that-moved-changed-or-are-gone).
- ✅ During the Recovery window, a returning file can bring back its asset, memberships, Faces and Edit. Purge waits
  while the file may still be present but unseen. See [A return](external-recovery.md#a-return) and
  [The end of the window](external-recovery.md#the-end-of-the-window).
- [ ] [LOW] A return by picture does not stop an import of the same bytes that has not committed when the return begins.
  Both commit: the returned asset keeps the content it was made from, and the scans take its file as an original
  rewritten with another asset's content (unconfirmed). And a return that fails for another reason, as on a database
  error, keeps the file out of the Library, with a WARN at each scan, until the asset is purged; the file is then a new
  asset ([ExternalReturns]).
  - Fix: none planned: it takes an import of the same bytes within the moment of a return.
- ✅ Editing the External folder path preserves existing assets while the scan verifies the new directory. See
  [An edit of the path](external-folders.md#an-edit-of-the-path).
- [ ] [LOW] While an edited path is wrong, the new files of the directory it leads to are imported as ever. Once the
  path is right, those files count as gone, and an Admin is asked to remove them. Nothing that was in the Library before
  is touched.
  - Fix: let no new file in until the path is proven.
- ✅ Deleting an External folder hides it and keeps its assets recoverable without changing the directory. See
  [Deletion and Restore](external-recovery.md#deletion-and-restore).
- [ ] [LOW] What the Recovery window costs. A Recoverable asset keeps its stored images and its rows until it is purged.
  A deleted External folder keeps its path from a Watch folder until then, and while its drive is away it holds up every
  Watch folder deletion on the server ([ExternalFolderService] `everywhere`); the Watch folder's card says until when. A
  directory with no entry at all is Unavailable while any asset of it is recoverable, so one emptied on purpose stays so
  until an Admin purges its assets now. And no window ends while a directory that may have the file cannot be looked
  into, its drive is away or its External folder is paused, however long that lasts ([ExternalPurges] `heldOpen`).
  - Fix: none planned. Each is the price of purging nothing that may still be there, and Purge now ends it.
- ✅ Refresh keeps the asset ID, memberships and Edit after an in-place rewrite, and the Faces when the picture is
  unchanged. See [A file that was rewritten](external-folders.md#a-file-that-was-rewritten).
- [ ] [LOW] A refresh forgets the old content: a file overwritten by mistake with another picture makes its asset that
  picture's, and nothing brings the old one back. A picture is taken for the same by its dimensions and a perceptual
  hash of 64 bits, so one retouched in a small part keeps the Faces it had, with boxes and vectors of the old pixels.
  - Fix: none planned. The External folder's files are the user's to back up.
- [ ] [LOW] What the removal rules cannot tell. An asset removed wrongly comes back whole where a scan reads its file in
  its External folder within its Recovery window, and is purged after it.
  1. A file both renamed and retagged between two scans or while it is gone, and one that goes to another External
     folder. Each is a new asset, and nothing records that it may be the old one, a Recoverable asset until its window
     ends: a scan looks only among those of its own External folder, and no index finds a Library's by content. A file
     that comes back after its asset was purged is a new asset too, and one moved to a path that no scan reads (an
     ignored name, one too long) is none.
  2. A volume that the server sees as part of the directory's own (a bind mount, a pool such as mergerfs or unRAID's
     shares), files that a share hides without an error, and an older copy of the directory put at its path: what is
     missing is held only where it is many files.
  3. Two files of the same size and modified time that swapped names, or one put in the place of another: each asset
     stays with the other's file.
  4. A directory moved slowly to another disk: the first files to go are removed, up to one less than the limit within
     24 hours and no more than half, before the rest is held, and a slower move is never held. Their assets come back
     once the path is edited to the new place, within their Recovery window.
  5. A directory that the server may not list. A file that went as the directory was closed keeps its asset until an
     Admin decides. But the asset is removed where a scan then saw its file elsewhere and that file goes later, where a
     file moves deeper into a directory closed already, or where one comes into it within a clock tick of the walk on a
     file system with coarse times, as on older Linux kernels ([DirectoryWalk] `lookOf`). Once a file could not be read
     or looked for during a whole day, an Admin's removal takes its asset.
  - Fix: for 1, a return by the perceptual hash and the capture time to the sub-second ([CaptureDateResolver]), and an
    index of a Library's Recoverable assets by content. For 2 and 4, what [README-DOCKER] says: restore an older copy to
    a new path, and pause an External folder before its directory is moved or a disk leaves a pool, or edit its path
    within the window. For 3, the integrity sweep of [Library and media](#library-and-media) over an External folder's
    files.
- [ ] [MEDIUM] External folders were not tried on the storage that people will use. The rules are tested over local
  directories, hard links, copies and, on macOS, disk images. Tried by hand: under Docker on a Linux host, a file system
  mounted and unmounted in place of a drive, one directory mounted at two paths of a container, and an sshfs mount that
  hangs; on macOS, a disk image ejected while the server runs; and the listing alone over NFS, SMB and a pool. Not
  tried: scans, refreshes, removals and returns over a share of another machine or a pool (mergerfs, unRAID), a USB
  drive that is pulled out, NFS with `noac` or `softerr`, and Windows, where a volume is told by its serial number.
  - Fix: take a directory through the life of an External folder once on each of these.
- ✅ An External original is served only from its External folder's directory, through no symbolic link, never by a path
  of the request ([ExternalOriginals] `openOriginal`, [ExternalAssetTests]).
- [ ] [LOW] If a directory above the file, inside the External folder's, is swapped for a symbolic link after the first
  look and back before the second, the file is opened where the link leads, and served. The import's stages open the
  file by its path several times, so there the swap may last longer and stores another file's Faces, dimensions or
  Preview. Either takes someone who can write to the directory and knows the moment.
  - Fix: open each directory from the one above it, following no link (`SecureDirectoryStream`, where the system has
    it), and read from that.
- ✅ The External folder history accepts one exposure: it keeps who acted (name, username, email address), the folder's
  path and the paths of its files, also of what was purged or deleted since. Only an Admin reads it, a trigger refuses
  any update, and the daily prune deletes entries older than the "External folder history (days)" Setting
  ([ExternalHistory] `prune`).

#### Watch folders

How it works: `docs/watch-folders.md`.

- ✅ Uploads and Watch folders keep a Library-owned original, which no change to an asset rewrites. See
  [Import Pipeline](import.md#import-pipeline) and [The Edit](image-edits.md#the-edit).
- ✅ Only an Admin sets a Watch folder's or an External folder's path, and it cannot be one of the app's own directories
  or overlap another scanned one, by real path and by the file system's identity; every scan checks again, and the walk
  stops at an own directory it meets ([PathRules], [OwnDirectories], [WatchFolderServiceTests]). No test has an own
  directory under a second mount: that was checked by hand alone.
- ✅ A Watch folder deletes a source file only where it was told to, after the transaction that says the file is in the
  Library, once the store has the original with its size, and never what the app may have stored ([WatchFolderService]
  `judge`, `isStored`; [FileStoreService] `looksStored`; [WatchFolderDeletionTests]). The original's content is not
  read, so one damaged at the same size is not noticed.
- [ ] [MEDIUM] Two mounts that give one directory different identities (device and inode) are taken for two directories:
  a share mounted twice with separate device numbers (NFS with `nosharecache`, or NFS and SMB), or a file system without
  stable inodes. Nor is a mount of an Object store's bucket recognized, or a copy of a Data directory. A store reached
  this way is scanned as any directory: its files are recognized by their paths and kept, but imported as new photos. A
  single directory of a store (named by the first two characters of an ID) mounted under another name is not recognized,
  so deletion takes the files in it. The Backups' directory is recognized by its path alone while its drive is away or
  does not answer: then mounted elsewhere, inside a Watch folder that deletes, its shared files are deleted as
  duplicates. [README-DOCKER] says to point no Watch folder at a mount of a bucket.
  - Fix: a marker file the app writes into each of its own directories, which the path rules and the walk refuse
    wherever they find it, as they could the marker that a bucket has of each Library.
- [ ] [LOW] Before a Watch folder deletes a file it compares size and modified time with those of the copy it imported
  and does not read it again, so a file rewritten in place under both is deleted unimported. And a directory above the
  file may be swapped for a symbolic link: after the walk, the copy then reads where it leads; after the last check, the
  delete takes a file of that name there (unconfirmed).
  - Fix: compare the source's SHA-256 with the imported asset's checksum before the delete; open the file through a
    directory handle (`SecureDirectoryStream`).
- [ ] [HIGH] A Watch folder deletes an imported file with its stored copy not flushed to the disk and, on SQLite, the
  commit of its import not yet durable. A power cut just after the delete can leave the original in neither the Library
  nor the Watch folder (unconfirmed).
  - Fix: flush the stored original and its directory before the completion commits, and on SQLite make the commit
    durable before a source is deleted.

#### Directories that hang, and file watches

- ✅ A directory on a mount that hangs does not stop what is done with the others: each is asked on a thread of its own,
  for a limited time ([RealPaths], [Listings], [ExternalWatchers]; **A directory that hangs**, `docs/watch-folders.md`).
- [ ] [MEDIUM] The directory of the Watch folder or External folder itself has no such limit. While it hangs, each scan
  of it holds a thread of the import dispatcher, so once as many hang as it has threads (at least 2), every import of
  every Library stops. An add or an edit whose path hangs holds its transaction open, and on SQLite nothing at all is
  written until the directory answers or the server is restarted ([WatchFolderService] `prepare`, `validated`;
  [ExternalRuns] `walk`, [ExternalFolderService] `validated`). The import of an External folder's file hangs with it,
  and so does each request for one of its originals ([ExternalOriginals] `fileAt`). Mount such a directory so that it
  fails rather than hangs (NFS with `soft` or `softerr`).
  - Fix: read the path itself under a limit too, before the transaction, and run a scan's reads of its directory on
    threads that are not the import dispatcher's.
- [ ] [LOW] A watch that hangs holds, until the directory answers or the server ends, three or four threads, on Linux an
  inotify instance with its watches, on macOS an FSEvents stream, and their heap. Each hanging directory leaves one such
  behind. Tried with stand-ins alone, not on a mount whose server is gone.
  - Fix: none planned. The JDK and FSEvents offer no way to end a call that hangs.
- [ ] [LOW] A FUSE mount whose daemon hangs (sshfs, rclone, a pooled file system, the host's directories under Docker
  Desktop) can keep the server from ending, where a watch, a scan or a read is waiting for it: Linux ends no call that
  the daemon has taken and not answered. Tried with the image and an sshfs mount: the process outlived the SIGKILL of
  `docker stop`.
  - Fix: none in the server. [README-DOCKER] says how to end such a mount: kill its daemon, or `umount -f`.
- [ ] [LOW] On Linux the watches of the External folders, one for each directory, count against a limit that all
  programs of the user share (`fs.inotify.max_user_watches`), so other programs may get none.
  - Fix: none in the server, which says in the folder's dialog and the log that the limit is reached. [README-DOCKER]
    says how to raise it. A server run as a user of its own shares it with nobody.

#### Duplicates, the Trash and purging

- ✅ Only a copy of the same bytes is reported as a duplicate, within the Library and outside the Trash: the SHA-256 of
  the file, under a unique index (`asset_01` in [all.sql], [CheckDuplicateFlow]).
- ✅ The Trash exists, and recycling keeps album and Location memberships and People covers, which every way out of it
  puts back ([LiveAssets] `leave`, `rejoin`; [PersonService] `moveCoversOffInTrash`; [LiveAssetsTests]).
- [ ] [MEDIUM] The Trash has no retention or auto-purge. Purge cannot be undone.
  - Fix: a retention Setting and an auto-purge.
- ✅ The web UI confirms a purge and submits what it confirmed; the JSON API expects callers to obtain any needed
  confirmation. See [A purge is held to its count](library-operations.md#a-purge-is-held-to-its-count).
- [ ] [LOW] One Library's purge holds up those of all others, and on an Object store it is slow. The queue takes the
  assets of one purge before those of the next and deletes the files of one asset after another. An asset with one Face
  takes about 9 requests in turn, so at 50 ms each, a Trash of 10,000 assets takes over an hour (calculated, not
  measured). Nothing is lost: the assets are out of the Library at once ([PurgePipelineService], [QueuedPipeline]
  `offerAll`).
  - Fix: delete the files in a stage that works on several assets at once, on a dispatcher for work that waits, and give
    each Library a turn or a queue of its own.

#### Backups

How it works: `docs/backup.md`.

- ✅ The server backs itself up by a schedule or at the press of a button: the database as of one moment and the files of
  every Library on This server, with a SHA-256 of each. `--restore <path>` loads a Backup into an empty server alone and
  checks every file ([BackupService], [ServerRestore]; [BackupServiceTests], [ServerRestoreTests]). A JSON copy moves a
  server between the engines ([JsonCopy]), and the database copy carries the signing key.
- ✅ A restored server deletes nothing in a bucket that the original server may still use, until an Admin has it take the
  files over ([FileStores] `takeOver`, [ObjectStoreRestoreTests]).
- [ ] [MEDIUM] The files of Libraries on Object stores are in no Backup. The Backup page and the READMEs say that the
  bucket needs a copy of its own, but nothing makes one or checks that it is there. After a Server restore, photos
  purged since the Backup have rows and no files, and files added since have no rows.
  - Fix: have a backup copy new files of the bucket too, at the cost of downloading them once; until then the service's
    versioning or replication.
- [ ] [LOW] A server learns that another one has taken over a Library's files only at its next failed request or start,
  so an original server that still runs goes on writing and deleting. The dialog and [README-DOCKER] say to stop it
  first. A copy of the volumes made by hand has the same server ID, so it cannot be told from the original.
  - Fix: look for the marker again every few minutes while a Library is Reachable.
- [ ] [MEDIUM] Nothing reads the shared files of the Incremental backups again before a restore does. One damaged there
  with its size unchanged is taken over by every later Incremental backup, and shows only when a restore refuses it,
  when the original may be gone.
  - Fix: a job that reads the shared files again and compares them with their names. Until then, an Archive backup now
    and then, which takes nothing over.
- [ ] [MEDIUM] A backup that fails, or that never runs as the server is down, shows inside Altitude alone. The Backups
  go to one directory, so a second copy elsewhere is the Admin's to make. They are not encrypted, and hold every photo,
  the password hashes and the signing key; the Backup page and [README-DOCKER] say so.
  - Fix: a web address called after each backup with its outcome (Healthchecks, ntfy); a second destination; encryption
    with a passphrase that the server does not store with the Backups.
- [ ] Backups were not tried everywhere they will run: not on a Linux host, where user 1000 must be able to write to the
  mounted directory, nor with the `linux/amd64` image, nor with the jar on Linux and Windows but for the smoke test of
  [jars.yml]. No script restores on PostgreSQL through Compose, stops the server in the middle of a backup (tried by
  hand), or moves a server to the other engine. (unconfirmed)
  - Fix: run `make smoke-docker` on a Linux machine, for both architectures, and in CI with the image.

#### Crashes, drift and Object stores

- ✅ A crash mid-import leaves consistent rows: each stage is a transaction, and startup empties staging, fails
  interrupted Import files, prunes unfinished imports, requeues purges, renders and Previews, and reconciles stats
  ([App], [ImportService] `failInterrupted`, [PurgeService] `pruneDanglingAssets`; [PurgeServicePruneTests]). A purge
  deletes files before the row. How it works: **Startup**, `docs/runtime.md`.
- [ ] [HIGH] The database and the files can drift apart, and nothing scans for files without rows or rows without files.
  What a purge cannot delete stays marked for purging and is tried again daily and at every start, but these stay for
  good: a version of an image written as its asset was purged, with a crash right after; the images of new Faces that
  have no row, after a crash before their commit or an Object store outage ([FaceRecognitionService] `discardDetected`);
  and an upload that arrives at an Object store long after it was given up. No original or face image is flushed to the
  disk, nor any directory, so a power cut can leave a committed asset whose original is empty or missing; on SQLite,
  `synchronous=NORMAL` can also lose the last commits, leaving their files without rows ([TransactionManager]).
  - Fix: a reconciliation job over `files/`, `preview/`, `display/` and `faces/` that flags orphans and missing files,
    at startup and on a schedule, with an Admin page; fsync for originals and their directories.
- [ ] [MEDIUM] Face images are not written to a temp file and renamed ([FileSystemStoreService] `storeFaceImages`), as
  Previews and edited images are (`storeImage`, which does not flush the directory after the rename). Nothing checks
  free space before accepting work ([Malicious files](#malicious-files)).
  - Fix: temp file plus `ATOMIC_MOVE` for the face images.
- ✅ A full disk during import drops the asset and cleans up, and a scanned file is left as it was, for a later scan
  ([DropCause] `Kind.NoFaultOfFile`). Until there is room, every scan reads each such file again and records it as
  failed.
- ✅ An upload to an Object store arrives whole or not at all, and the staged file is deleted only once the store has
  confirmed it ([ObjectStoreService], [ObjectStoreServiceTests]).
- ✅ A Library uses no bucket that is not its own, and an Object store that is out holds up no other Library but as the
  items below say. An import survives an outage of up to a minute, no outage counts as a file's failed attempt, and no
  Edit is undone by one ([Reachability], [FileStores] `retrying`, [ObjectStoreLibraryTests]; **Object stores**,
  `docs/runtime.md`).
- [ ] [LOW] A bucket replaced by an empty one of the same name while the server runs is used until a request fails or
  the server restarts: what is imported meanwhile is written there, and a purge finds no files, deletes the row and
  leaves the photo in the first bucket.
  - Fix: look for the marker also after a read that finds no object, and before a purge deletes a row.
- [ ] [LOW] The first import, or start, that meets an Object store which accepts connections and never answers holds
  import threads until its requests end: up to a minute for a small file, 10 minutes for a large one's last request, and
  15 seconds for the discard of an import that a stop cut off. Edit renders under way hold their threads, which all
  Libraries share, up to a minute. Page views hold request threads for about 24 seconds in all, so a few pages of images
  can take them all.
  - Fix: uploads on threads of their own, with a limit for each Library, and a limit of the reads under way for
    requests.
- [ ] [LOW] A crash in the middle of an upload in parts, or an abort that fails, leaves its parts in the bucket, where
  no listing of the app shows them and a service may charge for them. [README-DOCKER] tells the operator to set a bucket
  rule that ends such uploads, and nothing checks it.
  - Fix: at the start, abort the uploads in parts of each Library that no import can still own (`ListMultipartUploads`,
    one more right for the key).
- [ ] [LOW] An Object store that refuses reads as too many, or in a way that says nothing about itself, never makes a
  Reachable Library Unreachable ([Reachability] `requestFailed`). An image refused twice is a grey tile with no notice,
  and only DEBUG lines say why.
  - Fix: one WARN for each Object store and reason, at most every few minutes.
- [ ] [LOW] An Object store at an `http` address is taken without a warning ([ObjectStore] `allOf`), though its photos
  then cross the network in the clear. [README-DOCKER] says to use `https`.
  - Fix: a WARN at each start, unless the address is the machine's own.
- ✅ `ClearDb` (`make clear-db`) refuses to run outside dev and takes what it clears from `application-dev.conf` alone
  ([ClearDbTests]).

Accepted uploads lost on restart are under [Running and upgrading](#running-and-upgrading).

### Running and upgrading

How it works: `docs/runtime.md`, and `docs/packaging.md` for the image, the jars and the workflows.

#### Installing and releases

- ✅ Altitude installs under Docker, `linux/amd64` or `linux/arm64`, with `docker compose up`: an ordinary user on a
  read-only root filesystem with no capabilities, and temp files that every start empties ([Dockerfile], [compose.yaml],
  [TempFolder]). The first start downloads the model files (about 1.6 GB), so it needs a route to GitHub and Hugging
  Face, or the files placed by hand ([ModelFiles]). Checked by `make smoke-docker`.
- ✅ Altitude installs without Docker as one jar per platform (`linux-x86_64`, `linux-arm64`, `macosx-arm64`,
  `windows-x86_64`), which binds `localhost` unless told otherwise and names what is missing where it cannot start
  ([Launcher], [NativeLibraries], [SystemLibraries], [README-NATIVE]). Checked by `make smoke-jar`.
- [ ] The image is a local build alone. Nothing publishes it to a registry, so an install clones the sources and builds
  them, and an update is a rebuild. No CI builds it or runs its smoke test, for either architecture.
  - Fix: publish the two-architecture image from CI under versioned tags.
- [ ] The native jars are unsigned, and none is published yet, so an install builds them (`make dist-jars`). A version
  tag drafts a GitHub Release with the four jars, their SHA-256 sums and provenance attestations, which is published by
  hand ([release.yml]). On Windows, Smart App Control, when on, blocks the jar's unsigned DLLs, and [README-NATIVE]
  tells the person to turn it off or to use Docker Desktop. How a person's machine treats a downloaded jar is
  unverified: Smart App Control's block and the step for it, macOS with libraries that are not notarized, and the
  `windows-x86_64` jar on Windows on ARM. A jar concatenates its dependencies' licence and notice files, so which jar
  each text came from is lost ([build.mill] `platformJarRules`), and it does not carry Altitude's own [LICENSE].
  - Fix: put Altitude's LICENSE file in each jar, and a list of the dependencies and their licences beside a release's
    jars. Sign the Windows DLLs (SignPath Foundation signs open-source projects for free) before Apple's notarization,
    which only matters if macOS is seen to refuse the libraries. GraalVM native-image is not practical with javacpp.
- [ ] [HIGH] No release has been made, and there is no changelog. The READMEs say how to upgrade and how to go back,
  which nobody has tried with two releases. The version is in a jar's name and manifest alone ([build.mill]
  `publishVersion`): neither the UI nor the log shows it. The workflows run the Unit, SQLite and JS tests on the four
  systems and the Controller suites on `linux-x86_64`, and never the PostgreSQL suites ([jars.yml]).
  - Fix: the version shown in the UI and the logs, git-cliff or release-please, and the PostgreSQL suites in a workflow.
    Follow the upgrade procedure of both READMEs from the first release to the second.

#### Config, start and stop

- ✅ Config comes from `ALTITUDE_` variables, a file or the defaults, in that order, and a value that would pass for a
  setting by mistake fails the start ([Altitude] `loadConfig`, [StartupConfigTests]).
- ✅ A start that fails ends the process with status 1 and one ERROR line that says why ([App] `main`, [AppStartTests]).
- ✅ No secret ships in code: tokens are random, and the content-signing key is generated once and stored
  ([SystemService] `loadOrCreateSigningKey`).
- [ ] [LOW] [reference.conf] ships `db.postgres.password=dba`. [compose.yaml] never runs on it: it passes the variable
  every time, and an empty password on PostgreSQL fails the start.
- [ ] [compose.yaml] leaves three things to Docker's defaults. It sets no log rotation, so the container's log can grow
  without bound. The PostgreSQL container has 64 MB of shared memory (no `shm_size`), which a parallel build of a vector
  index runs out of: a plain `pg_restore` of tens of thousands of assets failed on `asset_describe` (tried;
  [README-DOCKER] has a way round it), and a parallel query may too (unconfirmed). And it sets no core dump limit
  (`ulimits`).
- [ ] A server that fails to start is restarted without end: [compose.yaml]'s `restart: unless-stopped` has no limit, so
  a container with a misspelled variable restarts every few seconds until someone reads the log.
- [ ] In the image, a `server.port` set in a mounted config file moves the server off the port its `HEALTHCHECK` asks
  and [compose.yaml] publishes ([Dockerfile]). The container then answers nobody and never turns healthy.
- ✅ A stop drains: requests get 10 seconds, and the import, refresh, purge and render queues each finish what they
  accepted within the `pipeline.shutdown_timeout` Setting ([ServerShutdown], [ServerShutdownTests]).
- [ ] [CRITICAL] Accepted uploads are lost on a stop that does not drain: a crash, a kill, a power cut, an
  `OutOfMemoryError`, or a queue that needs longer than the Setting or the grace period. The upload answers 200 once a
  file is queued, not imported ([ImportController] `uploadFile`), imports run on an in-memory `Source.queue`, and
  startup empties staging ([StagingService] `clear`). The loss is reported: startup fails the pending Import files as
  interrupted, and the Import history lists them, to upload again ([ImportService] `failInterrupted`). Files of a Watch
  folder or an External folder are not lost: the next scan reads them again.
  - Fix: durable uploads that keep staged files across a restart and offer the pending Import files again at startup.

#### Queues, memory and locks

- ✅ Purge jobs are durable: what is marked for purging is queued again at startup and daily, but for Recoverable assets
  ([PurgeService] `requeuePurgePending`).
- [ ] The purge requeue loads every pending row into memory at once.
- [ ] [LOW] The changes that can still be undone are held in memory for an hour, the last three of each account in each
  Library, with no cap on their number of assets ([UndoService], [Const] `Undo`). Each asset takes about 120 bytes of
  heap, about 200 with the former date of a date shift (measured apart from the server), so three moves of 100,000
  assets hold about 36 MB. A change of fields holds more, its former texts capped by `MAX_FORMER_CHARACTERS` alone.
  - Fix: a cap on the assets of a change, over which its message offers no Undo.
- [ ] [LOW] A purge's or a refresh's Background task never ends if its queue silently loses one of its assets: the
  queue's last-resort supervision drops an asset that fails outside a stage's guard ([QueuedPipeline]
  `resumeOnFailure`), in the purge queue on an `Error` in one of the first two stages, in the refresh queue when a
  stage's work cannot start or is interrupted. The task shows as stalled and leaves the feed after an hour, and the
  Library's later purges, or the External folder's later refreshes, join it and stall again until a restart
  ([QueueTally]). The asset stays marked for purging until the next start queues it; one lost from the refresh queue is
  not queued again until a restart ([FilesInFlight]).
  - Fix: have the tally fail a task in which nothing has settled for a while, so that the next purge or refresh starts a
    new one.
- [ ] [LOW] A removal of External assets holds the Library's folder tree for its whole transaction ([FolderService]
  `lockTree`), and every import, sort and move of the Library waits meanwhile, on SQLite every write. One of 100,000
  assets, each in an album and at a Location, took 17 s on PostgreSQL on a local SSD ([ExternalAssetService]
  `removeExternalAssets`). A recycle of a whole search and a folder delete hold the tree too, and may take as long
  (unconfirmed).
  - Fix: none planned. Keys of the kept memberships and places over the asset alone, not over its Library too, would
    save about 1.5 s of it.
- [ ] [LOW] A purge and the prune of the Import history may deadlock on PostgreSQL (unconfirmed, by reading alone): the
  delete of an asset clears the asset of each Import file that names it, in the database's own order
  (`ON DELETE SET NULL`, [all.sql]), and the daily prune deletes the files of old Imports in another ([ImportService]
  `prune`). PostgreSQL then fails one of them with an ERROR in the log, and it is done the next day.
  - Fix: before either deletes, lock those Import files in ID order.
- ✅ The history Settings take at most 36,500 days, so no prune computes a date that a database cannot hold ([Settings]).
- [ ] [MEDIUM] A failed import stream is not visible. It refuses every later upload while the health check says ok, and
  each scan of a Watch folder records one failed file in an Import of its own, leaving the file for a later scan
  ([WatchFolderService] `refused`). Automatic restart is dev-only (`dev.restart_pipeline`).
  - Fix: restart a failed queue in production, and say so in the health check.

#### Errors, logs and health

- ✅ No error answer carries a stack trace outside dev ([ServerApp] `debugMode`, [ErrorAnswerControllerTests]).
- [ ] No error handler. An exception a route lets out is answered as the bare text `Error 500: Internal Server Error`,
  to an API or an htmx request too, and logged once with its request ID ([decorators] `requestResponseLogger`,
  [ServerApp] `handleEndpointError`). A failure while the answer's body is written reaches only cask's own handler,
  which prints it to stderr, but for an Export's archive ([ExportStreaming]) and an original ([RangeStreaming]). An
  upload whose body cannot be staged becomes such a 500 ([ImportController] `uploadFile`).
  - Fix: an error handler that answers a generic page or JSON, and catches a failure of the body's write.
- ✅ Logs keep signatures and tokens out: a `/content` request is logged only when it fails, by its path alone
  ([decorators] `requestResponseLogger`, `signedOnly`).
- [ ] [LOW] The request logger writes every other request's path and query parameters decoded, at DEBUG, and
  `allowedOnly`'s refusal writes the path at WARN ([decorators]), so in the text format a signed-in account can put a
  line break in its Search text or in a path and forge a log line. A failure's line is escaped ([decorators]
  `logFailure`), and the JSON format escapes every line.
  - Fix: `Util.printable` over the logged path and query, or log `getRequestURI` as sent.
- [ ] [LOW] A file's name reaches the log as it was sent, so a holder of Import, or whoever writes a file into a Watch
  folder's or an External folder's directory, can forge a log line with a line break: the queue's refusal at WARN
  ([QueuedPipeline] `refused`), a drop at INFO ([AssetErrorLoggingSink]) and the paths that [WatchFolderService] logs. A
  stage's failure ([PipelineUtils] `guarded`), the Import record's lines ([ImportService] `logged`) and the External
  folders' own lines are escaped.
  - Fix: `Util.printable` wherever the pipeline and the Watch folders name a file in a log line.
- ✅ Prod logs to the console at INFO with ISO 8601 times, or as JSON (`ALTITUDE_LOG_FORMAT`, `ALTITUDE_LOG_LEVEL`), and
  a request's lines carry its request ID and its account's ID, never a name or an address ([LogSettings],
  [LogContextControllerTests]).
- [ ] [LOW] What prod logging leaves open. logback is declared twice, as 1.5.16 and 1.5.14 ([build.mill]). A request for
  content or a static file gets no request ID. A line logged off the request thread (the import pipeline, a render, a
  scan, an actor, an open WebSocket) carries neither ID, so an import's lines cannot be tied to the upload that queued
  them.
  - Fix: one logback version; a request ID for every request; the IDs handed to the pipeline with its context
    ([PipelineUtils] `withContext`).
- [ ] [MEDIUM] Once the app is served, the health check always answers `{"status":"ok"}` ([HealthController]), with no
  database, queue or disk check, and the image's `HEALTHCHECK` is this answer.
  - Fix: `/livez` and `/readyz` with a database ping, queue state and free disk.

#### Load

- ✅ Search holds up at scale: cursor paging, capped totals, a PostgreSQL read statement timeout, covering indexes and
  plan tests ([SearchPlans]).
- [ ] [MEDIUM] Nothing limits how many Exports run at once. Each holds its request thread until its last byte is sent,
  also while it waits for a render slot ([ExportStreaming], [ExportService] `renderSlots`), and no write timeout is set,
  so a paused download keeps its thread. The server has 8 request threads per core, and at least 16, shared by every
  route and the health check, so a few long downloads on a small machine, a Guest's included, can stall every page. Each
  Export also holds memory that grows with its number of assets: a zip's entry records alone take about 400 MB for a
  million assets.
  - Fix: a limit on the Exports that run at once, for each account and in all, over which one is refused with a 503, as
    auto-straighten is, and a write timeout. Newer: Java 21's virtual threads for requests
    (`cask.virtual-threads.enabled`), so that a waiting download or upload holds no pool thread.
- [ ] [MEDIUM] SQLite has no search time limit: the read statement timeout Setting is PostgreSQL's alone, so a slow
  search holds one of the read connections (`db.sqlite.read_pool_size`, 4 by default) until it ends.
  - Fix: `Statement.setQueryTimeout` from the same Setting on SQLite, answered as on PostgreSQL.
- [ ] [MEDIUM] The People tab is unbounded ([PeopleActionController]), and the folder tree and the album and Location
  lists come back whole.
  - Fix: paginate the People tab.
- [ ] No index for the file name, size and area sorts ([all.sql]).
- [ ] No committed load-test harness: the search work's check at a million assets was one-off, and there is no HTTP load
  test or import-throughput test. The memory budget of [ImportParallelism] rests on a few one-off imports of
  24-megapixel JPEGs. Outside that budget are SigLIP 2's text tower, about 570 MB from the first description embedded
  (measured once; [DescribeEmbedder]), and the Edit renders and Exports of edited photos, each a pool of a quarter of
  the cores that decode whole originals (unmeasured).
  - Fix: commit a seeding and benchmark harness.

### User management

How it works: `docs/requests-and-access.md`.

- ✅ The Users page manages accounts: every write is [UserService]'s, in one transaction with its audit event, and an
  Admin's edit is saved only over the state its form was opened over ([AccountManagementTests], [UsersControllerTests]).
- ✅ A creator who is no Admin gives only what it holds, never more, whatever the form sends ([UserService] `create`),
  and holds every Permission in a Library it creates ([RepositoryService] `grantNewLibrary`).
- ✅ Accepted exposure: a creator who is no Admin can tell from the Add User form whether an email address or a username
  is taken by an account it cannot see. It needs the message to pick another, and Admins choose who holds Create Users
  and Create Guests.
- ✅ An email address and a username each name one account whatever their case or Unicode form (`account_01`,
  `account_02` in [all.sql]; [UserServiceTests]).
- ✅ Deleting an account never deletes a Library, and keeps every asset, Watch folder and External folder, which become
  the deleting Admin's ([UserService] `delete`, [AccountManagementTests]).
- ✅ An account that can see no Library is answered a plain 404 that says so, not a 500 ([RepositoryService]
  `landingRepositoryOf`).
- ✅ An import in flight escapes no account write ([UserService] `lockImporter`, [AssetImportServiceTests]). Accepted: a
  file whose account was deleted or deactivated while it waited is dropped, not given to the deleting Admin.
- [ ] [MEDIUM] An Admin sets its own password from the Users page without giving the current one ([UserActionController]
  `htmxSetPassword`), though changing it as one's own takes it ([UserService] `changeOwnPassword`), and no account write
  asks for the Admin's password again. A stolen Admin session can lock the owner out.
  - Fix: require the current password when the target is the actor, and re-authentication for an Admin's password, type
    and delete writes.
- [ ] [LOW] Only an Admin deactivates, deletes or sets the password of an account, so a creator who is no Admin cannot
  take back the access it gave ([UserActionController]). Accounts have no expiry either: a client's Guest lasts until an
  Admin deactivates it.
- [ ] [MEDIUM] An account keeps the password its creator typed: nothing makes it choose its own at its next login, so
  whoever added or reset an account knows its password ([UserService] `create`, `setPassword`).
  - Fix: a must-change flag on the account, set by an add and by any password set but one's own, that sends the
    account's next login to the own-password form before anything else and is cleared by the change.
- [ ] [LOW] No invite links: an account is added with a password its creator types and passes on out of band. Effort: M.
  - Fix: a one-time invite link, stored hashed and with an expiry, that the creator copies and the invitee opens to
    choose a password; it needs no SMTP, and an email can carry it once SMTP exists
    ([Operations and hygiene](#operations-and-hygiene)).
- ✅ The `User.forgetMe` stub is gone ([User]).

### Sharing with clients

- [ ] Clients have no way in. On a LAN/VPN-only server, either clients join the VPN, or the share-link path alone is
  exposed ([Deployment](#deployment)).
  - Fix: expose only the share route, through Tailscale Funnel or Cloudflare Tunnel, and document it with the install.
- ✅ The signing primitive is solid: an HMAC-SHA256 over the path and expiry, compared in constant time, that opens one
  item as one data type ([ContentSigner], [decorators] `signedOnly`, [ContentViewControllerTests]).
- [ ] Share links are only half-built. Nothing calls `sign()`. There is no issuer, no expiry cap, no password, no album
  scope and no per-link revocation: clearing `system.signing_key` by hand and restarting revokes every link. Effort: M.
  - Fix: a `share_link` table: asset or album scope, expiry with a server-side maximum, optional password, revoked flag.
    Sign `linkId|path` with a key ID for rotation.
- [ ] Shared originals carry their EXIF and GPS: Previews and Face crops are re-encoded without metadata, but a signed
  original is served as stored. Effort: S–M.
  - Fix: serve shares without metadata by default. `requireLoginOrSignature` ([decorators]) already tells shares from
    owners, so a watermark could also apply to shares only.
- [ ] A signed URL serves an asset in the Trash or in Triage: only a Guest is kept from those ([decorators]
  `maySeeAsset`), and a signed request has no account. LOW while nothing signs a URL, MEDIUM once share links exist.
  (unconfirmed)
  - Fix: share links check that the asset is outside the Trash and Triage, and recycling revokes them.
- [ ] [LOW] The signing key is stored in the clear in the database (`system.signing_key`), so a leaked database or
  backup can sign a URL for any item of any Library, or a Curation Undo ([UndoSigner]) for an account that can curate
  its frames. A forged Undo still restores only frames whose `recycled_at` is the stamp it names.
- [ ] The audit log records the account events alone: logins, account, type and Permission changes, and passwords, each
  with its actor, target and client IP ([AuditService], [AuditEvent]). Recycling, purging in the Trash, Settings saves
  and shares are recorded nowhere, and there is no Admin view of it. The External folder history records those folders
  apart. Effort: M.
  - Fix: record recycle and purge, settings saves and share creation, with an Admin view.

### Video

- ✅ Videos are detected from their content, and audio-only files are refused ([MetadataExtractionService]
  `detectAssetType`, [AssetImportServiceTests]).
- [ ] [CRITICAL] Only H.264 plays everywhere. Nothing transcodes or remuxes, so the original is the only rendition, and
  every `video/*` type is accepted. What plays in browsers as of late 2026:
  - **Everywhere:** H.264 in MP4 or MOV (iPhone "Most Compatible", most DJI and GoPro H.264), VP9.
  - **Partly:** HEVC. Safari yes; Chrome and Edge only with a hardware decoder; Firefox with hardware on Windows and
    macOS, patchy on Linux. This covers iPhone "High Efficiency" (the default), Android HEVC and GoPro HEVC 10-bit.
  - **AV1:** broad, but Safari needs a hardware decoder.
  - **Nowhere:** ProRes, AVCHD `.MTS`/`.M2TS`, XAVC 4:2:2 10-bit, MPEG-2, AVI (MJPEG, DivX, Xvid), WMV/VC-1, 3GP/H.263.
    MKV plays in recent Chromium only.
  - The app's own test fixtures are MPEG-4 Part 2 ([TestVideos]), which no browser plays.
  - Fix: remux first: H.264 or HEVC in TS, MTS or MKV to fragmented MP4 with faststart, copying packets (which also
    saves the extra round trip of a `moov` at the end). Then proxies: an H.264 (OpenH264) or AV1 (SVT-AV1) rendition for
    never-playable and over-bitrate originals, in a durable, lower-priority job queue. The bundled LGPL FFmpeg includes
    `libopenh264`, `libvpx`, `libaom`, `libsvtav1` and `h264_nvenc`, going by the strings in the jar. Newer: on-demand
    HLS or CMAF with fMP4 segments; hardware encoding through NVENC, VAAPI or QSV.
- [ ] [HIGH] A video that cannot play fails silently or opaquely: a snackbar only ([detail-navigator.js]), with no
  poster and no download link in Asset detail. Success fires on `loadedmetadata`, so an unplayable video track with
  playable audio gives a black frame with sound.
  - Fix: the Preview as `poster`, a check of `videoWidth === 0` and `navigator.mediaCapabilities.decodingInfo`, and
    "This browser can't play this format" with a download link to the route that serves an Export's separate files
    (`Urls.Export.file`).
- [ ] [MEDIUM] Codec facts are not stored: [VideoInfo] has size, duration, frame rate and audio, of which only size and
  duration are kept. There is no lower-bitrate rendition, so a 100 Mb/s 4K original streams raw.
  - Fix: probe and store `codec`, `profile`, `pix_fmt`, `color_transfer`, container and bitrate, and derive a
    playability class: universal, HEVC-conditional, never.
- ✅ Seeking works by HTTP range requests, for signed URLs too ([RangeStreaming], [RangeStreamingTests]).
- [ ] Only a single range is served (a 200 for a multi-range request, which the standard allows), and `bytes=5-3`
  answers 416 where RFC 9110 says to ignore it.
- ✅ Ingest and the player are careful: black leaders skipped, rotation applied, a muted-autoplay fallback
  ([VideoService] `previewFrame`, `uprightRotation`; [detail-navigator.js]).
- [ ] HDR and 10-bit video is converted to BGR24 without tone mapping, so HLG and Dolby Vision previews likely look
  washed out (unconfirmed).
  - Fix: tone-map HDR frames before the BGR conversion: `zscale` and `tonemap`, which need an FFmpeg built with zimg
    (the bundled one has `tonemap` but not `zscale`), or a tone curve over the decoded frame in OpenCV.

Decoder limits and timeouts are under [Malicious files](#malicious-files).

---

## Strongly preferred

### Identity and access

- [ ] [HIGH] Nothing slows password guessing but the cost of Argon2id. A failed login is logged at WARN with the client
  IP, escaped, so fail2ban can use the log ([SessionController]); behind a reverse proxy the IP is the proxy's. Each
  also adds an `audit_event` row with up to 64 characters of the login as typed: the table grows without bound under
  guessing, and a password typed into the login field by mistake is kept in it. Nor is a wrong current password slowed
  when one changes one's own ([UserService] `changeOwnPassword`), or the Start form of a Migration, whose refusals are
  logged but not audited ([MigrationController]).
  - Fix: rate limiting per IP and per account (an in-process token bucket, or Bucket4j), over logins and own password
    changes, which also bounds the audit rows; retention for failed-login events.
- [ ] No 2FA: `account` has only `password_hash`, and there is no credential table and no WebAuthn route. Effort: M.
  - Fix: passkeys as the main login through Yubico java-webauthn-server or webauthn4j, with TOTP as a fallback.
- [ ] No OIDC or SSO: `/login` ([SessionController]) is the only login, with no identity provider and no trusted
  forward-auth header mode. Effort: M.
  - Fix: OIDC for Pocket ID, Authelia, Authentik or Keycloak, with just-in-time provisioning; it also hands 2FA and
    recovery to the provider. The seam is there: [UserService] `startSession` does not care how the user was verified.
- [ ] No personal API tokens. A Bearer header is accepted ([decorators] `authenticate`), but its token is a session's,
  taken from the `HttpOnly` cookie, so it dies within 7 days, with no scopes or listing. Effort: M.
  - Fix: hashed opaque tokens, as a session's are: name, scopes such as `repo:read` and `upload`, expiry, last used,
    revoke. Newer: Biscuit tokens for capability-style scopes.
- [ ] No groups: Permissions are granted per account and Library, and no set of accounts shares a grant. Effort: L.

### Library and media

- ✅ Uploads show progress, a dropped connection costs one file, and Cancel or leaving the page closes the Import
  ([upload-run.js], [ImportController] `closeImport`).
- [ ] [LOW] An upload that its page never closes, as when the browser crashes or loses the network, heads the Import
  history as in progress until the next server start ([ImportService] `failInterrupted`): nothing times an Import out.
  - Fix: close an upload's Import that has taken no file for a while, on the daily schedule.
- [ ] A single file's upload cannot resume: a connection dropped at 95% of a large video sends that file again from the
  start. Effort: M.
  - Fix: tus resumable uploads with Uppy on the client, one asset per upload.
- ✅ Photos and videos can be taken out again: an Export streams a selection, a search's results or a folder tree as a
  zip or a tar, or as separate files, and an archive lists what it lacks in `NOT EXPORTED.txt` ([ExportController],
  [ExportService], [ExportControllerTests]).
- [ ] What the Library knows of its assets cannot be exported: albums, People, Locations, shifted dates and the rest of
  the metadata exist only in the database, and XMP is only read on import ([MetadataExtractionService] `extract`). An
  edited photo keeps its original's EXIF alone, not its XMP or IPTC, and an edited TIFF no metadata at all ([ExifCopy]).
  Effort: M.
  - Fix: XMP sidecars in the archive (MWG face regions, Locations, albums, metadata) through the Adobe XMP Toolkit.
- [ ] [LOW] Behind a proxy that talks HTTP/1.0 to the server, an Export that fails midway looks finished, as such an
  answer ends when its connection closes ([ExportStreaming] `disconnect`). [README-DOCKER] says how to set the proxy.
  - Fix: a WARN when an archive is asked for over HTTP/1.0, which names the proxy as the cause.
- [ ] An Export cannot be resumed and shows no percentage. A dropped connection, or a stop of the server, means starting
  over. Effort: M.
  - Fix: as a second way beside the stream, an archive made on the server first, as a Background task with progress,
    after a check for free space; it is then served with byte ranges and deleted after a day.
- [ ] [LOW] A separate file that fails gives no message in the app ([export.js]), and an edited photo that cannot be
  rendered is downloaded as its original without a word, where an archive lists it ([ExportController] `file`).
  - Fix: keep the outcome of each separate file under an ID of the Export, which the page asks for after the last one
    and shows in the snackbar.
- [ ] No near-duplicate detection across the Library. Each still image has a perceptual hash and two Scene embeddings
  ([ImageMeasurement] `hash`, [SceneEmbedder]), but only the Sequence rule compares them, among images in Triage
  ([SequenceRule]). Exact duplicates are under [Data safety](#data-safety). Effort: M.
  - Fix: a Library-wide pass over the DINOv2 embeddings through the engines' vector search, with a review view.
- [ ] No integrity checks: nothing re-hashes stored originals to catch bitrot or flags missing files. An External
  folder's scans find which of its originals are gone or changed, by name, size and modified time, and no more.
  Effort: S–M.
  - Fix: an integrity sweep on the daily schedule ([Altitude]) that re-hashes originals against their SHA-256 checksum,
    run with the reconciliation job from [Data safety](#data-safety).
- [ ] No storage quotas per user or per repository, though per-repository byte counters exist ([StatsService]). They
  count External assets too, whose originals take no room in the Library's Storage, so a quota has to tell the two
  apart. Effort: S.
  - Fix: check the quota from the counters before staging.
- [ ] HEIC, HEIF, AVIF and WebP likely fail to import: an image's size is read by an ImageIO reader before anything
  decodes it ([AssetService] `getDimensionsAndDuration`), and no reader on the classpath takes those formats. Most RAW
  files are likely affected too. iOS Safari usually converts HEIC to JPEG on upload; a Watch folder of an iPhone export
  gets none of that. (unconfirmed) Effort: M.
  - Fix: libheif and libavif (bytedeco, or a `vips` subprocess) and WebP through TwelveMonkeys; consider libvips for the
    whole decode path.
- ✅ Time handling is principled: a wall-clock capture time with the zone deliberately dropped, from ordered sources with
  plausibility checks ([CaptureDateResolver]).
- [ ] `OffsetTimeOriginal` is never read. "Imported:" ([result_cell.scala.html]) shows the server's zone
  (`Util.inServerZone`), the one a Date Imported range cuts its days in, never the viewer's, and without a label.
  Effort: S.
  - Fix: store `OffsetTimeOriginal` (EXIF 0x9011) beside the wall clock; render the import time in the viewer's zone
    with `<time datetime>` and `Intl.DateTimeFormat`.
- [ ] Not usable on a phone. A portrait viewport docks the explorer at the bottom ([explorer-dock.js]), but the CSS has
  no phone layout: its width breakpoints only reduce the nav to icons ([core.css]) and fit the snackbar, the Batch ops
  and one dialog. Touch box selection is off ([box-selection.js]), and detail navigation is arrow keys only
  ([global.js]). Effort: L.
  - Fix: below a breakpoint, stack the explorer or put it in a drawer, wrap the nav, swipe in the detail view, and add
    `accept="image/*,video/*"` to the file input.

### Operations and hygiene

- [ ] No SMTP: there is no mail library, so password resets, invites and job-failure alerts cannot be emailed.
  Effort: M.
  - Fix: Jakarta Mail, once a reset flow exists.
- [ ] No metrics or crash reporting beyond the health endpoint. Effort: S–M.
  - Fix: the OpenTelemetry Java agent for request, JDBC and JVM metrics; Micrometer and Prometheus for queue depth,
    stage latency and drop causes; GlitchTip or Sentry for crashes.
- [ ] Little supply-chain hygiene: a release's jars have attested provenance ([release.yml]), but no workflow checks a
  dependency. GitHub's Dependabot security updates reach the npm lint tooling alone; nothing reads [build.mill] or the
  vendored JS libraries. Effort: S–M.
  - Fix: Renovate, a GitHub Actions job with OSV-Scanner or Trivy, and releases with a CycloneDX SBOM (syft).
- [ ] ONNX Runtime's telemetry, a device ID and usage events sent to Microsoft, is off only where
  `ORT_DISABLE_TELEMETRY=1` is set before its library loads. The image, the build and the jar's launcher set it
  ([Dockerfile], [build.mill] `forkEnv`, [Launcher]). A JVM started some other way, such as the thin jars of
  `./mill altitude.dist` outside the image, runs with it on, and one WARN says so ([SceneEmbedder] `OnnxEnvironment`).
  Altitude sends none of its own. Effort: S.
  - Fix: a start script beside the thin jars that sets the variable, or the launcher as their main class too.
- [ ] No `SECURITY.md`. Effort: S.
- ✅ Altitude is under the MIT license ([LICENSE]).
- [ ] The face model's licence: InsightFace's `w600k_r50` is for non-commercial research, as the [altitude-models]
  README records, so semi-pro use may need a different model. It is downloaded from a third-party mirror on Hugging
  Face, pinned by revision, size and SHA-256 ([ModelFiles] `ModelFile.ArcFace`), and not re-hosted, given its licence.
- ✅ The other models' licences allow commercial use: DINOv2, SigLIP 2 and MediaPipe's Face Mesh V2 are Apache 2.0. Every
  install runs the same files, pinned by size and SHA-256 ([ModelFiles] `ModelFile`, [altitude-models]).
- [ ] Dependencies, as known at grading and not checked against release feeds or advisories (unconfirmed):
  - `tika-core:3.0.0` is in the range of the 2025 Tika XXE advisories. Real exposure is low without the PDF module, but
    scanners will flag it.
  - OpenCV 4.9.0, FFmpeg 6.1.1 and javacv/javacpp 1.5.10 date from early 2024; metadata-extractor 2.19.0 is about 3
    years old.
  - `postgresql:42.7.4` is in the range of CVE-2025-49146, which matters only with `channelBinding=require`.
  - Scala 3.6.3 is neither the LTS nor current.
  - ONNX Runtime 1.31.1 and the vendored sqlite-vector builds also run in process. An ONNX Runtime upgrade is more than
    a version bump: [SceneEmbedder] `OnnxEnvironment` reaches its private members by reflection, and fails the start
    when they are gone (`make smoke-docker` is the check).
  - Fix: bump Tika and the bytedeco natives (javacpp-presets 1.5.11 or later: FFmpeg 7.x or 8.x, OpenCV 4.10+); let
    Renovate and OSV-Scanner keep them current.

---

## Optional / later

| Item | Status | Note |
|---|---|---|
| Native mobile apps with automatic backup | Absent, partial seam | A Bearer token is accepted and the upload routes answer JSON ([ImportController]), but search is HTML only and the token dies with its session. Becomes strongly preferred if positioned against Google Photos. |
| LDAP | Seam exists | [UserService] `startSession` does not care how the user was verified. |
| S3, WebDAV, several storage roots | S3 works | [FileStores] picks the disk or an Object store by Library ([FileStoreService], [ObjectStoreService]), chosen as the Library is created and never changed. A file has the same name in both, so copying the files moves a Library. |
| Permissions per album or folder | Query seam, no model | Every search, count and map query goes through [SearchQueries] `matching`, so an ACL is one more `.filter`; stored counters would leak around it. |
| Encryption at rest | Absent | Volume encryption is enough for This server. The files on an Object store are not encrypted before they are uploaded, so its provider can read them. |
| End-to-end encryption | Absent by design | Conflicts with server-side thumbnails, faces and search. |
| High availability, horizontal scaling | Blocked | A second node would destroy the first's in-flight work, as startup prunes every unfinished import and empties staging. Queues, WebSocket clients, the progress feed's tasks ([ProgressWsActor]), staged files, account-change listeners, the Settings and repository caches and render retries are process-local, every process scans every Watch folder and External folder, and SQLite has one writer. The PostgreSQL side is ready: `FOR UPDATE`, ordered stat locks, race-safe key creation. |
| Multi-tenant isolation | Seam exists | `repository_id` on every table; `repoContext`. |
| Webhooks, plugins | Partial seam | One `.alsoTo` sink in [ImportPipelineService] ([AssetErrorLoggingSink]), and [StatsService] `transition`, which every recycle, restore, sort and purge calls; no domain event bus. |
| Opt-in anonymous telemetry | Absent | Fine for privacy. ONNX Runtime's own is under [Operations and hygiene](#operations-and-hygiene). |
| Asset versions, edit history | Partial | A still image's Edit is non-destructive, and the server keeps the current one alone ([AssetEditService]). There are no versions of an original: `asset_01` is unique by checksum, and originals are write-once, a good base. |
| Watermarking | Seam exists | `requireLoginOrSignature` tells shares from owners. |
| C2PA / Content Credentials | Absent, preserved | Originals are stored byte for byte, so any manifest survives; nothing reads it. |
| Hardware-accelerated transcoding | Absent | There is no transcoding to accelerate yet ([Video](#video)). |
| Maintenance or read-only mode | Seam exists | Read-only transactions on both engines ([TransactionManager]); a global switch in `withTransaction` plus a decorator. |
| Hosted SaaS | Out of scope | It would add legal pages, GDPR data export and deletion, tenant isolation, billing and abuse handling (CSAM obligations included), and email deliverability. |

## Newer options worth a look

Passkeys and OIDC are under [Identity and access](#identity-and-access); `Sec-Fetch-Site`, a strict CSP, Trusted Types
and the cross-origin headers under [Web security](#web-security); decoders out of process under
[Malicious files](#malicious-files).

| Option | Status |
|---|---|
| User content from a separate sandbox origin | Mostly covered: `CSP: sandbox` and `nosniff` on content give an opaque origin on the same host, most of the benefit. |
| libvips | No ImageMagick to replace (OpenCV with an ImageIO fallback); libvips would also bring HEIC and AVIF. |
| AVIF or JPEG XL derivatives | Absent; there is a 200 px WebP preview and the original, and for an edited asset a WebP Display image. A mid-size display rendition of every image matters more than its codec. |
| Litestream for SQLite | Compatible (WAL, [TransactionManager]), undocumented. |
| pgBackRest or WAL archiving for PostgreSQL | Compatible with the pgvector PostgreSQL 18 image, which [compose.yaml]'s `postgres` profile runs; undocumented. |
| restic or Kopia for originals | Very compatible: write-once, ID-named files. |

---

## Priority order

Entries name items above and leave this list when their items close.

1. **Near-term hardening:** an error handler ([Running and upgrading](#running-and-upgrading)); the security headers and
   the `Sec-Fetch-Site` check ([Web security](#web-security)); size caps and a max-pixels Setting
   ([Malicious files](#malicious-files)); SECURITY.md, Renovate, OSV-Scanner
   ([Operations and hygiene](#operations-and-hygiene)).
2. **Before real data:** the test of an upgraded schema, and an upgrade from each release, on both engines; originals
   flushed before their import commits ([Data safety](#data-safety)); staged uploads kept across a restart
   ([Running and upgrading](#running-and-upgrading)).
3. **Before clients:** share links, and an audit log beyond the account events
   ([Sharing with clients](#sharing-with-clients)); a video fallback (poster and download), then remuxing and a proxy
   queue ([Video](#video)).
4. **Later:** passkeys or OIDC through Pocket ID; decoders out of process (libvips) or in a WASM sandbox; HEIC through
   libheif; a strict CSP with Alpine's CSP build and Trusted Types; the OpenTelemetry Java agent; cosign and provenance
   for a published image; tus through Uppy; XMP sidecar export; a mobile layout.

[README-DOCKER]: ../README-DOCKER.md
[README-NATIVE]: ../README-NATIVE.md
[Dockerfile]: ../Dockerfile
[compose.yaml]: ../compose.yaml
[build.mill]: ../build.mill
[LICENSE]: ../LICENSE
[jars.yml]: ../.github/workflows/jars.yml
[release.yml]: ../.github/workflows/release.yml
[all.sql]: ../altitude/resources/migrations/postgres/all.sql
[reference.conf]: ../altitude/resources/reference.conf
[Altitude]: ../altitude/src/altitude/core/Altitude.scala
[ServerShutdown]: ../altitude/src/altitude/core/ServerShutdown.scala
[LogSettings]: ../altitude/src/altitude/core/LogSettings.scala
[TempFolder]: ../altitude/src/altitude/core/TempFolder.scala
[NativeLibraries]: ../altitude/src/altitude/core/NativeLibraries.scala
[Launcher]: ../launcher/src/altitude/launcher/Launcher.java
[SystemLibraries]: ../altitude/src/altitude/core/SystemLibraries.scala
[EnvironmentTests]: ../altitude/test/src/altitude/core/unit/EnvironmentTests.scala
[StartupConfigTests]: ../altitude/test/src/altitude/core/unit/StartupConfigTests.scala
[ClearDbTests]: ../altitude/test/src/altitude/core/unit/ClearDbTests.scala
[AppStartTests]: ../altitude/test/src/altitude/core/unit/AppStartTests.scala
[ServerShutdownTests]: ../altitude/test/src/altitude/core/integration/ServerShutdownTests.scala
[ErrorAnswerControllerTests]: ../altitude/test/src/altitude/core/controller/ErrorAnswerControllerTests.scala
[LogContextControllerTests]: ../altitude/test/src/altitude/core/controller/LogContextControllerTests.scala
[Api]: ../altitude/src/altitude/core/Api.scala
[App]: ../altitude/src/altitude/core/App.scala
[Const]: ../altitude/src/altitude/core/Const.scala
[Environment]: ../altitude/src/altitude/core/Environment.scala
[ImportStatusWsActorTests]: ../altitude/test/src/altitude/core/unit/ImportStatusWsActorTests.scala
[ProgressWsActor]: ../altitude/src/altitude/core/actors/ProgressWsActor.scala
[Progress]: ../altitude/src/altitude/core/models/Progress.scala
[ExternalFolderController]: ../altitude/src/altitude/core/routes/web/partial/ExternalFolderController.scala
[BaseDao]: ../altitude/src/altitude/core/dao/jdbc/BaseDao.scala
[PersonDao]: ../altitude/src/altitude/core/dao/jdbc/PersonDao.scala
[SystemMetadataDao]: ../altitude/src/altitude/core/dao/jdbc/SystemMetadataDao.scala
[UserDao]: ../altitude/src/altitude/core/dao/UserDao.scala
[Columns]: ../altitude/src/altitude/core/dao/sql/Columns.scala
[SearchQueries]: ../altitude/src/altitude/core/dao/sql/search/SearchQueries.scala
[AssetWithData]: ../altitude/src/altitude/core/models/AssetWithData.scala
[User]: ../altitude/src/altitude/core/models/User.scala
[VideoInfo]: ../altitude/src/altitude/core/models/VideoInfo.scala
[DropCause]: ../altitude/src/altitude/core/pipeline/DropCause.scala
[PipelineUtils]: ../altitude/src/altitude/core/pipeline/PipelineUtils.scala
[PipelineUtilsTests]: ../altitude/test/src/altitude/core/unit/PipelineUtilsTests.scala
[QueuedPipeline]: ../altitude/src/altitude/core/pipeline/QueuedPipeline.scala
[QueueTally]: ../altitude/src/altitude/core/pipeline/QueueTally.scala
[CheckDuplicateFlow]: ../altitude/src/altitude/core/pipeline/flows/CheckDuplicateFlow.scala
[ExtractMetadataFlow]: ../altitude/src/altitude/core/pipeline/flows/ExtractMetadataFlow.scala
[BaseController]: ../altitude/src/altitude/core/routes/BaseController.scala
[decorators]: ../altitude/src/altitude/core/routes/decorators.scala
[AssetRules]: ../altitude/src/altitude/core/service/AssetRules.scala
[AssetPermissionTests]: ../altitude/test/src/altitude/core/integration/AssetPermissionTests.scala
[RangeStreaming]: ../altitude/src/altitude/core/routes/RangeStreaming.scala
[ExportStreaming]: ../altitude/src/altitude/core/routes/ExportStreaming.scala
[HealthController]: ../altitude/src/altitude/core/routes/api/HealthController.scala
[ContentViewController]: ../altitude/src/altitude/core/routes/web/ContentViewController.scala
[ExportController]: ../altitude/src/altitude/core/routes/web/ExportController.scala
[ExportControllerTests]: ../altitude/test/src/altitude/core/controller/ExportControllerTests.scala
[ImportController]: ../altitude/src/altitude/core/routes/web/ImportController.scala
[MigrationController]: ../altitude/src/altitude/core/routes/web/MigrationController.scala
[SessionController]: ../altitude/src/altitude/core/routes/web/SessionController.scala
[PeopleActionController]: ../altitude/src/altitude/core/routes/web/partial/PeopleActionController.scala
[SearchResultsController]: ../altitude/src/altitude/core/routes/web/partial/SearchResultsController.scala
[MigrationServerTests]: ../altitude/test/src/altitude/core/controller/MigrationServerTests.scala
[MigrationTests]: ../altitude/test/src/altitude/core/integration/MigrationTests.scala
[SystemServiceTests]: ../altitude/test/src/altitude/core/integration/SystemServiceTests.scala
[UserActionController]: ../altitude/src/altitude/core/routes/web/partial/UserActionController.scala
[AccountManagementTests]: ../altitude/test/src/altitude/core/integration/AccountManagementTests.scala
[AssetImportServiceTests]: ../altitude/test/src/altitude/core/integration/AssetImportServiceTests.scala
[UsersControllerTests]: ../altitude/test/src/altitude/core/controller/UsersControllerTests.scala
[AccountChanges]: ../altitude/src/altitude/core/service/AccountChanges.scala
[AssetService]: ../altitude/src/altitude/core/service/AssetService.scala
[AssetEditService]: ../altitude/src/altitude/core/service/AssetEditService.scala
[ExportService]: ../altitude/src/altitude/core/service/ExportService.scala
[AuditService]: ../altitude/src/altitude/core/service/AuditService.scala
[ContentSigner]: ../altitude/src/altitude/core/service/ContentSigner.scala
[FolderService]: ../altitude/src/altitude/core/service/FolderService.scala
[ImportPipelineService]: ../altitude/src/altitude/core/service/ImportPipelineService.scala
[PurgePipelineService]: ../altitude/src/altitude/core/service/PurgePipelineService.scala
[BackupService]: ../altitude/src/altitude/core/service/backup/BackupService.scala
[ServerRestore]: ../altitude/src/altitude/core/service/backup/ServerRestore.scala
[JsonCopy]: ../altitude/src/altitude/core/service/backup/JsonCopy.scala
[PurgeService]: ../altitude/src/altitude/core/service/PurgeService.scala
[ExternalAssetService]: ../altitude/src/altitude/core/service/ExternalAssetService.scala
[IntakeService]: ../altitude/src/altitude/core/service/IntakeService.scala
[LiveAssets]: ../altitude/src/altitude/core/service/LiveAssets.scala
[ImportService]: ../altitude/src/altitude/core/service/ImportService.scala
[WatchFolderService]: ../altitude/src/altitude/core/service/WatchFolderService.scala
[ExternalFolderService]: ../altitude/src/altitude/core/service/ExternalFolderService.scala
[ExternalOriginals]: ../altitude/src/altitude/core/service/ExternalOriginals.scala
[MetadataExtractionService]: ../altitude/src/altitude/core/service/MetadataExtractionService.scala
[DatabaseSnapshot]: ../altitude/src/altitude/core/service/migration/DatabaseSnapshot.scala
[MigrationService]: ../altitude/src/altitude/core/service/migration/MigrationService.scala
[FaceRecognitionService]: ../altitude/src/altitude/core/service/FaceRecognitionService.scala
[PersonService]: ../altitude/src/altitude/core/service/PersonService.scala
[RepositoryService]: ../altitude/src/altitude/core/service/RepositoryService.scala
[StagingService]: ../altitude/src/altitude/core/service/StagingService.scala
[PathRules]: ../altitude/src/altitude/core/service/scan/PathRules.scala
[RealPaths]: ../altitude/src/altitude/core/service/scan/RealPaths.scala
[Listings]: ../altitude/src/altitude/core/service/scan/Listings.scala
[OwnDirectories]: ../altitude/src/altitude/core/service/scan/OwnDirectories.scala
[DirectoryWalk]: ../altitude/src/altitude/core/service/scan/DirectoryWalk.scala
[ExternalRuns]: ../altitude/src/altitude/core/service/scan/ExternalRun.scala
[ExternalReturns]: ../altitude/src/altitude/core/service/scan/ExternalReturns.scala
[ExternalPurges]: ../altitude/src/altitude/core/service/scan/ExternalPurges.scala
[ExternalHistory]: ../altitude/src/altitude/core/service/scan/ExternalHistory.scala
[FilesInFlight]: ../altitude/src/altitude/core/service/scan/FilesInFlight.scala
[ExternalWatchers]: ../altitude/src/altitude/core/service/scan/ExternalWatchers.scala
[StatsService]: ../altitude/src/altitude/core/service/StatsService.scala
[SystemService]: ../altitude/src/altitude/core/service/SystemService.scala
[UndoService]: ../altitude/src/altitude/core/service/UndoService.scala
[UndoSigner]: ../altitude/src/altitude/core/service/UndoSigner.scala
[UserService]: ../altitude/src/altitude/core/service/UserService.scala
[VideoService]: ../altitude/src/altitude/core/service/VideoService.scala
[FileStoreService]: ../altitude/src/altitude/core/service/filestore/FileStoreService.scala
[ObjectStore]: ../altitude/src/altitude/core/service/filestore/ObjectStore.scala
[ObjectStoreService]: ../altitude/src/altitude/core/service/filestore/ObjectStoreService.scala
[Reachability]: ../altitude/src/altitude/core/service/filestore/Reachability.scala
[FileStores]: ../altitude/src/altitude/core/service/filestore/FileStores.scala
[ObjectStoreServiceTests]: ../altitude/test/src/altitude/core/integration/ObjectStoreServiceTests.scala
[ObjectStoreRestoreTests]: ../altitude/test/src/altitude/core/integration/ObjectStoreRestoreTests.scala
[ObjectStoreLibraryTests]: ../altitude/test/src/altitude/core/integration/ObjectStoreLibraryTests.scala
[FileSystemStoreService]: ../altitude/src/altitude/core/service/filestore/FileSystemStoreService.scala
[TransactionManager]: ../altitude/src/altitude/core/transactions/TransactionManager.scala
[SqlExplainer]: ../altitude/src/altitude/core/transactions/SqlExplainer.scala
[CaptureDateResolver]: ../altitude/src/altitude/core/util/CaptureDateResolver.scala
[ImageUtil]: ../altitude/src/altitude/core/util/ImageUtil.scala
[ExifCopy]: ../altitude/src/altitude/core/util/ExifCopy.scala
[DescribeEmbedder]: ../altitude/src/altitude/core/util/DescribeEmbedder.scala
[ImportParallelism]: ../altitude/src/altitude/core/util/ImportParallelism.scala
[ModelFiles]: ../altitude/src/altitude/core/util/ModelFiles.scala
[altitude-models]: https://github.com/renegade-otter/altitude-models
[PasswordHash]: ../altitude/src/altitude/core/util/PasswordHash.scala
[RelPath]: ../altitude/src/altitude/core/util/RelPath.scala
[ContentViewControllerTests]: ../altitude/test/src/altitude/core/controller/ContentViewControllerTests.scala
[LoginSessionTests]: ../altitude/test/src/altitude/core/integration/LoginSessionTests.scala
[ImportControllerTests]: ../altitude/test/src/altitude/core/controller/ImportControllerTests.scala
[ImportServiceTests]: ../altitude/test/src/altitude/core/integration/ImportServiceTests.scala
[WatchFolderServiceTests]: ../altitude/test/src/altitude/core/integration/WatchFolderServiceTests.scala
[WatchFolderDeletionTests]: ../altitude/test/src/altitude/core/integration/WatchFolderDeletionTests.scala
[ExternalAssetTests]: ../altitude/test/src/altitude/core/integration/ExternalAssetTests.scala
[RouteTableTests]: ../altitude/test/src/altitude/core/controller/RouteTableTests.scala
[ImportPipelineServiceTests]: ../altitude/test/src/altitude/core/integration/ImportPipelineServiceTests.scala
[PurgeServicePruneTests]: ../altitude/test/src/altitude/core/integration/PurgeServicePruneTests.scala
[LiveAssetsTests]: ../altitude/test/src/altitude/core/integration/LiveAssetsTests.scala
[RepositoryIsolationTests]: ../altitude/test/src/altitude/core/integration/RepositoryIsolationTests.scala
[UserServiceTests]: ../altitude/test/src/altitude/core/integration/UserServiceTests.scala
[BackupServiceTests]: ../altitude/test/src/altitude/core/integration/BackupServiceTests.scala
[ServerRestoreTests]: ../altitude/test/src/altitude/core/integration/ServerRestoreTests.scala
[TestVideos]: ../altitude/test/src/altitude/test/TestVideos.scala
[result_cell.scala.html]: ../altitude/views/htmx/result_cell.scala.html
[core.css]: ../altitude/static/css/core.css
[global.js]: ../altitude/static/js/global.js
[upload-run.js]: ../altitude/static/js/import/upload-run.js
[map-view.js]: ../altitude/static/js/map/map-view.js
[location-editor.js]: ../altitude/static/js/fragments/location-editor.js
[export.js]: ../altitude/static/js/fragments/export.js
[box-selection.js]: ../altitude/static/js/search-results/box-selection.js
[detail-navigator.js]: ../altitude/static/js/search-results/detail-navigator.js
[SettingsService]: ../altitude/src/altitude/core/service/SettingsService.scala
[Settings]: ../altitude/src/altitude/core/models/Settings.scala
[ImageMeasurement]: ../altitude/src/altitude/core/util/ImageMeasurement.scala
[SceneEmbedder]: ../altitude/src/altitude/core/util/SceneEmbedder.scala
[SequenceRule]: ../altitude/src/altitude/core/util/SequenceRule.scala
[SearchPlans]: ../altitude/test/src/altitude/core/integration/SearchPlans.scala
[RangeStreamingTests]: ../altitude/test/src/altitude/core/unit/RangeStreamingTests.scala
[explorer-dock.js]: ../altitude/static/js/common/explorer-dock.js
[schema.test.mjs]: ../scripts/checks/schema.test.mjs
[HttpServer]: ../altitude/src/altitude/core/HttpServer.scala
[ServerApp]: ../altitude/src/altitude/core/ServerApp.scala
[AssetErrorLoggingSink]: ../altitude/src/altitude/core/pipeline/sinks/AssetErrorLoggingSink.scala
[AuditEvent]: ../altitude/src/altitude/core/models/AuditEvent.scala
