# Runtime: config, Settings, start and stop

## Do

- **Make what an Admin may tune a Setting, not a config key.** A config key is for what the process needs before its
  database is open, or what the machine alone decides.
- **Read a Setting when it is needed, never in a constructor**, and all those of one operation from one snapshot. A kept
  value goes stale with no error (**Reading a Setting**).
- **Add a Setting by all its steps** (**Adding a Setting**): the start fails on a Setting with no row.
- **Refuse a bad config value by throwing, before anything is opened**, naming the variable and the key. Never log it
  and go on.
- **Read the process environment nowhere new.** A key takes its variable through `environment.conf`, so a test can pass
  its own variables to `Altitude.loadConfig`.
- **Give a variable in `compose.yaml` a default or no value.** An empty one is an empty value, not the key's default.
  Only the PostgreSQL password is passed empty, for the start to refuse it.
- **Stop or close a new queue, thread, timer or client in `Altitude.cleanup`**, after what feeds it and before what it
  uses (**Shutdown**).
- **Pass the instance to code that runs during the start or the stop.** `App.altitude` there waits for the start itself.
- **Read a dev-only key through `Environment.devSwitch` or `devSetting`**, and gate everything else that is dev-only by
  `Environment.isDev`.
- **Before you reword a log line of the start, the stop or a queue, search `scripts/smoke-*.sh` for it.** The smoke
  tests find lines by their text, and no Scala test tells you.

## Config & Environments

`Altitude.loadConfig` layers a run's config, and `Altitude.testConfig` a test's.

- **A `test` run reads no config file and no `environment.conf`.** A value that must differ in tests goes into
  `testConfig`.
- **A new `Makefile` target that runs the server or the tests through Mill sets `ALTITUDE_ENV`.** Without it the run is
  prod: it ignores `application-dev.conf` and keeps its data under `out/`.
- **`make clear-db` reads `application-dev.conf` and no config variable.** It clears the everyday dev data, not that of
  a server you started with `ALTITUDE_DATA_DIR` or an `ALTITUDE_DB_` variable.
- **A config key and a Setting never share a path**, such as `a.b` and `a.b.max`. HOCON holds a value or an object at a
  path, so a value left in a config file for the Setting hides the key. `import.parallelism.max` has this trap: read it
  through `ImportParallelism` alone.

### Import off

`import.enabled=false` makes a server that only shows what it has, in every Library. It is read once, at the start
(`Altitude.isImportEnabled`).

- **A new route that brings assets in, or changes an asset's latest version, goes into `App.importRoutes`**, which leaves it
  out, so it answers 404.
- Nothing is scanned, also after a Restore or an edit, nothing looks for missed faces, and no Scene or face model is
  loaded (the Describe model still opens).
- Every External folder shows as paused. No Recovery window of a live one ends, as nothing walks its directory. Those
  of a deleted one end in the daily job.

### Adding a config key

1. `altitude/resources/reference.conf`: the default, with a comment on its meaning and variable.
2. `Const.Conf`: the constant that code reads it by.
3. Where a bad or empty value would pass for a good one, a check in the `Altitude` companion (beside `serverPortOf`),
   called in `prepareConfig`.
4. A key naming a directory that the server empties or writes into goes into `OwnDirectories.of`, so no Watch folder or
   External folder can be it. For where the image can write, see **Where a start writes**, `docs/packaging.md`.

With an environment variable, also:

1. `altitude/resources/environment.conf`: `key=${?ALTITUDE_…}`, with no default. A key that a test run takes from the
   environment has that line in `reference.conf` too, as `models.dir` does.
2. `StartupConfigTests`: the variable sets its key, and what the check refuses.
3. Where a person may set it under Docker: `compose.yaml`, a commented line in `.env.example`, and `README-DOCKER.md`.

### Development-only keys

The `dev.*` keys are set in `application-dev.conf` (not in git) and listed in `application-dev.conf.example`. They are
read at the start alone, and `make watch` does not watch the file, so restart after a change.

- **Never repeat the values of `dev.user` and `dev.password`** in a doc, log, commit or answer. Together they skip the
  login.
