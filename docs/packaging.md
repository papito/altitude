# Packaging: the native jars, the Docker image and the release

How the native jars and the Docker image are built, tested and released. Installation is in
[README-NATIVE.md](../README-NATIVE.md) and [README-DOCKER.md](../README-DOCKER.md).

## Do

- **Keep local data, config and secrets out of the image.** The `Dockerfile` copies all of `altitude/`, and the build
  packages `resources/` and `static/` into `altitude.jar`. A new kind of local file gets a pattern in
  `.dockerignore` that starts with `**/`, since any other matches at the repository's root alone.
- **Never `COPY --chown` into `/app`.** Root ownership keeps code run through a media decoder from replacing a jar or a
  library there.
- **Set `ORT_DISABLE_TELEMETRY=1` in the environment of every new way to start the server.** ONNX Runtime reads it as
  its library loads, and a running JVM cannot set it. `forkEnv`, the `Dockerfile` and the launcher do so today.
- **Keep startup writes within the documented locations** (**Where a start writes**). Under Compose the image's root
  filesystem is read-only, and the jar's smoke test looks for stray files beside the jar and in the home, cache and
  temp folders.
- **Take a dependency with native libraries through every step of its section below.** Some omissions pass the build.
- **Keep the launcher to one Java 8 class with no dependency, not even on the application**, whose constants it repeats:
  an older Java must be able to load it to say what to install.
- **Never read `ALTITUDE_PLATFORM` or `ALTITUDE_VERSION` in a task that `compile` depends on**, or each switch
  recompiles everything. `distLib` never reads the platform either, so an image for two architectures compiles once.
- **Copy an input from outside `altitude/` into each Docker build stage that uses it.** The stages have no `launcher/`,
  which `platformJar` and the tests alone use.
- **Write every packaged jar with `writeJar`**, in a fixed order, so that the same inputs give the same bytes and a
  rebuilt image reuses its layers.
- **Add each user-configurable Docker setting to `environment.conf`, `compose.yaml`, `.env.example`, and
  `README-DOCKER.md`.** Follow **Adding a config key** (`docs/runtime.md`).
- **Change a step of the release's build or tests in `jars.yml` alone.** `release.yml` calls it.
- **Run the smoke test of what you changed** (**The smoke test**). No suite starts a packaged jar or the image.

## Packaging

- **The native jar**: `./mill altitude.platformJar`, or `make dist-jars` for all four. Each library is in the one jar
  where its loader looks on the classpath, and is unpacked once for each build.
- **The Docker image**: `make docker`, from `distLib` and `distNative`. The libraries are in one flat folder,
  `/app/native`, to which the properties in `jvm-options` point each loader, so a start unpacks nothing.

`ALTITUDE_PLATFORM` picks the platform of `platformJar` and `distNative`, so one machine builds all of them. Compile, run
and test always take the build machine's natives. `ALTITUDE_VERSION` is the version in a jar's name and manifest.

