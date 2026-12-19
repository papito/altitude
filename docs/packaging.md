# Packaging: the native jars, the Docker image and the release

How Altitude is built into the two things a person installs, a jar per platform and a Docker image, and how both are
tested and released. Read it before changing `build.mill`'s packaging tasks, the launcher, `NativeLibraries`,
`TempFolder`, the `Dockerfile`, a Compose file, a workflow or a smoke test, and before adding a dependency that holds
native libraries. What the person who installs it reads is in [README-NATIVE.md](../README-NATIVE.md) and
[README-DOCKER.md](../README-DOCKER.md).

## Do

- **Keep local data, config and secrets out of the image.** The `Dockerfile` copies `altitude/` whole, and what lies
  under its `resources/` or `static/` ends up in `altitude.jar`. A new kind of local file gets a pattern in
  `.dockerignore` that starts with `**/`, since any other matches at the repository's root alone.
- **Never `COPY --chown` into `/app`.** Its files are root's, so code run through a media decoder cannot replace a jar
  or a library for the next start to run.
- **Set `ORT_DISABLE_TELEMETRY=1` in the environment of every new way to start the server.** ONNX Runtime reads it as
  its library loads, and a running JVM cannot set it. `forkEnv`, the `Dockerfile` and the launcher do so today
  (**Scene embedding**, `docs/sequences.md`).
- **Write a file only where a start may** (**Where a start writes**). Under Compose the image's root filesystem is
  read-only, and the jar's smoke test looks for strays beside the jar and in the home, cache and temp folders.
- **Take a dependency with native libraries through every step of its section below.** The build notices only some of
  those you miss.
- **Keep the launcher one class, compiled for Java 8 and linked to nothing.** An older Java must be able to load it to
  say what to install, so it repeats the application's constants and reaches `App` by reflection.
- **Never read `ALTITUDE_PLATFORM` or `ALTITUDE_VERSION` in a task that `compile` depends on**, or each switch
  recompiles everything. `distLib` never reads the platform either, so an image for two architectures compiles once.
- **Give a build input outside `altitude/` a `COPY`** in the `Dockerfile` stage whose task reads it. The stages have no
  `launcher/`, which `platformJar` and the tests alone use.
- **Write every packaged jar with `writeJar`**, in a fixed order. The same inputs then give the same bytes, and a
  rebuilt image reuses its layers.
- **Give a config key that a person may change under Docker its line in all four**: `environment.conf`, `compose.yaml`,
  `.env.example` and `README-DOCKER.md`. How each is written: **Adding a config key** (`docs/runtime.md`).
- **Change a step of the release's build or tests in `jars.yml` alone.** `release.yml` calls it.
- **Run the smoke test of what you changed** (**The smoke test**). No suite starts a packaged jar or the image.

## Packaging

| | Native jar | Docker image |
|---|---|---|
| Made by | `./mill altitude.platformJar`, or `make dist-jars` for all four | `make docker`, or `docker compose up` |
| From | `distLib`, one platform's bytedeco jars and `platformNatives`, merged by `platformJarRules` | `distLib` and `distNative`, in two build stages (`./mill altitude.dist` makes both outside Docker) |
| Holds its natives | inside the one jar, each where its loader looks on the classpath | in one flat folder, `/app/native` |
| A start | unpacks them once for each build | unpacks nothing |
| Loads them by | the properties that `NativeLibraries` sets | the properties in `jvm-options` |

`ALTITUDE_PLATFORM` picks the platform of `platformJar` and `distNative`, so one machine builds all of them. Compile, run
and test always take the build machine's natives.

**Facts held in several files.** Change each in all its places:

| Fact | Held in | A difference shows in |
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
5. Where it links a system library that a slim Linux lacks, the packages in each place of the table above.
6. `make dist-jars`, since each platform's jar checks its own entries, then both smoke tests.

All libraries of a platform share one flat folder, in the image and in the user cache, so two files of one name fail the
build or the start.

A library vendored under `altitude/resources/`, as sqlite-vector is, needs steps 2 to 6 too. In place of step 1,
`distNative` and `platformNatives` copy it by name, `distLib` leaves it out of `altitude.jar`, and the `Dockerfile`'s
`native` stage has a `COPY` of it.

## The native jars

