# Runtime: config, Settings, start and stop

How the server is configured, what an Admin tunes while it runs, how it uses the Object stores, and the order in which
it starts and stops. Read it before you add a config key, an environment variable or a Setting, make a request to an
Object store, or change the logging, the model files, a startup task or `Altitude.cleanup`. What a person who installs
Altitude may set is in [README-DOCKER.md](../README-DOCKER.md) and [README-NATIVE.md](../README-NATIVE.md).

## Do

- **Make what an Admin may tune a Setting, never a config key.** A config key is for what the process needs before its
  database is open, or what the machine alone decides.
- **Read a Setting when it is needed, never in a constructor**, and all those of one operation from one snapshot. A
  value that is kept goes stale with no error (**Reading a Setting**).
- **Seed a new Setting in both `all.sql` files**, even one of a single engine: the start fails on a Setting with no row
  (**Adding a Setting**).
- **Refuse a bad value by throwing, before anything is opened**, with a message that names the variable and the key.
  `App.main` logs it and exits with status 1. Never log a bad value and go on.
- **Read the process environment nowhere new.** A key takes its variable through `environment.conf`, so a test can pass
  its own variables to `Altitude.loadConfig`.
- **Never let `compose.yaml` pass a variable empty**: that is an empty value, not the default. The PostgreSQL password
  alone is passed so, for the start to refuse it.
- **Put what the server must finish or close into `Altitude.cleanup`, at its place in the order**, never into a JVM
  shutdown hook: all hooks run at once, beside the drain of the queues (**Shutdown**).
- **Hand the instance to whatever runs during the start or the stop.** `App.altitude` waits there for the start itself.
- **Read a development-only key through `Environment.devSwitch` or `devSetting`**, and gate whatever else exists in dev
  alone by `Environment.isDev`.
- **Before you reword a log line of the start, the stop or a queue, search `scripts/smoke-*.sh` for its text.** The
  smoke tests find lines by it, and no Scala test tells you.

## Config & Environments

The environment is the `altitude.env` system property, else `ALTITUDE_ENV`, else prod (`Environment.resolve`). A new
`Makefile` target that starts the server or the tests sets `ALTITUDE_ENV`: without it, `./mill altitude.run` is a prod
start, which ignores `application-dev.conf` and keeps its data under `out/`, beside the compiled classes.

| Environment | Its config, the first that has a key winning | A relative path is under |
|---|---|---|
| dev | the `ALTITUDE_` variables, `application-dev.conf`, `reference.conf` | the working directory |
| prod | the `ALTITUDE_` variables, the file `ALTITUDE_CONFIG` names or else `application.conf` beside the jar, `reference.conf` | the jar's folder |
| test | the values of `Altitude.testConfig`, `CONFIG_FORCE_` variables, `reference.conf` | the working directory |

- A value that must differ in tests goes into `Altitude.testConfig`. The test `reference.conf` cannot override a key,
  since the main one is ahead of it on the classpath.
- **A config key and a Setting never share a path**, such as `a.b` and `a.b.max`. HOCON holds a value or an object at a
  path, so a number left in a config file for the Setting hides the key. `import.parallelism.max`, the one key that caps
  a Setting (for a machine no Admin tunes), has this trap, and is read by `ImportParallelism` alone.
- `make clear-db` reads `application-dev.conf` and no variable. It does not clear a dev server that was started with
  `ALTITUDE_DATA_DIR` or an `ALTITUDE_DB_` variable, nor what a Library has in a bucket.
- **Read an Object store from `app.objectStores`, never from `app.config`.** The operator names each one, so its keys
  have no line in `environment.conf`: the config file takes them from variables of the operator's own, as
  `${ALTITUDE_…}`. `ObjectStore.allOf` checks them all, and `Altitude.prepareConfig` then drops the section from the
  config, which the actor system also gets and can be set to log.
- **An Object store's name is its identity.** Libraries record it, people see it and forms send it, so no Object store
  may be called "This server".
- **Never put a refused value of an Object store, or the config library's own parse error, into a message or a log
  line.** Either can hold a secret key.

**Environment variables.** The lines of `environment.conf` are those that set a key. The others:

| Variable | Read by | To know |
|---|---|---|
| `ALTITUDE_ENV`, `ALTITUDE_CONFIG` | `Environment.resolve`, `Altitude.configFile` | Empty counts as unset. The image passes the property, so the variable cannot change its environment, but a misspelled one still stops the start |
| `ALTITUDE_LOG_FORMAT`, `ALTITUDE_LOG_LEVEL` | `LogSettings` | Empty counts as unset (**Logging**) |
| `ALTITUDE_PLATFORM`, `ALTITUDE_VERSION` | `build.mill` | **Packaging** (`docs/packaging.md`) |
| `ALTITUDE_SOURCE_DIR` | the tests that read the sources | Set by the test module's `forkEnv` |
| `ALTITUDE_PUBLISH_PORT` | `compose.yaml` | The host's port, which the container never sees |
| `ORT_DISABLE_TELEMETRY` | ONNX Runtime's library as it loads | Set by `forkEnv`, the `Dockerfile` and the launcher, as the JVM cannot (**Scene embedding**, `docs/sequences.md`) |

### Import off

`import.enabled=false` is for a server that only shows what it has. It holds for every Library, and is read once, at the
start (`Altitude.isImportEnabled`).

- **Routes.** `App.importRoutes` leaves out those of the Import page and of Watch folders, so each answers 404, and leads
  the page's old address to Browse. Put any new route that brings assets in there.
- **Scans.** The rounds of Watch folders and External folders are stopped before they start (`ScanRounds.stop`). So there
  is no round and no watch, and a Restore or an edit starts no scan. Every External folder shows as paused.
- **Models.** `NoSceneEmbedder` stands in for the Scene models. Missed faces are not looked for, as that would load the
  face models. The Describe model opens at the first description, as ever.
- **No scan and no Recovery window takes an asset away.** The window of an asset of a live External folder ends only once
  this server has walked the directory (`ExternalPurges`), which it never does. Those of a deleted External folder end by
  the clock, in the daily job alone.
- **What waits for a scan goes on waiting**, as with a paused External folder: an Edit of an asset whose original could not
  be read is rendered after a restart, or once Import is on.

### Adding a config key

1. `altitude/resources/reference.conf`: the default, and a comment with its meaning and its variable. People who install
   the jar are sent to this file.
2. `Const.Conf`: the constant that the code reads it by.
3. A check, where a bad or empty value would pass for a good one: a function in the `Altitude` companion beside
   `serverPortOf`, called in `prepareConfig`.
4. A key that gives the server a directory to empty or write into: `OwnDirectories.of`, so that no Watch folder or
   External folder can be that directory. In the image only `/data`, `/models` and `/tmp` can be written.

With an environment variable, also:

1. `altitude/resources/environment.conf`: `key=${?ALTITUDE_…}` and no default. Tests do not read this file, so a key
   that a test run takes from the environment has the line in `reference.conf` too, as `models.dir` does.
2. `StartupConfigTests`: the test that each variable sets its key, and one for what the check refuses.
3. Where a person may set it under Docker: `compose.yaml`, with a default or with no value (it is then passed only when
   set), a commented line in `.env.example`, and `README-DOCKER.md`.

### Development-only keys

The `dev.*` keys are set in `application-dev.conf`, which is not in git. `application-dev.conf.example` lists them.

- They are read once, at the start, and `make watch` does not watch the file: a change waits for the restart that an
  edit of a watched source brings.
- `dev.user` and `dev.password` skip the login. Never repeat their values in a doc, a log, a commit or an answer.
- `dev.sql_explain`: **SQL explain log** (`docs/database.md`). `dev.restart_pipeline`: **Import Pipeline**
  (`docs/import.md`).

