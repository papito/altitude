# Runtime: config, Settings, start and stop

What a person who installs Altitude may set is in [README-DOCKER.md](../README-DOCKER.md) and
[README-NATIVE.md](../README-NATIVE.md).

## Do

- **Make what an Admin may tune a Setting, never a config key.** A config key is for what the process needs before its
  database is open, or what the machine alone decides.
- **Read a Setting when it is needed, never in a constructor**, and all those of one operation from one snapshot. A
  value that is kept goes stale with no error (**Reading a Setting**).
- **Seed a new Setting in both `all.sql` files and in a new schema version**, even one of a single engine: the start
  fails on a Setting with no row (**Adding a Setting**).
- **Refuse a bad value by throwing, before anything is opened**, with a message that names the variable and the key.
  Never log a bad value and go on.
- **Read the process environment nowhere new.** A key takes its variable through `environment.conf`, so a test can pass
  its own variables to `Altitude.loadConfig`.
- **Never let `compose.yaml` pass a variable empty**: that is an empty value, not the default. The PostgreSQL password
  alone is passed so, for the start to refuse it.
- **Put what the server must finish or close into `Altitude.cleanup`, at its place in the order** (**Shutdown**).
- **Hand the instance to whatever runs during the start or the stop.** `App.altitude` waits there for the start itself.
- **Read a development-only key through `Environment.devSwitch` or `devSetting`**, and gate whatever else exists in dev
  alone by `Environment.isDev`.
- **Before you reword a log line of the start, the stop or a queue, search `scripts/smoke-*.sh` for its text.** The
  smoke tests find lines by it, and no Scala test tells you.

## Config & Environments

A new `Makefile` target that starts the server or the tests sets `ALTITUDE_ENV`: without it, `./mill altitude.run` is a
prod start, which ignores `application-dev.conf` and keeps its data under `out/`, beside the compiled classes.

| Environment | Its config, the first that has a key winning | A relative path is under |
|---|---|---|
| dev | the `ALTITUDE_` variables, `application-dev.conf`, `reference.conf` | the working directory |
| prod | the `ALTITUDE_` variables, the file `ALTITUDE_CONFIG` names or else `application.conf` beside the jar, `reference.conf` | the jar's folder |
| test | the values of `Altitude.testConfig`, `CONFIG_FORCE_` variables, `reference.conf` | the working directory |

- A value that must differ in tests goes into `Altitude.testConfig`. The test `reference.conf` cannot override a key,
  since the main one is ahead of it on the classpath.
- **A config key and a Setting never share a path**, such as `a.b` and `a.b.max`. HOCON holds a value or an object at a
  path, so a number left in a config file for the Setting hides the key. `import.parallelism.max` has this trap, so read
  it through `ImportParallelism` alone.
- `make clear-db` reads `application-dev.conf` and no variable. It does not clear a dev server that was started with
  `ALTITUDE_DATA_DIR` or an `ALTITUDE_DB_` variable, nor what a Library has in a bucket.
- **Read an Object store from `app.objectStores`, never from `app.config`**, which no longer has them: the actor system
  gets that config too, and can be set to log it. Their keys have no line in `environment.conf`, as the operator names
  each store and its variables (`${ALTITUDE_…}` in the config file).
- **An Object store's name is its identity**, which Libraries record. None may be called "This server".
- **Never put a refused value of an Object store, or the config library's own parse error, into a message or a log
  line.** Either can hold a secret key.

These variables set no config key:

| Variable | Read by | To know |
|---|---|---|
| `ALTITUDE_ENV`, `ALTITUDE_CONFIG` | `Environment.resolve`, `Altitude.configFile` | Empty counts as unset |
| `ALTITUDE_LOG_FORMAT`, `ALTITUDE_LOG_LEVEL` | `LogSettings` | Empty counts as unset (**Logging**) |
| `ALTITUDE_PLATFORM`, `ALTITUDE_VERSION` | `build.mill` | **Packaging** (`docs/packaging.md`) |
| `ALTITUDE_SOURCE_DIR` | the tests that read the sources | Set by the test module's `forkEnv` |
| `ALTITUDE_PUBLISH_PORT` | `compose.yaml` | The host's port, which the container never sees |
| `ORT_DISABLE_TELEMETRY` | ONNX Runtime's library as it loads | Set by `forkEnv`, the `Dockerfile` and the launcher, as the JVM cannot (**Scene embedding**, `docs/sequences.md`) |