`java -jar` runs the launcher, which checks the Java and the platform and starts the same JVM a second time when the
telemetry variable is missing. So a jar is two processes unless the variable is set: set it to attach a debugger or a
profiler. The second JVM gets the same options, and a stop of the first is passed on to it.

In the server, `NativeLibraries.prepare()` unpacks the libraries and points each loader at them. It runs before anything
loads a native library or opens a database connection (**Startup**, `docs/runtime.md`), and a new load stays after it. It
leaves a property that is set already as it is, which is how the image unpacks nothing. A library in place is never
written again, since another running instance may have it loaded. A jar whose manifest names no build and platform
unpacks nothing, and on SQLite it starts only with `altitude.native.dir` set. bytedeco's libraries are not part of this:
javacpp unpacks them into a cache of its own.

**Where a start writes:**

| | The native jar | The image |
|---|---|---|
| Data directory | `data/` beside the jar | `/data` |
| Models directory | `models/` in the per-user cache | `/models` |
| Native libraries | `natives/` in the per-user cache, and javacpp's `~/.javacpp/cache` | nowhere |
| Temp files | the system's temp folder, where a stop leaves nothing of Altitude's | `/tmp/altitude`, emptied by each start |

`TempFolder` empties a folder only where `altitude.tmpdir.own=true` says that it is the server's alone, as the image
does. Never pass that for a shared folder, nor for `/tmp` itself, where the JVM keeps files of its own.

## The Docker image

The comments of the `Dockerfile` give the reason of each step. What they do not show:

- The image sets `ALTITUDE_HOST`, `ALTITUDE_DATA_DIR` and `ALTITUDE_MODELS_DIR`, and a variable wins over the config
  file, so a mounted `/app/application.conf` cannot change those three.
- A `server.port` in that file does take effect, and breaks the container: the health check and the published port both
  stay on 8080.

### Compose files

`compose.yaml` runs the image, in a project of its own, `altitude-app`. `compose.dev.yaml` and `compose.test.yaml` hold
the dev and test databases of `make db`, in the project `altitude`. Under `compose.yaml` the server has no capability
and gains no privileges, as UID 1000 or the `user:` of an override file, so a feature that needs more does not work
there.

## The workflows

`jars.yml` builds, tests and smoke-tests each platform's jar on its own system, on a push to `trunk` and by hand on any
branch, and keeps no jar. A pushed version tag starts `release.yml`, which runs the same with the tag's version and drafts
a GitHub Release, published by hand.

- **What no workflow runs**: the image's build and its smoke test, and the PostgreSQL and Controller suites. Pull requests
  start none at all. Run these yourself.
- `jars.yml` repeats the commands of `make test-unit`, `test-sqlite`, `test-js` and `smoke-jar`, since Windows has no
  `make`. A changed target changes there too.
- It keys its cache of the model files by the pins that it reads from the text of `ModelFiles.scala`. It fails when it
  does not find them there, as after a change of that file's layout.

## The smoke test

| After a change to | Run |
|---|---|
| `platformJar`, the launcher, `NativeLibraries`, the start | `./mill altitude.platformJar`, then `make smoke-jar` |
| The `Dockerfile`, `distLib`, `distNative`, `TempFolder`, the shutdown | `make docker`, then `make smoke-docker` |
| ONNX Runtime's version | `make docker`, then `make smoke-docker`: its stop in the middle of an import is the one check that a stop does not crash the JVM (`OnnxEnvironment.retain`) |
| A dependency with native libraries | `make dist-jars`, then both rows above |

Neither target builds what it tests: it takes `altitude:local`, or the jar in `platformJar`'s folder, as it is. After
`make dist-jars` that folder holds the Windows jar, the last one built, so build this machine's again or name one in
`JAR`. The header of each script lists what it needs and checks, and `smoke-common.sh` holds what they share.

- **They read the server's log by its text**, the import history, the results and the People list by their markup, and
  the folder tree's JSON by the order of its fields. Search `scripts/smoke-*.sh` before you reword a log line of the
  start, the stop, an import or an External folder's watch, or change that markup or order.
- Check that a line of the server's own is absent with `forbid_own_line`, which first finds the text in the sources. With
  `forbid_line` the check would pass for good once the line is reworded.