**sqlite-vector** is vendored, not a dependency. `altitude/resources/sqlite-vector/` holds four builds of
[release 1.2.0](https://github.com/sqliteai/sqlite-vector/releases/tag/1.2.0), each byte-identical to the library in
its `vector-<os>-<arch>-1.2.0.tar.gz` (for Linux, the `linux` archives, not `linux-musl`). It is under Apache 2.0, so
`altitude/resources/licenses/sqlite-vector.LICENSE` ships with it. Never go back to 1.1.0 or older: those are under a
modified Elastic License 2.0.

**A fact held in several places** changes in all of them:

| Fact | Held in | Check |
|---|---|---|
| The platforms | `nativePlatforms` and `detectPlatform` (`build.mill`), `DIST_PLATFORMS` (`Makefile`), the matrix of `jars.yml`, the count of jars in `release.yml`, `Launcher.startProblem`, `TransactionManager.vectorExtensionPath`, the table of `README-NATIVE.md` | the release's run, for the count alone |
| Java 21 | `scalacOptions` and `javacOptions`, `Launcher.JAVA_FLOOR`, the `Dockerfile`'s base images, `jars.yml`, the READMEs | `LauncherTests`, for the launcher alone |
| Where a library is in the jar | `NativePlatform` and the `…Natives` pairs (`build.mill`), `NativeLibraries.Library` | `make smoke-jar` |
| `Altitude-Platform`, `Altitude-Build` | `platformJar`, `NativeLibraries`, `smoke-jar.sh`; the launcher reads the first | `LauncherTests`, `make smoke-jar` |
| `/app/native` | `imageNativeDir` (`build.mill`), the `Dockerfile`'s `COPY` and `LD_LIBRARY_PATH` | `make smoke-docker` |
| The Linux packages that OpenCV and FFmpeg need | the `Dockerfile`, `jars.yml`, `SystemLibraries`, `README-NATIVE.md` | a start on a system that lacks one |
| The form of a version | `publishVersion` (`build.mill`), the first job of `release.yml` | the release's run |
| The time a stop may take | the places that **Shutdown** (`docs/runtime.md`) lists, `compose.yaml` and both smoke tests among them | nothing |
| The PostgreSQL image | the three Compose files | nothing |

## A dependency with native libraries

A new bytedeco preset needs an entry in `bytedecoPresets`, and steps 5 and 6. Any other dependency needs all of these:

1. In `build.mill`, a pair in `nativesInJars` (the jar's name and the folder of its natives), the platform's folder or
   file in each `NativePlatform`, and a line in `dependencyNatives`. Without the first, `distLib` fails, naming the
   library.
2. Its folder in `isPlatformNative`, or `platformJar` fails. That also makes it part of `Altitude-Build`, the hash that
   names the folder it is unpacked into.
3. Its loader's system property twice: in the `jvm-options` that `distNative` writes, and as a case of
   `NativeLibraries.Library`. **The build does not notice when either is missing**: the loader then unpacks a copy of its
   own at each start, into the temp or the home folder.
4. Its name in the list that `smoke-jar.sh` looks for in the unpacked folder.
5. The system packages that it needs and the slim Linux image lacks, in every place of the table above.
6. `make dist-jars`, since each platform's jar checks its own entries, then both smoke tests.

Library filenames must be unique per platform, because the image and the user cache each use one flat directory.

A library vendored under `altitude/resources/`, as sqlite-vector is, needs steps 2 to 6 too. In place of step 1,
`distNative` and `platformNatives` copy it by name, `distLib` leaves it out of `altitude.jar`, and the `Dockerfile`'s
`native` stage has a `COPY` of it.

## The native jars

`java -jar` runs the launcher, which starts a second JVM when the telemetry variable is unset. Set the variable to debug
or profile a single JVM.

`NativeLibraries.prepare()` unpacks the libraries and points each loader at them, so load a native library only after
it. It keeps a loader property that is set already, as Docker's are, and never writes a library in place again, since
another running instance may have it loaded. A jar whose manifest names no build and platform unpacks nothing, and on
SQLite it starts only with `altitude.native.dir` set. bytedeco's libraries are not part of this: javacpp unpacks them
into a cache of its own.

**Where a start writes:**

| | The native jar | The image |
|---|---|---|
| Data directory | `data/` beside the jar | `/data` |
| Models directory | `models/` in the per-user cache | `/models` |
| Native libraries | `natives/` in the per-user cache, and javacpp's `~/.javacpp/cache` | nowhere |
| Temp files | the system's temp folder, where a stop leaves nothing of Altitude's | `/tmp/altitude`, emptied by each start |

`altitude.tmpdir.own=true`, which the image sets, has `TempFolder` empty the JVM's temp folder at each start. Set it only
for a directory reserved for the server, never for a shared one such as `/tmp`.

## The Docker image

- The image sets `ALTITUDE_HOST`, `ALTITUDE_DATA_DIR` and `ALTITUDE_MODELS_DIR`, and a variable wins over the config
  file, so a mounted `/app/application.conf` cannot change those three.
- Keep `server.port` at 8080 in Compose, so that the health check and the port mapping work.
- `compose.yaml` runs the image, in the project `altitude-app`. `compose.dev.yaml` and `compose.test.yaml` hold what
  `make db` starts, in the project `altitude`. Keep the names apart, or one takes the other's containers for its own.

## The workflows

On each push to a pull request into `trunk`, `jars.yml` builds, tests and smoke-tests each platform's jar on its own
system, and `checks.yml` runs `make check`, the linters and the scalafmt check. Both also run by hand. Pushing a version
tag triggers `release.yml`, which calls `jars.yml` and drafts a GitHub release to publish by hand.

- **Run the Docker build and smoke test, and the Object store suite, on your machine.** No workflow runs them, and none
  starts on a push to `trunk` or to a branch without a pull request.
- `jars.yml` repeats the commands of `make test-unit`, `test-sqlite`, `test-controllers` (on `linux-x86_64` alone),
  `test-psql` (on `linux-arm64` alone, as the macOS and Windows runners cannot start the PostgreSQL container),
  `test-js` and `smoke-jar`, since Windows has no `make`. Change both together. The workflow alone skips the tests
  tagged `SkipCi`.
- `jars.yml` reads the pins of the model files out of the text of `ModelFiles.scala`, so a change to that file's layout
  can break the workflow.

## The smoke test

| After a change to | Run |
|---|---|
| `platformJar`, the launcher, `NativeLibraries`, the start, `--restore` | `./mill altitude.platformJar`, then `make smoke-jar` |
| The `Dockerfile`, `distLib`, `distNative`, `TempFolder`, the shutdown, `--restore` | `make docker`, then `make smoke-docker` |
| ONNX Runtime's version | `make docker`, then `make smoke-docker`, the only check for a JVM crash in a stop mid-import (`OnnxEnvironment.retain`) |
| A dependency with native libraries | `make dist-jars`, then both rows above |

Smoke tests use existing artifacts (`altitude:local`, or the jar in `platformJar`'s output folder). After
`make dist-jars` that folder holds the Windows jar, the last one built: rebuild your platform's jar, or pass its path in
`JAR`. The header of each script lists what it needs and checks.

- Neither covers a Server restore on PostgreSQL or from a JSON copy, or a stop in the middle of a backup.
- **Search `scripts/smoke-*.sh` before you reword or change what they match**: log lines of the start, the stop, an
  import, an External folder's watch or a Server restore, the markup of the import history, results, People list, Watch
  folder cards and Backup page, and the field order in the folder tree's JSON.
- Use `forbid_own_line` to check that a server log message is absent. It looks for the text in the sources first, so a
  reworded message cannot pass silently.