- **A dev-only route goes into `App.devRoutes` and into `DevApp`**, through which the controller tests, which run as
  `test`, reach it.

## Logging

The image and the jars log by `logback.xml`, Mill runs by `logback-dev.xml` (where the two logging variables change
nothing), and tests by `logback-test.xml`.

- **Logging can have no config key**: logback configures itself before any config is read. A new logging variable is a
  `LogSettings.Setting` that `requireValid` checks, with a definer and a `<define>` in `logback.xml`. `compose.yaml`
  passes it with no value.
- **Keep the clients of the Object stores (`org.apache.hc`, `software.amazon.awssdk`) at WARN or above in every
  configuration**, whatever level is asked for. Below it they log request headers, with the access key and the
  signature.

## Model files

`ModelFile` pins each model's name, URL, size and SHA-256, and a start downloads the missing ones (`ModelFiles.ensure`).
Read a model from `app.models.path`, never from the classpath.

- **A new model set is a new release tag of `renegade-otter/altitude-models` (`ModelFile.TAG`) with new pins, never a
  changed release.** A file in place is checked by its size alone, so servers would keep the old one.
- **Hold the lock file (`LockFile.locked`) while you write to the Models directory**, which the dev server, worktrees
  and test bundles share.
- The tag, the number of files and their size are also written in the four READMEs and `reference.conf`.

## Object stores

A Library on an Object store is Not checked, Reachable or Unreachable (`FileStores.stateOf`). One on This server is
always Reachable. Only a check changes the state: it looks for the Library's marker, `<Library ID>/library.json`
(`Reachability`).

- A read, write or delete waits for the first check, up to `CHECK_LIMIT`. It fails at once on an Unreachable Library, or
  when `WAITERS_AT_ONCE` already wait. The `ObjectStoreException`'s reason says whether it needs an Admin.
- A request that fails as `Throttled` or `Other`, or finds no object, starts no check. So a bucket swapped while the
  server runs is noticed only at another failure or a start.
- **Send every request for a Library's files through `ObjectStoreService.call`**, which asks the state first and tells
  it of a failure. Only the check, the creation of a Library and a takeover go past it. Any other request that did so
  could write to a bucket that is not the Library's.
- **A listener of `FileStores.onChange` only queues work**, as `Altitude` does for a Library's purges, Edit renders,
  scans and missed faces once it is Reachable. It runs on the thread of the check and must not use the files.
- **Refuse work that somebody asks for with `FileStores.refuseUnreachable`** before it begins. A Library that is not
  checked yet passes.
- **Before work passes over a file that it cannot read, call `FileStores.requireStillReachable`.** It waits for the
  check that the failed read started, and throws unless the Library is Reachable. Without it an outage looks like one
  faulty file after another.
- **Run a write that somebody waits for through `FileStores.retrying`** (**An Object store that is out**,
  `docs/import.md`).
- **Read Object stores from `app.objectStores`, never from `app.config`**, which has them removed because the actor
  system can log it. The operator names their variables in the config file, so they have no line in `environment.conf`.
- **Never put a refused value of an Object store, or the config library's own parse error, into a message or a log
  line.** Either can hold a secret key.

**Which server uses a Library's files.** The marker also names one server (`SystemService.serverId`), as two servers on
copies of one database would delete each other's files. A restored server gets a new ID (`ServerRestore.adapt`) and
finds the Library Unreachable (`Reason.OtherServer`) until an Admin has it take the files over (`FileStores.takeOver`),
which also renders every Edit again. The original server notices only at its next failed request or start, so it has to
be stopped first. A copy of the volumes keeps the ID, so the marker cannot tell it from the original.

## Settings

A **Setting** is a row of the `setting` table. The registry is the companion in `models/Settings.scala`, and
`SettingsService` checks and writes the values. A Server setting has one value. A Library setting follows the saved
Default unless the Library has an override (`setting_override`), and saving the Default's value removes the override.
The pages are in **Settings screen**, `docs/ui/pages.md`.

- A changed Setting computes nothing already stored again (a Feature switch aside).
- **A Setting is stored as the text that was saved.** Write numbers as plain decimals (`0.00009`, never `9.0E-5`), and
  compare values by `SettingType.same`.
