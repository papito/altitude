# Packaging: the native jars, the Docker image and the release

Only what `build.mill`, the `Dockerfile`, the Compose files, the workflows and the scripts do not show.

## Do

- **Never `COPY --chown` into `/app`.** Root ownership keeps code run through a media decoder from replacing a jar or a
  library.
- **Never read `ALTITUDE_PLATFORM` in a task that `compile` or `distLib` depends on, nor `ALTITUDE_VERSION` in one that
  `compile` depends on.** Each switch would recompile everything, and a two-architecture image would compile twice.
- **Keep `distLib` and `distNative` independent of `launcher/`**, which no Docker stage copies.
- **Give the launcher no dependency, not even on the application**: a Java 8 must load it to say what to install.
- **Never have `NativeLibraries` rewrite a library that is in place**: another running instance may have it loaded.
- **Where a start writes.** The image can write to `/data`, `/models` and `/tmp` alone, as Compose makes the rest
  read-only. A new place needs a volume there, and both smoke tests to allow it.
- **Set `altitude.tmpdir.own=true` only for a temp folder reserved for the server**, never a shared one such as `/tmp`:
  each start empties it.

## Facts that a search does not find

- **The platforms** are also in `TransactionManager.vectorExtensionPath` and `NativeLibraries.Library.Jna`, under other
  names, and in `release.yml` as a count of jars.
- **The PostgreSQL and pgvector versions** of the Compose files are also in `jars.yml`, in other forms, for macOS and
  Windows. Nothing checks that they agree.
- **sqlite-vector** in `altitude/resources/sqlite-vector/` is byte for byte from
  [release 1.2.0](https://github.com/sqliteai/sqlite-vector/releases/tag/1.2.0) (for Linux, the `linux` archives, not
  `linux-musl`). Never go back to 1.1.0 or older, which are under a modified Elastic License 2.0.

## A dependency with native libraries

The build reports most omissions, but **not these:**

- **No line in `dependencyNatives`** for a pair in `nativesInJars`: the library is stripped and never put back.
- **No loader property** in the `jvm-options` of `distNative` (the image) or in `NativeLibraries.Library` (the jar): the
  loader unpacks its own copy at each start.
- **A library vendored under `altitude/resources/`** that `distLib` does not leave out of `altitude.jar` by name.
- **A missing system package.** It goes into the `Dockerfile`, `jars.yml`, `SystemLibraries` and `README-NATIVE.md`.
- **A library that `smoke-jar.sh` does not look for** in the unpacked folder: add its name to the list.

Then run `make dist-jars`, as each platform's jar checks only its own entries, and both smoke tests.

## The smoke test

No test suite starts the packaged jar or the image, and **no workflow runs the Docker build, its smoke test, or the
Controller and Object store suites**. Run them on your machine. The smoke tests build nothing, so build first:

| After a change to | Run |
|---|---|
| `platformJar`, the launcher, `NativeLibraries`, the start, `--restore` | `./mill altitude.platformJar`, then `make smoke-jar` |
| The `Dockerfile`, `distLib`, `distNative`, `TempFolder`, the shutdown, `--restore`, ONNX Runtime's version | `make docker`, then `make smoke-docker` |

- Neither covers a Server restore on PostgreSQL or from a JSON copy, or a stop in the middle of a backup.
- **Search `scripts/smoke-*.sh` before you change a log line, htmx markup or the folder tree's JSON.** The scripts match
  them as text.
- `jars.yml` repeats the `Makefile`'s test commands, as Windows has no `make`: change both together.