### Import off

`import.enabled=false` is for a server that only shows what it has. It holds for every Library, and is read once, at the
start (`Altitude.isImportEnabled`).

- **Put any new route that brings assets in into `App.importRoutes`**, which leaves them out, so each answers 404.
- The rounds of Watch folders and External folders are stopped before they start, so a Restore or an edit starts no scan
  either, and every External folder shows as paused.
- No Scene model or face model is loaded, so nothing looks for missed faces. The Describe model opens at the first
  description, as ever.
- **No Recovery window of a live External folder ends**, as this server has not walked its directory. Those of a deleted
  External folder end by the clock, in the daily job alone.
- What waits for a scan goes on waiting, such as an Edit whose original could not be read: it is rendered after a restart,
  or once Import is on.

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

The `dev.*` keys are set in `application-dev.conf`, which is not in git, and listed in `application-dev.conf.example`.

- They are read once, at the start, and `make watch` does not watch the file: a change waits for the next restart.
- `dev.user` and `dev.password` skip the login. Never repeat their values in a doc, a log, a commit or an answer.
- The controller tests run as `test`, where `App` has no dev route. They reach one through `DevApp`, in their package.

## Logging

| File | Who logs by it |
|---|---|
| `logback.xml` | Whatever names no other: the image, the platform jars, a dev start outside Mill |
| `logback-dev.xml` | What Mill runs, by `forkArgs` in `build.mill`. The two variables change nothing in it |
| `logback-test.xml` | The tests, by the test module's `forkArgs`. It silences the application |

- Logging can have no config key: logback configures itself at the first logger, before any config is read. `LogSettings`
  is part of that, so nothing in it may log, or touch an object that does.
- A new logging variable is a `LogSettings.Setting` that `requireValid` checks, with a definer and a `<define>` in
  `logback.xml`. `compose.yaml` passes it with no value.
- **A new appender in `logback.xml` also joins the logger `altitude.core.LogSettings.unselected`**, or every start opens
  with logback's whole status.
- **Keep the client of the Object stores (`org.apache.hc`, `software.amazon.awssdk`) at WARN or above in every
  configuration**, whatever the level asked for: below it writes the headers of its requests, with the access key and
  the signature.

What is logged of a request: **Request Lifecycle** (`docs/requests-and-access.md`).

## Model files

`ModelFile` pins the name, URL, size and SHA-256 of each model, and a start downloads the missing ones before anything
can need one (`ModelFiles.ensure`). Read a model from `ModelFiles.path`, never from the classpath.

- **A new set is a new release tag of `renegade-otter/altitude-models` (`ModelFile.TAG`) with new pins, never a changed
  release.** A file in place is checked by its size alone, so a server that has the old one would keep it. ArcFace alone
  is no part of the set, as its licence forbids re-hosting.
- One Models directory serves the dev server, every worktree and every test bundle. Whatever writes there holds its lock
  file (`LockFile.locked`).
- The tag, the number of files or their size is also written in `README.md` (**Models**), the other three READMEs,
  `reference.conf` and the `Dockerfile`.

## Object stores

A Library on an Object store has a state in memory (`FileStores.stateOf`); one on This server is always Reachable. A
check looks for the marker of the Library in the bucket, `<Library ID>/library.json`, and nothing but a check changes the
state (`Reachability`, which also has the times below).

| State | When | A read, a write or a delete |
|---|---|---|
| Not checked | since the start, or since the Library was first asked about | waits for the check, up to `CHECK_LIMIT`. Past `WAITERS_AT_ONCE` it fails at once, or a page of images would hold the request threads of every Library |
| Reachable | the marker was found | goes through |
| Unreachable | a request failed and the check after it too, or the marker is missing, unreadable, another Library's or another server's | fails at once with an `ObjectStoreException`, whose reason tells whether it needs an Admin or may pass by itself |

- **Send every request for a Library's files through `ObjectStoreService.call`**, which asks the state first and tells it
  of a failure. Only the check, the creation of a Library and a takeover go past it. Any other request that did so could
  write to a bucket that is not the Library's.
- An Unreachable Library is checked again and again, so it comes back by itself, also once somebody has put the bucket or
  the keys right. A name that the config does not have stays Unreachable until the next start.
