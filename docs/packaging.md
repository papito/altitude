# Packaging: the native jars, the Docker image and the release

How to build, test, and release Altitude's native JARs and Docker image. Read this guide before changing the packaging
tasks in `build.mill`, the launcher, `NativeLibraries`, `TempFolder`, the `Dockerfile`, a Compose file, a workflow or a
smoke test, and before adding a dependency with native libraries. See the installation instructions in
[README-NATIVE.md](../README-NATIVE.md) and [README-DOCKER.md](../README-DOCKER.md).

## Do

- **Keep local data, config and secrets out of the image.** The `Dockerfile` copies all of `altitude/`, and the build
  packages `resources/` and `static/` into `altitude.jar`. A new kind of local file gets a pattern in
  `.dockerignore` that starts with `**/`, since any other matches at the repository's root alone.
- **Never `COPY --chown` into `/app`.** Root ownership protects the JARs and libraries in `/app` from replacement by
  code running through a media decoder.
- **Set `ORT_DISABLE_TELEMETRY=1` in the environment of every new way to start the server.** ONNX Runtime reads it as
  its library loads, and a running JVM cannot set it. `forkEnv`, the `Dockerfile` and the launcher do so today
  (**Scene embedding**, `docs/sequences.md`).
- **Keep startup writes within the documented locations** (**Where a start writes**). Under Compose the image's root
  filesystem is read-only, and the jar's smoke test looks for stray files beside the jar and in the home, cache and
  temp folders.
- **Take a dependency with native libraries through every step of its section below.** Some omissions pass the build.
- **Keep the launcher to one Java 8 class with no external dependencies.** An older Java must be able to load it to
  say what to install, so it repeats the application's constants and reaches `App` by reflection.
- **Never read `ALTITUDE_PLATFORM` or `ALTITUDE_VERSION` in a task that `compile` depends on**, or each switch
  recompiles everything. `distLib` never reads the platform either, so an image for two architectures compiles once.
- **Copy inputs outside `altitude/` into each Docker build stage that uses them.** The stages have no
  `launcher/`, which `platformJar` and the tests alone use.
- **Write every packaged jar with `writeJar`**, in a fixed order. The same inputs then give the same bytes, and a
  rebuilt image reuses its layers.
- **Add each user-configurable Docker setting to `environment.conf`, `compose.yaml`, `.env.example`, and
  `README-DOCKER.md`.** Follow **Adding a config key** (`docs/runtime.md`).
- **Change a step of the release's build or tests in `jars.yml` alone.** `release.yml` calls it.
- **Run the smoke test of what you changed** (**The smoke test**). No suite starts a packaged jar or the image.

## Packaging

| | Native jar | Docker image |
|---|---|---|
| Made by | `./mill altitude.platformJar`, or `make dist-jars` for all four | `make docker`, or `docker compose up` |
| From | `distLib`, one platform's bytedeco jars and `platformNatives`, merged by `platformJarRules` | `distLib` and `distNative`, in two build stages (`./mill altitude.dist` makes both outside Docker) |
| Library location | inside the one jar, each where its loader looks on the classpath | in one flat folder, `/app/native` |
| Startup extraction | once for each build | none |
| Loader settings | the properties that `NativeLibraries` sets | the properties in `jvm-options` |

`ALTITUDE_PLATFORM` picks the platform of `platformJar` and `distNative`, so one machine builds all of them. Compile, run
and test always take the build machine's natives.

**The client of the Object stores** is the AWS SDK for Java: `s3` with `apache5-client`, both at `awsSdkVersion`. With
what they bring it is 11 MB of jars, with no native library, under Apache 2.0 but for `reactive-streams` (MIT-0). Leave
`netty-nio-client` out, as it serves the asynchronous client alone.

