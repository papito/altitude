# Packaging: the native jars, the Docker image and the release

## Do

- **Keep local data, config and secrets out of the image**, which takes all of `altitude/`. A new kind of such file gets
  a pattern in `.dockerignore` that starts with `**/`, as any other matches at the repository's root alone.
- **Never `COPY --chown` into `/app`.** Root ownership keeps code run through a media decoder from replacing a jar or a
  library.
- **Set `ORT_DISABLE_TELEMETRY=1` in every new way to start the server** (**Scene embedding**, `docs/sequences.md`).
- **Add no new place that a start writes to** (**Where a start writes**). Compose's root filesystem is read-only, and
  both smoke tests look for stray files.
- **Take a dependency with native libraries through every step of its section below.** Some omissions pass the build.
- **Keep the launcher one Java 8 class with no dependency, not even on the application**, whose constants it repeats: an
  older Java must load it to say what to install.
- **Never read `ALTITUDE_PLATFORM` in a task that `compile` or `distLib` depends on, nor `ALTITUDE_VERSION` in one that
  `compile` depends on.** Each switch would recompile everything, and a two-architecture image would compile twice.
- **Copy a new build input into each Docker stage that reads it**, as stages copy by name. None has `launcher/`, so
  `distLib` and `distNative` must not need it.
- **Write every packaged jar with `writeJar`, its entries in a fixed order.** The same inputs must give the same bytes,
  so that a rebuilt image reuses its layers.
- **Run the smoke test of what you changed** (**The smoke test**). No test suite starts the packaged jar or the image.

## Packaging

- `ALTITUDE_PLATFORM` picks the platform of `platformJar` and `distNative`. Compile, run and test always use the build
  machine's natives. `ALTITUDE_VERSION` is the version in a jar's name and manifest.
- The native jar unpacks its libraries once for each build. The image (`make docker`, from `distLib` and `distNative`)
  holds them flat in `/app/native`, where `jvm-options` points each loader, so a start unpacks nothing.
- **sqlite-vector** is vendored in `altitude/resources/sqlite-vector/`, byte for byte from
  [release 1.2.0](https://github.com/sqliteai/sqlite-vector/releases/tag/1.2.0) (for Linux, the `linux` archives, not
  `linux-musl`). `altitude/resources/licenses/sqlite-vector.LICENSE` ships with it. Never go back to 1.1.0 or older,
  which are under a modified Elastic License 2.0.

**A fact held in several places** changes in all of them:

| Fact | Held in | Check |
|---|---|---|
| The platforms | `nativePlatforms` and `detectPlatform` (`build.mill`), `DIST_PLATFORMS` (`Makefile`), the `Dockerfile`'s `TARGETARCH` cases, the matrix of `jars.yml`, the count of jars in `release.yml`, `Launcher.startProblem`, `TransactionManager.vectorExtensionPath`, the table of `README-NATIVE.md` | the release's run, for the count alone |
| Java 21 | `scalacOptions` and `javacOptions`, `Launcher.JAVA_FLOOR`, the `Dockerfile`'s base images, `jars.yml`, `checks.yml`, the READMEs | `LauncherTests`, for the launcher alone |
| Where a library is in the jar | `NativePlatform` and the `…Natives` pairs (`build.mill`), `NativeLibraries.Library` | `make smoke-jar` |
| `Altitude-Platform`, `Altitude-Build` | `platformJar`, `NativeLibraries`, `smoke-jar.sh`; the launcher reads the first | `LauncherTests`, `make smoke-jar` |
| `/app/native` | `imageNativeDir` (`build.mill`), the `Dockerfile`'s `COPY` and `LD_LIBRARY_PATH` | `make smoke-docker` |
| The Linux packages that OpenCV and FFmpeg need | the `Dockerfile`, `jars.yml`, `SystemLibraries`, `README-NATIVE.md` | a start on a system that lacks one |
| The form of a version | `publishVersion` (`build.mill`), the first job of `release.yml` | the release's run |
| The time a stop may take | the places that **Shutdown** (`docs/runtime.md`) lists | nothing |
| The PostgreSQL and pgvector versions | the three Compose files, `jars.yml` (macOS and Windows) | nothing |