- A request that fails as `Throttled` or `Other` starts no check, as it says nothing about the Object store. Nor does a
  missing object, so **a bucket that is swapped while the server runs is noticed only at the next failure or start.**
- **A listener of `FileStores.onChange` only queues work**, as `Altitude` does with a Library's purges, Edit renders,
  scans and missed faces once it is Reachable. It runs on the thread of the check, and must not use the files itself.
- **Refuse work that somebody asks for with `FileStores.refuseUnreachable`** before it begins, as an upload, an Export
  and Scan now do. A Library that is not checked yet passes.
- **Before work passes over a file that it cannot read, call `FileStores.requireStillReachable`**, as an Export's archive
  does. It waits for the check that the failed read has started, and throws unless the Library is Reachable. Without it
  an outage looks like one faulty file after another.
- **Run a write that somebody waits for through `FileStores.retrying`**, which tries it again for `WRITE_PATIENCE` and
  holds no thread meanwhile (**An Object store that is out**, `docs/import.md`).

**Which server uses a Library's files.** Two servers that run on copies of one database would delete each other's files,
as each purges what its own rows mark, replaces edited images and discards unfinished imports. So the marker names the
one server that uses them (`SystemService.serverId`). A restored server gets an ID of its own (`ServerRestore.adapt`), and
finds the Library Unreachable (`Reason.OtherServer`) until an Admin has it take the files over (`FileStores.takeOver`).
That also has every Edit of the Library rendered again, as the other server may have replaced the images. The original
server finds out only at its next failed request or start, so it has to be stopped first. A copy of the volumes has the
same ID, so it cannot be told apart from the original.

## Settings

A **Setting** is a row of the `setting` table, and the companion of `models/Settings.scala` is the registry. Its scope is
Server, one value for the whole server, or Library: each Library follows the saved value, the Default, unless it has a
Library override, a row of `setting_override`. Saving the Default's value there deletes the row, and so does a null.
The pages are in **Settings screen** (`docs/ui/pages.md`).

- A Live setting is used from the next operation that reads it: an import under way takes a change at its next stage. A
  Restart setting waits for the next start. `import.parallelism` is the only one, as it sizes a dispatcher that the
  actor system is built with. Nothing already stored is computed again: Faces keep their tier, and People and
  Sequences their members.
- A Setting is stored and shown as the text that was saved. So write a number as a plain decimal everywhere, `0.00009`
  and never `9.0E-5`, and compare two values by `SettingType.same`.
- **A form that shows Flags names those it showed checked in the hidden field `flagsShown`** (`includes/shows_flags`), as
  a browser sends nothing for an unchecked box. Only those count as `false` where the body leaves them out, so a page
  opened while a Flag was off never turns it off again.
- **A rule between two Settings** (`CrossRule`) is judged on every Library's values as they would be saved, so a new
  Default is refused too where it would break the rule against a Library's override. It is reported on its `field`, or on
  its `other` where only that one's value changes and the rule has words for it (`otherMessage`). On Library overrides, a
  rule between a Library setting and a Server setting is reported on the Library setting, as the page shows no Server
  setting.

### Features

A **Feature** (`models/Feature.scala`) is a part of the app that a Library can be without. Its switch is a Library setting
that the registry makes from the enum.

- **Ask `app.settings.library.has(Feature.X)`** on the server and in a template, and `context.hasFeature` in a script of
  the main page.
- **Refuse, never widen.** A Feature's own routes (`Feature.paths`) answer 409 in words while it is off, and so does a
  search or a Batch op that names something of it (`SearchRequestParser.featuresOf`, `BatchOp.feature`). A route of a
  Feature under another path calls `requireFeatures`. The client drops from an old link what is off: a new parameter
  goes into `FEATURE_PARAMS` (`js/stores/search-params.js`) too.
- **Folders, Albums, Locations and People keep everything while they are off.** The operations on assets go on keeping
  their folders, memberships, Faces and counts right, so nothing has to be repaired when the Feature is back.
- **With Folders off, assets still have a folder, but nothing names one or asks for one.** An upload takes no
  destination. A Watch folder keeps the one it has, also through an edit. The scans of External folders go on, while
  their routes are refused as the folder tree's are. A page that says where files are asks `ImportService.placeOf`.
- **Turning Triage off sorts everything in Triage, for good** (**Triage turned off**, `docs/organizing.md`). Turning
  People on starts a scan for the faces that were missed (**The scan for missed faces**, `docs/faces.md`).