- **A form with Flag checkboxes must say which are unchecked**, as a browser sends nothing for them. System Defaults
  lists the Flags it showed checked in `flagsShown` (`includes/shows_flags`), and only those count as `false` where
  missing, so a page opened while a Flag was off never turns it off again. The New Library dialog sends `flagsShown` too.
  Library pages send each box's value from `settings-page.js`.
- A `CrossRule` is checked against every Library's overrides too. It is reported on its `field`, or on its `other` when
  only `other` changed and the rule has an `otherMessage`. Library Overrides reports it on `other` where `field` is a
  Server setting.

### Features

A **Feature** (`models/Feature.scala`) is a part of the app that a Library can be without. The registry makes its
switch, a Library setting, from the enum.

- **Ask `app.settings.library.has(Feature.X)`** on the server and in templates, and `context.hasFeature` in scripts of
  the main page.
- **Refuse, never widen.** While a Feature is off, its routes (`Feature.paths`) answer 409, as does a search or a Batch
  op that names something of it (`SearchRequestParser.featuresOf`, `BatchOp.feature`). A route of a Feature under
  another path calls `requireFeatures`. A new search parameter of a Feature also goes into `FEATURE_PARAMS`
  (`js/stores/search-params.js`), so the client drops it from an old link.
- **Folders, Albums, Locations and People keep everything while off.** Operations on assets still maintain their
  folders, memberships, Faces and counts.
- **With Folders off, assets still have a folder, but nothing names one or asks for one.** An upload takes no
  destination, a Watch folder keeps the one it has (also through an edit), and External folder scans go on. A page that
  says where files are asks `ImportService.placeOf`.
- Turning Triage off sorts everything in it, for good (**Triage turned off**, `docs/organizing.md`). Turning People on
  looks for missed faces (**The scan for missed faces**, `docs/faces.md`).
- **What a switch sets off is a listener of `SettingsService.onFeatures`.** It runs after the save, on its thread, once
  for each changed Library, and binds that Library itself (`inRepository`).

A new Feature needs an enum case, its seed (**Adding a Setting**, steps 2 to 4), its name in `Const.features`
(`js/constants.js`) and a row of traces in `FeatureControllerTests`.

### Reading a Setting

A Server setting is on `ServerSettings`. A Library setting is on the `LibrarySettings` of the Library bound to the
thread, and reading it with none bound throws (**Thread handoffs**, `docs/concurrency.md`).

| Reader | Takes it from |
|---|---|
| A service or a controller | `SettingsService` (`app.settings`, or a parameter of a service that names what it needs): `server` or `library`, once as the operation begins (one `extractFaces`, one Video, one Curation set) |
| A class that needs one scope only; a timeout or an interval | a function, called each time: `() => LibrarySettings`, `() => ServerSettings` |
| A DAO | its caller, as an argument |
| The reader of a Restart setting | `settings.atStartup.server` (`settings.defaults` holds the saved value, not yet running) |

### Adding a Setting

1. `models/Settings.scala`: the name, a `SettingDef` in `all` (its order is the screen's), and a typed accessor in the
   class of its scope. The scope is Library unless the Setting is the server's policy (such as where the map sends
   requests), needs a restart, or is read where no Library is bound (a transaction as it opens, a queue, a schedule over
   all Libraries). An `Integer` is 32 bits, so a size in bytes ends at 2 GB. The help says what 0 means and whether what
   is already stored changes.
2. Its row in both `all.sql` files, `value` and `default_value` alike, also for a Setting of one `engine`.
3. The same row in a new schema version (`docs/migrations.md`).
4. `TestSettings.seeds`, and the seeds test of `SettingsServiceTests`.

Retiring a Setting, or making it Server, needs no version: a leftover row or override is only a WARN. **A tighter bound
or a new `CrossRule` can make a stored value or override invalid**, and the start then fails.

A new `SettingType` needs its input in `htmx/settings_form.scala.html` and its JSON type in
`SettingsFormController.text`.

## Startup