The controller tests run as `test`, where `App` has no dev route. They reach one through a `cask.Main` of their own
(`DevApp`, in the controller tests' package).

## Logging

Which file a JVM logs by is decided outside the application:

| File | Who logs by it |
|---|---|
| `logback.xml` | Whatever names no other: the image, the platform jars, a dev start outside Mill |
| `logback-dev.xml` | What Mill runs, by `forkArgs` in `build.mill`. The two variables change nothing in it |
| `logback-test.xml` | The tests, by the test module's `forkArgs`. It silences the application |

- Logging can have no config key: logback configures itself at the first logger, before any config is read. Hence the
  two variables of `LogSettings`, which is part of logback's own start: nothing in it may log, or touch an object that
  does.
- A new logging variable is a `LogSettings.Setting` that `requireValid` checks, with a definer and a `<define>` in
  `logback.xml`. `compose.yaml` passes it with no value.
- **A new appender in `logback.xml` also joins the logger `altitude.core.LogSettings.unselected`.** Otherwise logback
  warns of it, and one warning makes it print its whole status ahead of the first line of every start.
- **Keep the client of the Object stores (`org.apache.hc`, `software.amazon.awssdk`) at WARN or above in every
  configuration**, whatever the level asked for: below it writes the headers of its requests, with the access key and
  the signature.

What is logged of a request: **Request Lifecycle** (`docs/requests-and-access.md`).

## Model files

`ModelFile` pins the name, URL, size and SHA-256 of each model, and a start downloads the missing ones before anything
can need one (`ModelFiles.ensure`).

- **The pins are the trust anchor.** A new set is a new release tag of `renegade-otter/altitude-models`
  (`ModelFile.TAG`) with new pins, never a changed release. ArcFace alone is no part of it: its licence forbids
  re-hosting, so it comes from `maze/faceX` at `ModelFile.FACEX_REVISION`. A file in place is checked by its size alone,
  so a server that has the old one would keep it.
- Read a model from `ModelFiles.path`, never from the classpath.
- One Models directory serves the dev server, every worktree and every test bundle. Whatever writes there holds its lock
  file (`LockFile.locked`).
- The tag, the number of files and their sizes are also written in **Models** of [README.md](../README.md), in
  `README-DOCKER.md` and, as about 1.6 GB, in `README-NATIVE.md`, `README-TESTING.md`, `reference.conf` and the
  `Dockerfile`.

## Object stores

A Library on an Object store has a state in memory (`FileStores.stateOf`). One on This server has none and is always
Reachable. The bucket has a marker of each Library, `<Library ID>/library.json` with its ID and the server's, left there
as the Library is created, once the Object store has stored, read, listed and deleted a test file
(`ObjectStoreService.prepare`). A check looks for it, and nothing but a check changes the state.

| State | When | A read, a write or a delete |
|---|---|---|
| Not checked | since the start, or since the Library was first asked about | waits for the check, 15 seconds from then at most. Only so many wait at once (`WAITERS_AT_ONCE`), and the others fail at once, or a page of images would hold the request threads of every Library |
| Reachable | the marker was found | goes through |
| Unreachable | a request failed and the check after it too, or the marker is missing, unreadable, another Library's or another server's | fails at once with an `ObjectStoreException`, whose reason tells whether it needs an Admin or may pass by itself |

- **Every request for a Library's files goes through `ObjectStoreService.call`**, which asks the state first and tells
  it of a failure. Only the check, the requests of a Library that is being created and those of a takeover go past it. A
  new request that did so could write to a bucket that is not the Library's.
- A check is made at the start, after a failed request of a Reachable Library, and 30 seconds after each check of an
  Unreachable one. In the first minute of an outage that may pass by itself they are 10 seconds apart, the last 5
  seconds before its end, as the uploads that wait give up then (`Reachability.WRITE_PATIENCE`). So a Library comes back
  by itself, also once somebody has put the bucket or the keys right. The config is read at the start alone: a name that
  it does not have stays an Unreachable Library until the next start.
- A request that fails because there were too many (`Throttled`), or for a reason that says nothing about the Object
  store (`Other`), starts no check.
- `FileStores.onChange` tells of each change, on the thread of the check. A listener only queues the work that waits for
  a Library's files: its purges (`PurgeService.requeuePurgePending`), its Edits that are not rendered
  (`EditRenderService.requeuePendingRenders`) and its scans (`scanLibrary`). It never uses the files itself. The
  progress feed tells the open pages (**The progress actor**, `docs/progress.md`).
- **Refuse work that somebody asks for with `FileStores.refuseUnreachable`** before it begins, as an upload, an Export
  and Scan now do. A Library that is not checked yet passes.
- **Before work passes over a file that it cannot read, call `FileStores.requireStillReachable`**, as an Export's archive
  does. It waits for the check that the failed read has started, and throws unless the Library is Reachable. Without it
  an outage looks like one faulty file after another.
- **Run a write that somebody waits for through `FileStores.retrying`**, which tries it again for a minute and holds no
  thread meanwhile (**An Object store that is out**, `docs/import.md`).
- **A bucket that is swapped while the server runs is noticed only at the next failure or start.** A missing object
  starts no check, as it says nothing of the bucket by itself.

**Which server uses a Library's files.** Two servers that run on copies of one database would delete each other's files,
as each purges what its own rows mark, replaces edited images and discards unfinished imports. So the marker names the
server that uses them, by its ID (`SystemService.serverId`). A restored server gets an ID of its own
(`ServerRestore.adapt`), and finds the Library Unreachable (`Reason.OtherServer`). An Admin has it take the files over
(`FileStores.takeOver`). That marks every Edit of the Library to be rendered again, as the other server may have
replaced the images, then writes the marker anew and has the Library checked. The original server finds out only at its
next failed request or start, so the dialog says to stop it first. A copy of the volumes has the same ID, so it cannot
be told apart from the original.

## Settings

A **Setting** is a row of the `setting` table, which an Admin edits on the Defaults page. The companion of
`models/Settings.scala` is the registry. A Setting's scope is Server, one value for the whole server, or Library: each
Library follows the saved value, the Default, unless it has a Library override, a row of `setting_override` saved on
its Library overrides page. Saving the Default's value there deletes the row, and so does a null, which follows the
Default as it is at the save. `SettingsService` (`Altitude.settings`) holds the Defaults and every Library's overrides
as one immutable state, replaced whole by a load or a save.

- A Live setting is used from the next operation that reads it: an import under way takes a change at its next stage. A
  Restart setting waits for the next start. `import.parallelism` is the only one, as it sizes a dispatcher that the
  actor system is built with. Nothing already stored is computed again: Faces keep their tier, and People and
  Sequences their members.
- A Setting is stored and shown as the text that was saved. So write a number as a plain decimal everywhere, `0.00009`
  and never `9.0E-5`, and compare two values by `SettingType.same`.
- A browser sends nothing for an unchecked box. So a form that shows Flags names those it showed checked in the hidden
  field `flagsShown` (`includes/shows_flags`), and only those count as `false` where the body leaves them out. A page
  opened while a Flag was off so never turns it off again.
- **A rule between two Settings** (`CrossRule`) is judged on every Library's values as they would be saved: the
  Defaults, with its overrides over them. It is reported on its `field`, or on its `other` where only that one's value
  changes and the rule has words for it. The changed ones are those whose value differs, as Defaults sends every field
  and Library overrides sends a reverted one even at the value it has. A Default that would break a rule against
  a Library's override of the other Setting is refused under that Default, naming the Library with the tightest bound,
  unless the new Defaults break that rule too with a tighter bound: their own error shows then. On Library overrides, a rule between a Library setting and a Server setting is reported on the Library setting, as
  the page shows no Server setting. The External folder history is held so to 0 or at least the recovery window
  (**The Settings**, `docs/external-recovery.md`).

The page is **Settings screen** (`docs/ui/pages.md`).

### Features

A **Feature** (`models/Feature.scala`) is a part of the app that a Library can be without: Triage, Folders, Albums,
Locations or People. Its switch is a Library setting of the group Features, which the registry makes from the enum. The
New library dialog asks which Features the Library has (`includes/feature_fields`), and the choices that differ from the
Defaults are stored as Library overrides with the Library (`SettingsService.chooseFeatures`). Setup does not ask: the
first Library follows the Defaults.

- **Ask `app.settings.library.has(Feature.X)`** on the server and in a template, and `context.hasFeature` in a script of
  the main page. The body lists the Features that are on (`data-app-features`).
- **Refuse, never widen.** A Feature's own routes (`Feature.paths`) answer 409 in words while it is off, and so does a
  search or a Batch op that names something of it (`SearchRequestParser.featuresOf`, `BatchOp.feature`). A route of a
  Feature under another path calls `requireFeatures`. The client drops from an old link what is off
  (`FEATURE_PARAMS`, `js/stores/search-params.js`): add a new parameter there too.
- **Folders, Albums, Locations and People keep everything while they are off.** The operations on assets go on keeping
  their folders, memberships, Faces and counts right, so nothing has to be repaired when the Feature is back.
- **With Folders off, assets still have a folder, but nothing names one or asks for one.** An upload takes no
  destination. A Watch folder keeps the one it has, also through an edit. The scans of External folders go on, while
  their routes are refused as the folder tree's are. A page that says where files are asks `ImportService.placeOf`.
- **Turning Triage off sorts everything in Triage, for good** (**Triage turned off**, `docs/organizing.md`). Turning
  People on starts a scan for the faces that were missed (**The scan for missed faces**, `docs/faces.md`).
- **What a change of the switch sets off is a listener of `SettingsService.onFeatures`.** It runs after the commit, on the
  thread of the save, once for each Library whose Features have changed, by its own save or by one on Defaults.

A new Feature is a case of the enum, its seed in both `all.sql` files and in `TestSettings`, its name in `Const.features`,
and a row of traces in `FeatureControllerTests`, whose tests then cover its routes, searches and pages.

### Reading a Setting

A Server setting is read from `ServerSettings`, a Library setting from `LibrarySettings`: the values of the Library
bound to the thread. Reading one where no Library is bound throws (**Thread handoffs**, `docs/concurrency.md`).

| Reader | Takes it from |
|---|---|
| A service or a controller | `SettingsService` (`app.settings`, or a parameter of a service that names what it needs): `server` or `library`, once as the operation begins: one `extractFaces`, one Video, one Curation set |
| A class that needs only the values of one scope; a timeout or an interval | a function, called each time: `() => LibrarySettings` (`VideoService`), `() => ServerSettings` (`GeocoderService`), `() => app.settings.server…` (the queues, the rounds of scans) |
| `TransactionManager` | `() => Option[ServerSettings]` (`settings.serverIfLoaded`), as the migration runs transactions before the Settings are loaded |
| A DAO | its caller, as an argument (`FaceDao.searchClosestFaceMatches`) |
| The reader of a Restart setting | `settings.atStartup.server`. `settings.defaults` holds the saved value, which is not running yet |

### Adding a Setting

1. `models/Settings.scala`: the name, a `SettingDef` in `all`, whose order is the screen's, and the typed accessor in
   the class of its scope, `ServerSettings` or `LibrarySettings`: one in the other fails at the first load. A Setting
   is Library unless no Library is bound where it is read (a transaction as it opens, a queue, a schedule of every
   Library) or it is the server's policy, such as where the map sends its requests. Those, and a Restart setting, are
   `scope = Server`. Its bounds are its `SettingType` (an `Integer` is 32 bits, so a size in bytes ends at 2 GB), and a
   rule between two Settings is a `CrossRule` of a `Relation`. The help says what 0 means and whether what is already
   stored changes.
2. Its row in both `all.sql` files, `value` and `default_value` alike. One of a single `engine` has its row on both: the
   other engine neither shows nor saves it.
3. A database without the row no longer opens (`Settings missing from the database: …`) and has to be recreated
   (**Schema migrations**, `docs/database.md`): tell the developer. The PostgreSQL test database is one too (**Settings
   in a test**, `docs/testing-patterns.md`). Retiring a Setting, or making it Server, has no such cost, as a leftover
   row or override is only a WARN. A tighter bound, or a new rule between two Library settings, can make a Library's
   stored override invalid, and the start then fails until it is fixed.
4. `TestSettings.seeds`, or every unit suite that builds a snapshot fails, and the seeds test of `SettingsServiceTests`.

The forms render whatever the registry holds, the notice of a Restart setting included. A new `SettingType` needs its
input in `htmx/settings_form.scala.html` and its JSON type in `SettingsFormController.text`.

## Startup

`App.start` prepares the database, builds the instance and runs the startup tasks, and only then does `App.serve` serve
the app, so no request reaches its routes before they are done. The HTTP server starts listening then too, unless the
start needs the migration page. In that case it listens from step 4 below, and `MigrationApp` answers
(**Route Layout**, [requests-and-access.md](requests-and-access.md)) until `App.serve` replaces it with the app. The
server and its port stay the same, so no connection is refused in between, and a request under way at the switch is
finished by `MigrationApp`.

**With `--restore <path>`**, and `--skip-damaged` if wanted, `App.main` runs a Server restore in place of the server, and ends
the process with status 0 or 1 (**The command**, [backup.md](backup.md)). It takes no other arguments, so a misspelled one never
starts a server. The restore shares step 1 below (`App.prepare`), but loads neither OpenCV nor FFmpeg and downloads no model. A
new step that both need goes there.

What decides where a new step goes:

1. `TempFolder` prepares its folder before any library spools a file. The logging variables are checked next, so that a
   bad one fails the start before anything is unpacked, and then `NativeLibraries` unpacks before any library loads.
2. `ObjectStore.allOf` and `Altitude.prepareConfig` check the whole config before a database is opened or a download
   starts. A check that came later would report a mistake only after the Migration, which can take hours.
3. OpenCV and all of FFmpeg load, so a missing system library fails the start before a database is created or migrated, and
   not at the first Video. A data step can use both.
4. `App.prepareDatabase` brings the database to this build's schema version (see the table below). It has connections
   and an actor system of its own. When the Migration is done, it closes the sockets of the migration feed
   (`MigrationFeed.close`), then the connections and the actor system, before the instance opens its own. What only
   the instance needs comes after this step.
5. The Settings load once the schema exists at this build's version, so whatever reads one is built after that.
6. The model files come before the actor system: a failed download then leaves no thread that keeps the process up.
7. The embedders come before the services, so a Scene model that does not open fails the start and never an import.
8. The stop's cleanup is registered as soon as there is an instance, so a stop during the startup tasks drains too.

What step 4 does depends on the state of the database (`MigrationService.state`). How the Migration itself runs is in
[migrations.md](migrations.md).

| The database | The start |
|---|---|
| Missing or empty | Leaves it to the instance, which creates the schema |
| At this build's schema version | Goes on |
| Behind | Serves the migration page and waits for an Admin to start the Migration |
| Behind, with a Migration that was cut off | Serves the page and resumes the Migration at once |
| Behind and not set up yet | Migrates at once without the page, as there is no Admin. If the Migration fails, so does the start |
| Newer, or partly upgraded by a newer build | Fails, and changes nothing |

If a Migration fails while the page is served, `MigrationApp.run` waits for an Admin to try again.

In dev, `SqlDebugService.start` runs before everything below (**SQL explain log**, `docs/database.md`).

Ahead of the startup tasks, `FileStores.start` has the Libraries on Object stores checked in the background. A task that
uses the files of one waits for its check (**Object stores**).

The startup tasks, in order:

1. `BackupService.startup` marks a backup that a stop cut off as failed, before anything can start another.
2. `ImportService.startup` fails the Imports that a stop cut off, before anything is offered to the import queue, and
   `pruneDanglingAssets` discards their unfinished assets. After a Server restore, it first waits up to 15 seconds for
   the check of each Library on an Object store that has such assets. The External folder history is pruned next
   (`ExternalFolderService.pruneHistory`), as the Import history is in `startup`, so a server restarted more often than
   daily keeps both within their Settings.
3. `deleteSpentFolders` follows, as an Import in progress holds its folder (**Spent folders**,
   `docs/library-operations.md`).
4. `requeuePurgePending`, `requeuePendingRenders` and `PreviewService.queueMissing` queue in the background, with no
   account: no request asked for this work, and a Library has no owner to stand in. The third queues the Previews that a
   Server restore did not have (**What differs on the restored server**, [backup.md](backup.md)). The purges and the
   renders of a Library that is not Reachable are queued once it is, as all Libraries share the queues. Folders that
   these purges empty go with the next daily sweep. The daily job queues the purges again too (`Altitude.runDailyTasks`).
5. `endTriageWhereOff` sorts what a stop left in the Triage of a Library that has it off, before
   `StatsService.reconcileAll` counts. `FaceScanService.startAll` then looks for missed faces in the background. The
   daily job repeats both.
6. The scans of the Watch folders, then of the External folders, so that `ImportService.startup` takes no scan's Import
   for an interrupted one.
7. Once each External folder scan of the start has ended, in the background, the Recoverable assets whose Recovery
   windows have ended are purged in every Library where nothing holds them up
   (`ExternalFolderService.endRecoveryWindows`), as once a day after the sweep of spent folders: not before, as until a
   scan of this server has walked a directory, a file may have come back to it while the server was down (**The end of
   the window**, `docs/external-recovery.md`).

- A startup task runs in each Library through `RepositoryService.forEachRepository`. A stop may cut it off at any point,
  and the next start has to put right what it left.
- A startup task that throws ends the process. Housekeeping that a later run repeats logs its failure instead, as
  `deleteSpentFolders`, `requeuePurgePending`, `pruneOrLog`, `pruneHistory` and `endRecoveryWindows` do. So does a task
  on the actor system's scheduler, which never runs again once it has thrown.

Once the app is served, `App.serve` starts the backup schedule (`BackupService.startSchedule`). Its first check comes a minute
later, so a backup that was missed does not compete with the start (**The schedule**, [backup.md](backup.md)).

## Shutdown

A SIGTERM, a Ctrl-C and a container's stop all run Pekko's coordinated shutdown. `ServerShutdown` gives it three tasks:
new requests are answered with a 503; those under way get 10 seconds; then `Altitude.cleanup` runs, and after it the
HTTP server stops, whatever the cleanup failed with. The first two are registered just before the app is served. A stop
during the startup tasks therefore runs only the last, which also stops the server if it still shows the migration page.
`cleanup` goes from what brings work in to what the work needs:

1. The checks of the Libraries on Object stores, after which no upload is tried again, so that no drain waits for one to
   be Reachable.
2. The backup schedule, and the backup under way, which holds the purge queue. That backup is waited for 5 seconds,
   then its failure is recorded within 2. No other starts from here on.
3. The scans and watches of the External folders and the scans of the Watch folders, which feed the queues.
4. The import and refresh queues and the scans for missed faces side by side, as they share a dispatcher, then the purge
   queue, then the Edit renders and the Previews, side by side for the same reason.
5. The clients of the Object stores and the embedders, which those threads used.
6. The other scheduled tasks, then the SQL explain log (up to 5 seconds to save its last entries), then the database.
   The actor system is Pekko's to terminate, in a later phase.

What a limit cuts off is put right by the next start's tasks, or by its first scan.

- **A new queue, thread or timer is stopped in `cleanup`**, after what feeds it and before what it uses.
- **The time a stop may take is written in several places, which change together.** Each of the three drains gets the
  Pipeline shutdown timeout Setting, and all the rest 30 seconds, the backup's 7 and the SQL explain log's 5 among them: 120
  seconds by default. A Migration gets what the three drains get by default. The places are `MIGRATION_GRACE`, the
  Setting's help, `stop_grace_period` in `compose.yaml`, **Stopping** in `README-DOCKER.md`, **Stopping the jar** in
  `README-NATIVE.md`, and `STOP_GRACE` and `STOP_TIMEOUT` in the smoke scripts. One more drain changes the factor.

**A stop during a Migration** is a coordinated shutdown too, but of the Migration's own actor system. Its one task runs
`MigrationService.stop`, closes the connections and stops the HTTP server, which serves the migration page until then.

- The batch or script under way gets 90 seconds (`ServerShutdown.MIGRATION_GRACE`), and no other begins. The next start
  goes on from there without an Admin. A batch or script that takes longer is cut off as the process ends, and none of
  its work is saved.
- The copy of a SQLite database is cut off and deleted. Nothing has been changed by then, so the next start waits for an
  Admin again.
- While the server waits for an Admin, or after the Migration but before there is an instance, there is nothing to
  finish, so the process ends at once.
- **End that actor system with `ServerShutdown.endWithoutStop`**, never with `terminate`, which would run the stop's task
  and close the port. It fails once a stop has begun, so the start goes no further.

After a change to the stop, run `make smoke-docker` or `make smoke-jar`: the one stops the image in the middle of an
import, the other a platform jar through its launcher.