- **What a change of the switch sets off is a listener of `SettingsService.onFeatures`.** It runs after the commit, on the
  thread of the save, once for each Library whose Features have changed, by its own save or by one on Defaults.

A new Feature is a case of the enum, its seed (**Adding a Setting**, steps 2 to 4), its name in `Const.features`
(`js/constants.js`), and a row of traces in `FeatureControllerTests`, whose tests then cover its routes, searches and
pages.

### Reading a Setting

A Server setting is read from `ServerSettings`, a Library setting from `LibrarySettings`: the values of the Library
bound to the thread. Reading one where no Library is bound throws (**Thread handoffs**, `docs/concurrency.md`).

| Reader | Takes it from |
|---|---|
| A service or a controller | `SettingsService` (`app.settings`, or a parameter of a service that names what it needs): `server` or `library`, once as the operation begins: one `extractFaces`, one Video, one Curation set |
| A class that needs only the values of one scope; a timeout or an interval | a function, called each time: `() => LibrarySettings` (`VideoService`), `() => ServerSettings` (`GeocoderService`) |
| `TransactionManager` | `settings.serverIfLoaded`, as the migration runs transactions before the Settings are loaded |
| A DAO | its caller, as an argument |
| The reader of a Restart setting | `settings.atStartup.server`. `settings.defaults` holds the saved value, which is not running yet |

### Adding a Setting

1. `models/Settings.scala`: the name, a `SettingDef` in `all`, whose order is the screen's, and the typed accessor in
   the class of its scope. A Setting is Library unless no Library is bound where it is read (a transaction as it opens, a
   queue, a schedule of every Library) or it is the server's policy, such as where the map sends its requests. Those, and
   a Restart setting, are `scope = Server`. An `Integer` is 32 bits, so a size in bytes ends at 2 GB. The help says what 0
   means and whether what is already stored changes.
2. Its row in both `all.sql` files, `value` and `default_value` alike. One of a single `engine` has its row on both: the
   other engine neither shows nor saves it.
3. The same row in a script of a new schema version (`docs/migrations.md`), as an existing database without it no longer
   opens. Retiring a Setting, or making it Server, needs no version, as a leftover row or override is only a WARN. **A
   tighter bound, or a new rule between two Library settings, can make a stored value or override invalid**, and the start
   then fails until it is fixed.
4. `TestSettings.seeds`, and the seeds test of `SettingsServiceTests`.

The forms render whatever the registry holds. A new `SettingType` needs its input in `htmx/settings_form.scala.html` and
its JSON type in `SettingsFormController.text`.

## Startup

`App.start` prepares the database, builds the instance and runs the startup tasks, and only then does `App.serve` serve
the app, so no request reaches its routes before they are done. If the start needs the migration page, the HTTP server
listens from step 4 on, and `MigrationApp` answers (**Route Layout**, [requests-and-access.md](requests-and-access.md))
until `App.serve` puts the app in its place, on the same server, so its port never closes.

**With `--restore <path>`** `App.main` runs a Server restore in place of the server (**The command**,
[backup.md](backup.md)). It shares step 1 alone (`App.prepare`), and loads neither OpenCV nor FFmpeg and downloads no
model. A new step that both need goes there.

What decides where a new step goes:

1. `TempFolder` prepares its folder before any library spools a file. The logging variables are checked next, so that a
   bad one fails the start before anything is unpacked, and then `NativeLibraries` unpacks before any library loads.
2. `ObjectStore.allOf` and `Altitude.prepareConfig` check the whole config.
3. OpenCV and all of FFmpeg load. Both steps come before a database is created or migrated: a mistake or a missing
   system library would else show only after the Migration, which can take hours, or at the first Video. A data step can
   use both libraries.
4. `App.prepareDatabase` brings the database to this build's schema version (see the table below), with connections and an
   actor system of its own, which are closed before the instance opens its own. What only the instance needs comes after
   this step.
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
| Behind | Serves the migration page and waits for an Admin to start the Migration, and again after each failure |
| Behind, with a Migration that was cut off | Serves the page and resumes the Migration at once |
| Behind and not set up yet | Migrates at once without the page, as there is no Admin. If the Migration fails, so does the start |
| Newer, or partly upgraded by a newer build | Fails, and changes nothing |

`FileStores.start` then has the Libraries on Object stores checked in the background. A startup task that uses the files
of one waits for its check (**Object stores**). The startup tasks, in the order that `App.start` keeps:

1. `BackupService.startup` marks a backup that a stop cut off as failed, before anything can start another.
2. `ImportService.startup` fails the Imports that a stop cut off, before anything is offered to the import queue, and
   `pruneDanglingAssets` discards their unfinished assets. Both histories are pruned here as well as daily, for a server
   that is restarted more often.
3. `deleteSpentFolders` follows, as an Import in progress holds its folder (**Spent folders**,
   `docs/library-operations.md`).
4. `requeuePurgePending`, `requeuePendingRenders` and `PreviewService.queueMissing` queue in the background, with no
   account, as no request asked for this work. The purges and renders of a Library that is not Reachable are queued once
   it is, as all Libraries share the queues.
5. `endTriageWhereOff` sorts what a stop left in the Triage of a Library that has it off, before
   `StatsService.reconcileAll` counts. `FaceScanService.startAll` then looks for missed faces in the background.
6. The scans of the Watch folders, then of the External folders, so that `ImportService.startup` takes no scan's Import
   for an interrupted one.
7. Once each External folder scan of the start has ended, in the background, `ExternalFolderService.endRecoveryWindows`.
   Not before: until a scan of this server has walked a directory, a file may have come back to it while the server was
   down (**The end of the window**, `docs/external-recovery.md`).

- A startup task runs in each Library through `RepositoryService.forEachRepository`. A stop may cut it off at any point,
  and the next start has to put right what it left.
- A startup task that throws ends the process. Housekeeping that a later run repeats (`Altitude.runDailyTasks`) logs its
  failure instead. So does a task on the actor system's scheduler, which never runs again once it has thrown.

Once the app is served, `App.serve` starts the backup schedule (**The schedule**, [backup.md](backup.md)).

## Shutdown

A SIGTERM, a Ctrl-C and a container's stop all run Pekko's coordinated shutdown, to which `ServerShutdown` adds three
tasks: new requests are answered with a 503; those under way get 10 seconds; then `Altitude.cleanup` runs, and after it
the HTTP server stops, whatever the cleanup failed with. A stop during the startup tasks runs only the last.
`cleanup` goes from what brings work in to what the work needs:

1. The checks of the Libraries on Object stores, after which no upload is tried again, so that no drain waits for one to
   be Reachable.
2. The backup schedule, and the backup under way, which holds the purge queue.
3. The scans and watches of the External folders and the scans of the Watch folders, which feed the queues.
4. The import and refresh queues and the scans for missed faces side by side, as they share a dispatcher, then the purge
   queue, then the Edit renders and the Previews, side by side for the same reason.
5. The clients of the Object stores and the embedders, which those threads used.
6. The other scheduled tasks and the database. The actor system is Pekko's to terminate, in a later phase.

What a limit cuts off is put right by the next start's tasks, or by its first scan.

- **A new queue, thread or timer is stopped in `cleanup`**, after what feeds it and before what it uses.
- **The time a stop may take is written in several places, which change together.** Each of the three drains of step 4 gets
  the Pipeline shutdown timeout Setting, and all the rest 30 seconds, the backup's 7 among them: 120 seconds by default. A
  Migration gets what the three drains get by default. The places are `ServerShutdown.MIGRATION_GRACE`, the Setting's help,
  `stop_grace_period` in `compose.yaml`, **Stopping** in `README-DOCKER.md`, **Stopping the jar** in `README-NATIVE.md`,
  and `STOP_GRACE` and `STOP_TIMEOUT` in the smoke scripts. One more drain changes the factor.

**A stop during a Migration** is a coordinated shutdown of the Migration's own actor system, whose one task runs
`MigrationService.stop`, closes the connections and stops the HTTP server.

- The batch or script under way gets `MIGRATION_GRACE`, and no other begins. The next start goes on from there without an
  Admin. A batch or script that takes longer is cut off as the process ends, and none of its work is saved.
- The copy of a SQLite database is cut off and deleted. Nothing has been changed by then, so the next start waits for an
  Admin again.
- **End that actor system with `ServerShutdown.endWithoutStop`**, never with `terminate`, which would run the stop's task
  and close the port. It fails once a stop has begun, so the start goes no further.

After a change to the stop, run `make smoke-docker` (stops the image in the middle of an import) or `make smoke-jar`
(stops a platform jar through its launcher).
