# Altitude DAM #

A self-hosted or desktop-based digital asset manager (DAM) that is meant to be simple, resilient, and fast.

There are plenty of media managers in existence at this point, but they often require considerable technical
skills to just get up and running. Altitude is meant to be easy-to-use and easy-to-deploy.

Altitude is designed to be hands-off and require little maintenance.

The **only** thing needed is Docker on the target system, and Altitude will take care
of the rest: see [README-DOCKER.md](README-DOCKER.md). Without Docker, it runs as one jar on Java 21: see
[README-NATIVE.md](README-NATIVE.md).


### Running under Postgres
Altitude will use Sqlite by default. If you would like to use Postgres, it is best to choose it before running the app for
the first time in setup mode: under Docker with the `postgres` profile ([PostgreSQL](README-DOCKER.md#postgresql)), in
development with `db.engine=postgres` in `application-dev.conf` ([Developer settings](#developer-settings)). You can still
[move from one to the other](README-DOCKER.md#move-between-sqlite-and-postgresql) later, with a Backup.

### Technology Stack

* Scala 3 & Cask
* Postgres OR Sqlite
* HTMX
* OpenCV
* Pekko (formerly Akka) 

## Install

* [README-DOCKER.md](README-DOCKER.md): Installing and configuring Altitude under Docker. 
* [README-NATIVE.md](README-NATIVE.md): Running Altitude natively without Docker, as one jar, closer to the metal. 

## Development setup

You will need:

* Java 21 or later (a JDK: the build compiles for Java 21)
* Docker (for the Postgres/S3 containers, and to build the image)

> [!NOTE]
> Mill needs no install. 

> [!WARNING]
> The build does not run on an Intel Mac, for which ONNX Runtime ships no native libraries; Altitude runs
> there in Docker.

### Environment

`ALTITUDE_ENV` names the environment: `dev`, `test` or `prod`. The Makefile sets it (`dev` for `make run` and
`make watch`, `test` for the test targets), so a start by hand needs it too: unset, the environment is `prod`. A
value that names no environment will force an abort. The `altitude.env` system property, when set, wins over the
variable.

### Models

The model files are in neither this git nor the build. The first start downloads them into the Models
directory, and a file in place there is never downloaded again. Each file is pinned in code by its URL, its size and its
SHA-256 (`ModelFile` in `altitude/src/altitude/core/util/ModelFiles.scala`).

The files of the pinned set are in `<Models directory>/v1/`. The Models directory is `models.dir`:

* empty, the default: the per-user cache, `$XDG_CACHE_HOME/altitude/models`, else `~/.cache/altitude/models`, which
  the dev server, the tests and every worktree share
* or set in `application.conf` (`application-dev.conf` in development), or by the `ALTITUDE_MODELS_DIR` environment
  variable, which wins over a `models.dir` in the file. `~/` is your home folder; any other relative path is under the
  application's folder. A user with no home folder (some containers) must set one of the two.

The Docker image sets `ALTITUDE_MODELS_DIR=/models`, and `compose.yaml` mounts a volume there, so the files outlive
the container.

| File | What it is |
|---|---|
| `dinov2_vitb14.onnx` | DINOv2 ViT-B/14, a Scene model |
| `siglip2_b16_256_image.onnx` | The SigLIP 2 ViT-B/16 image tower at 256 pixels, a Scene model |
| `siglip2_b16_256_text.onnx` | The same checkpoint's text tower, which embeds a description |
| `siglip2_token_embeddings.f16` | The text tower's token-embedding table |
| `siglip2_tokenizer.tsv` | The text tower's tokenizer |
| `face_detection_yunet_2023mar.onnx` | YuNet, the face detector |
| `face_landmarks_mediapipe.onnx` | MediaPipe's Face Mesh V2, which reads how open a face's eyes are |
| `w600k_r50.onnx` | ArcFace (InsightFace `w600k_r50`), the face embedding net |

The models live on [renegade-otter/altitude-models](https://github.com/renegade-otter/altitude-models), at
`https://github.com/renegade-otter/altitude-models/releases/download/v1/<file>`.

ArcFace is under InsightFace's non-commercial research license, so it is not re-hosted: it comes from a pinned revision
of [maze/faceX](https://huggingface.co/maze/faceX/resolve/e010b5098c3685fd00b22dd2aec6f37320e3d850/w600k_r50.onnx).

### Developer settings

`application-dev.conf.example` has all supported overrides to:

* Enable Postgres as the data store.
* Move the server off port 8080.
* Define dev user and disable login gate after each hot reload cycle.
* Give the dev server an Object store, with its keys from `ALTITUDE_` variables of the shell that runs `make watch`
  ([Object stores](README-DOCKER.md#object-stores)). `make clear-db` leaves what is in the bucket alone.

To enable, copy or rename the file as `application-dev.conf`

### Worktrees

Run `sh scripts/worktree.sh` inside the worktree to generate its dev server config.

* `sqlite`: the database and the Library files are in the worktree's own `data/` folder.
* `server.port`: a fixed port from 20000 to 29999, derived from the worktree's path. If it is taken, change it in `application-dev.conf`.
* Dev account that does not need login

Git runs `scripts/git-hooks/post-checkout` to set up new worktrees.

* Runs `scripts/worktree.sh` if the worktree has no `application-dev.conf`.
* Copies `node_modules` from the main checkout if needed and available, using APFS cloning when possible.

Enable the hook for new worktrees by running this command once from the main checkout.

```sh
git config core.hooksPath "$PWD/scripts/git-hooks"
```

The path is absolute, so git runs the main checkout's hook even for a branch that does not have it.

### Build & Run

```sh
# Bring up the Postgres databases (dev and test) and the tests' Object store
make db
# Run the tests (README-TESTING.md has the rest)
make test
# With hot reload
make watch
```

Run `npm install` to install dev-time dependencies (these are just formatters and linters)
in order to have the `make lint` command work.

[See the Makefile](https://github.com/renegade-otter/altitude/blob/trunk/Makefile) for all the available commands.


### Logging

The logback files are in `altitude/resources/`. A dev run (`make run`, `make watch`) logs by `logback-dev.xml`. A
packaged start, the Docker image's included, logs by `logback.xml`, which takes two environment variables:
`ALTITUDE_LOG_FORMAT` (`text` or `json`, one object a line) and `ALTITUDE_LOG_LEVEL` (`TRACE`, `DEBUG`, `INFO`,
`WARN`, `ERROR` or `OFF`; `INFO` unless set). The tests log by `altitude/test/resources/logback-test.xml`.

### Style and formatting

Linting configurations are in:

* `.scalafmt.conf`
* `.scalafix.conf`
* `.prettierrc.json`
* `eslint.config.js`
* `stylelint.config.js`
* `.prettierignore`

Git runs `scripts/git-hooks/pre-commit` before each commit, once `core.hooksPath` is set ([Worktrees](#worktrees)). It
runs `make check`, then ESLint and Stylelint if JavaScript or CSS files are staged: on their failure, run `make lint` and
stage the result. If Scala files are staged, it formats all Scala files with scalafmt and stages the ones you are
committing. It stops if one of those also has unstaged edits. It does not run scalafix. The "Checks" GitHub Actions
workflow runs the same checks on each push to a pull request into `trunk`, and changes no files.
 
### Testing

[README-TESTING.md](README-TESTING.md): how the tests are organized, how to run all of them or one, and what to know
before writing one.

### Packaging

The Docker image:

    make docker

It builds the image for this machine's architecture and loads it as `altitude:local`.

### Native cross-platform builds

The native jars, one per platform:

    make dist-jars

A push to a pull request into `trunk` starts the "Native jars" GitHub Actions workflow (`.github/workflows/jars.yml`).
On each of the four platforms' own systems it builds the jar, runs the JS tests and smoke-tests the jar.
It also runs the unit and SQLite tests on Linux and Windows, and the PostgreSQL tests on Linux x86-64.
A release, or a run that you start by hand, runs every one of these tests on all four platforms.
The jars are not kept: the jars are only published with a release ([Releases](#releases)).

To skip the workflow for one push, put `[skip ci]` in the message of the last commit pushed:

    git commit -m "Fix a typo [skip ci]"

This skips the build, the tests and the smoke test.

> [!NOTE]
> A push to `trunk`, a merge included, does not start the workflow.

To run it on any branch, use Actions > Native jars > Run workflow, or:

    gh workflow run jars.yml --ref <branch>

### Releases

Pushing a version tag starts the "Release" workflow (`.github/workflows/release.yml`):

    git tag v0.2.0
    git push origin v0.2.0

It builds, tests and smoke-tests the four jars as a push to a pull request does, with the tag's version in their names
(`altitude-0.2.0-<platform>.jar`), and drafts a GitHub Release of the tag. 

    gh release edit v0.2.0 --draft=false

A tag with a suffix, as `v0.2.0-rc.1`, drafts a pre-release. No commit changes a version for a release: the build takes
it from the tag (`ALTITUDE_VERSION`), and is `0.1.0-SNAPSHOT` everywhere else.

> [!NOTE]
> A tag on a commit whose message has `[skip ci]` starts no workflow. Tag a commit without it.

## Contacting the author
If you have any questions about this project, please use [this form](https://renegadeotter.com/contact.html) to drop a line.