**sqlite-vector** is vendored, not a dependency. `altitude/resources/sqlite-vector/` holds four builds of
[release 1.2.0](https://github.com/sqliteai/sqlite-vector/releases/tag/1.2.0), each byte-identical to the library in
its `vector-<os>-<arch>-1.2.0.tar.gz` (for Linux, the `linux` archives, not `linux-musl`). The release is under Apache
2.0, which requires a copy of the license to ship with the library: the build puts
`altitude/resources/licenses/sqlite-vector.LICENSE` in `altitude.jar`. Versions up to 1.1.0 are under a modified Elastic
License 2.0.

Update each value everywhere it appears.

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
5. Add any required system packages missing from the slim Linux image to the locations listed above.
6. `make dist-jars`, since each platform's jar checks its own entries, then both smoke tests.

Library filenames must be unique per platform because the image and user cache each use a flat directory.

A library vendored under `altitude/resources/`, as sqlite-vector is, needs steps 2 to 6 too. In place of step 1,
`distNative` and `platformNatives` copy it by name, `distLib` leaves it out of `altitude.jar`, and the `Dockerfile`'s
`native` stage has a `COPY` of it.

## The native jars

`java -jar` runs the launcher, which checks Java and the platform. If the telemetry variable is unset, it starts a
second JVM with the same options and forwards shutdown. Set the variable to debug or profile a single JVM.

In the server, `NativeLibraries.prepare()` unpacks the libraries and points each loader at them. It runs before the
server opens a database connection (**Startup**, `docs/runtime.md`). Load new native libraries after
`NativeLibraries.prepare()`. Docker uses preset loader properties, which `prepare()` preserves. A library in place is
never written again, since another running instance may have it loaded. A jar whose manifest names no build and
platform unpacks nothing, and on SQLite it starts only with `altitude.native.dir` set. bytedeco's libraries are not
part of this: javacpp unpacks them into a cache of its own.

**Where a start writes:**

| | The native jar | The image |
|---|---|---|
| Data directory | `data/` beside the jar | `/data` |
| Models directory | `models/` in the per-user cache | `/models` |
| Native libraries | `natives/` in the per-user cache, and javacpp's `~/.javacpp/cache` | nowhere |
| Temp files | the system's temp folder, where a stop leaves nothing of Altitude's | `/tmp/altitude`, emptied by each start |

The image sets `altitude.tmpdir.own=true` so `TempFolder` can empty `/tmp/altitude`. Use this setting only for a
directory reserved for the server. Keep it off for shared directories, including `/tmp`, where the JVM keeps its own
files.

## The Docker image

The Dockerfile comments explain the build.

- The image sets `ALTITUDE_HOST`, `ALTITUDE_DATA_DIR` and `ALTITUDE_MODELS_DIR`, and a variable wins over the config
  file, so a mounted `/app/application.conf` cannot change those three.
- Keep `server.port` at 8080 in Compose so the health check and port mapping work.

### Compose files

`compose.yaml` runs the image, in a project of its own, `altitude-app`. `compose.dev.yaml` and `compose.test.yaml` hold
what `make db` starts, the dev and test databases and the tests' Garage, in the project `altitude`. Compose drops all
capabilities, blocks privilege escalation, and defaults to UID 1000. Set `user:` in an override file to change the user.

## The workflows

`jars.yml` runs on every push to a pull request into `trunk`, and manually on any branch. It builds, tests, and
smoke-tests each platform's JAR on its own system, then discards it. Pushing a version tag triggers `release.yml`, which
calls `jars.yml` with the tagged version and drafts a GitHub release for manual publication.

- Run the Docker build and smoke test locally, along with the PostgreSQL, Controller and Object store suites. No
  workflow runs them, and none starts on a push to `trunk` or to a branch without a pull request.
- `jars.yml` repeats the commands of `make test-unit`, `test-sqlite`, `test-js` and `smoke-jar`, since Windows has no
  `make`. Keep the workflow steps in sync with the Make targets. The workflow alone skips the tests tagged `SkipCi`.
- The workflow builds its model cache key from the pins in `ModelFiles.scala`. Changes to the file layout can break
  pin extraction.

## The smoke test

| After a change to | Run |
|---|---|
| `platformJar`, the launcher, `NativeLibraries`, the start, `--restore` | `./mill altitude.platformJar`, then `make smoke-jar` |
| The `Dockerfile`, `distLib`, `distNative`, `TempFolder`, the shutdown, `--restore` | `make docker`, then `make smoke-docker` |
| ONNX Runtime's version | `make docker`, then `make smoke-docker`. The Docker smoke test is the only check for JVM crashes during shutdown mid-import (`OnnxEnvironment.retain`). |
| A dependency with native libraries | `make dist-jars`, then both rows above |

Smoke tests use existing artifacts (`altitude:local` or the jar in `platformJar`'s output folder). After `make dist-jars`,
the output folder holds the Windows jar, the last one built. Rebuild your platform's JAR or pass its path in `JAR`.
The header of each script lists what it needs and checks, and `smoke-common.sh` holds what they share.

- Both make a Backup, restore it into an empty server with `--restore`, and compare the photos, Previews and people of the
  restored server with the original's. The Docker one restores both formats. Neither covers a Server restore on
  PostgreSQL or from a JSON copy, or a stop in the middle of a backup.
- Smoke tests depend on exact output. They match log text, the markup of the import history, results, People list, Watch
  folder cards and Backup page, and the field order in the folder tree's JSON. Search `scripts/smoke-*.sh` before
  rewording logs for startup, shutdown, imports, External folder watches or a Server restore, or changing that markup or
  field order.
- Use `forbid_own_line` to check that a server log message is absent. It checks the source text first so renamed
  messages can't silently pass.