## A dependency with native libraries

A new bytedeco preset needs an entry in `bytedecoPresets`, and steps 5 and 6. Any other dependency needs all of these:

1. In `build.mill`, a pair in `nativesInJars` (the jar's name and the folder of its natives), the platform's folder or
   file in each `NativePlatform`, and a line in `dependencyNatives`. Without the pair, `distLib` fails.
2. Its folder in `isPlatformNative`, or `platformJar` fails. That also makes it part of `Altitude-Build`, the hash that
   names the folder it is unpacked into.
3. Its loader's system property twice: in the `jvm-options` that `distNative` writes, and as a case of
   `NativeLibraries.Library`. **The build notices neither omission**: the loader then unpacks a copy of its own at each
   start.
4. Its name in the list that `smoke-jar.sh` looks for in the unpacked folder.
5. The system packages that it needs and the slim Linux image lacks, in every place of the table above.
6. `make dist-jars`, since each platform's jar checks its own entries, then both smoke tests.

Library filenames must be unique per platform: the image and the user cache each use one flat directory.

A library vendored under `altitude/resources/`, as sqlite-vector is, needs steps 2 to 6 too. In place of step 1,
`distNative` and `platformNatives` copy it by name, `distLib` leaves it out of `altitude.jar`, and the `Dockerfile`'s
`native` stage has a `COPY` of it.

## A packaged server

- The launcher starts a second JVM unless `ORT_DISABLE_TELEMETRY=1`. Set it to debug or profile a single JVM.
- Load no native library before `NativeLibraries.prepare()` (**Startup**, `docs/runtime.md`).
- Never have `NativeLibraries` rewrite a library that is in place: another running instance may have it loaded.
- Set `altitude.tmpdir.own=true`, as the image does, only for a temp folder reserved for the server, never a shared one
  such as `/tmp`: each start empties it.
- The image sets `ALTITUDE_HOST`, `ALTITUDE_DATA_DIR` and `ALTITUDE_MODELS_DIR`, so no config file can change those.
- Keep `server.port` at 8080 under Compose: the health check and the port mapping assume it.
- For a new setting that a person may set under Docker, follow **Adding a config key** (`docs/runtime.md`).

**Where a start writes:**

| | The native jar | The image |
|---|---|---|
| Data directory | `data/` beside the jar | `/data` |
| Models directory | `models/` in the per-user cache | `/models` |
| Native libraries | `natives/` in the per-user cache, and javacpp's `~/.javacpp/cache` | nowhere |
| Temp files | the system's temp folder, where a stop leaves nothing of Altitude's | `/tmp/altitude` |

## The workflows

- **No workflow runs the Docker build and smoke test, or the Controller and Object store suites**: run them on your
  machine. No workflow starts on a push to `trunk`, or to a branch without a pull request.
- A version tag runs `release.yml`, which calls `jars.yml` and drafts a release to publish by hand. Change a step of the
  release's build or tests in `jars.yml` alone.
- `jars.yml` repeats the commands of `make test-unit`, `test-sqlite`, `test-psql`, `test-js` and `smoke-jar`, as
  Windows has no `make`: change both together. Only the workflow adds `-l skipci`.
- `jars.yml` parses the model pins out of the text of `ModelFiles.scala`: a change to that file's layout can break it.

## The smoke test

| After a change to | Run |
|---|---|
| `platformJar`, the launcher, `NativeLibraries`, the start, `--restore` | `./mill altitude.platformJar`, then `make smoke-jar` |
| The `Dockerfile`, `distLib`, `distNative`, `TempFolder`, the shutdown, `--restore`, ONNX Runtime's version | `make docker`, then `make smoke-docker` |

- The smoke tests build nothing. After `make dist-jars`, `platformJar`'s output holds the Windows jar alone, so rebuild
  your platform's jar or pass `JAR=out/dist-jars/…`.
- Neither covers a Server restore on PostgreSQL or from a JSON copy, or a stop in the middle of a backup.
- **Search `scripts/smoke-*.sh` before you change a log line, htmx markup or the folder tree's JSON.** The scripts match
  them as text.
- Check that a server log message is absent with `forbid_own_line`, which fails once the sources lose its text.