`App.start` prepares the database, builds the instance and runs the startup tasks, and only then does `App.serve` serve
the app. While the migration page is needed, `MigrationApp` answers (**Route Layout**,
[requests-and-access.md](requests-and-access.md)) until `App.serve` puts the app in its place on the same HTTP server,
so the port never closes.

`--restore <path>` ([backup.md](backup.md)) runs instead of the server. It shares only `App.prepare`
(step 1), with no OpenCV, FFmpeg or model download, so a step that both need goes there.

A new step goes by this order:

1. `App.prepare`: `TempFolder` before any library spools a file, then the check of the logging variables before anything
   is unpacked, then `NativeLibraries` before any library loads.
2. The check of the whole config (`ObjectStore.allOf`, `Altitude.prepareConfig`).
3. OpenCV and all of FFmpeg load before a database is created or migrated. A missing system library would else show only
   after a Migration of hours, or at the first Video.
4. `App.prepareDatabase` migrates, with its own connections and actor system, closed before the instance opens its own.
   What only the instance needs comes after.
5. In `Altitude`: the Settings load once the schema is at this build's version. The model files come before the actor
   system, so a failed download leaves no thread that keeps the process up. The embedders come before the services, so
   a Scene model that does not open fails the start, not an import.
6. The stop's cleanup is registered as soon as there is an instance.

| The database | The start |
|---|---|
| Missing or empty | The instance creates the schema |
| At this build's schema version | Goes on |
| Behind | Serves the migration page until an Admin starts the Migration, and again after each failure |
| Behind, with a Migration that was cut off | Serves the page and resumes at once |
| Behind and not set up yet | Migrates at once without the page, as there is no Admin. A failure fails the start |
| Newer, or partly upgraded by a newer build | Fails, and changes nothing |

The startup tasks run in `App.start`, after `FileStores.start` has begun to check the Libraries on Object stores. Keep
this order:

- `BackupService.startup`, which fails a cut-off backup, before anything can start another.
- `ImportService.startup`, which fails cut-off Imports, before anything is offered to the import queue, the folder scans
  included. `pruneDanglingAssets` then discards their unfinished assets.
- `deleteSpentFolders` after that, as an Import in progress holds its folder (**Spent folders**,
  `docs/library-operations.md`).
- `endTriageWhereOff` before `StatsService.reconcileAll` counts.
- `ExternalFolderService.endRecoveryWindows` only after each first External folder scan has ended (**The end of the
  window**, `docs/external-recovery.md`).

A task over the Libraries uses `RepositoryService.forEachRepository`. A stop may cut a task off anywhere, and the next
start must put that right. A startup task that throws ends the process. What `Altitude.runDailyTasks` repeats logs its
failure instead, as must any task on the actor system's scheduler, which never runs again once it has thrown.

## Shutdown

`ServerShutdown` drains the requests, runs `Altitude.cleanup` and then stops the HTTP server. What a time limit cuts
off, the next start or its first scan must put right.

Order in `cleanup`:

- The checks of the Object stores stop first, so no drain waits for a Library to be Reachable.
- The backup stops before the purge queue drains, as a backup under way holds that queue.
- Then three drains, one after another: (1) import, refresh and face scans side by side, as they share a dispatcher;
  (2) purge; (3) Edit renders and Previews side by side, for the same reason.

**The time a stop may take** is the Pipeline shutdown timeout Setting for each of the three drains, plus 30 seconds for
the rest: 120 seconds by default. `ServerShutdown.STOP_PHASE_TIMEOUT` caps the cleanup at 10 minutes. These change
together, and one more drain changes the factor:

- `ServerShutdown.MIGRATION_GRACE` (the three drains by default) and the Setting's help
- `stop_grace_period` in `compose.yaml`
- **Stopping** in `README-DOCKER.md` and **Stopping the jar** in `README-NATIVE.md`
- `STOP_GRACE` and `STOP_TIMEOUT` in the smoke scripts

**A stop during a Migration** shuts down the Migration's own actor system, and the batch or script under way gets
`MIGRATION_GRACE` ([migrations.md](migrations.md)). **End that actor system with `ServerShutdown.endWithoutStop`**,
never with `terminate`, which would run the stop's task and close the port.

After a change to the stop, run `make smoke-docker` or `make smoke-jar`.
