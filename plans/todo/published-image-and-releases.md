# Published image and releases

## Summary

19 tasks in six groups, each of which can be reviewed and merged on its own.

| Group | What it does |
|---|---|
| 1. Licensing | Adds Apache 2.0, upgrades sqlite-vector to 1.2.0, ships the missing license files, and puts the face model notice on the Setup screen |
| 2. Move | Moves the repository to `renegade-otter` and updates the links |
| 3. Version | Shows the running version in the start log and on the Defaults page |
| 4. Release workflow | Builds and tests the image on x86 and ARM; publishing the draft makes it public |
| 5. Install | Lets people install from two downloaded files, and adds update instructions |
| 6. First releases | `alpha.1`, then an upgrade to `alpha.2`, then `0.1.0` |

**Worth knowing**

- **Building from source:** there is no separate file for it. Run `make docker`, then start Compose with
  `ALTITUDE_IMAGE=altitude:local`.
- **Settings file:** `.env.example` becomes `example.env`, because release files should not start with a period.

**What only the owner can do**

- Transfer the repository to `renegade-otter`.
- Make the image public after the first release run. GitHub creates it private, and going public cannot be undone.
- Test each install and the upgrade by hand. Nothing automated will catch a published version that fails to upgrade.

**What could hold it up**

- The first pre-release waits for the Migration feature. Groups 1 to 5 can start now, except for removing the "Start
  anew" instructions.
- Whether publishing a draft pre-release starts the final workflow has not been tried, so the plan includes a manual
  trigger as a fallback.

Start with group 1: it needs nothing else, and the license has to be in place before anything is published.

## In plain words

Today, installing Altitude with Docker means downloading its source code and building it yourself. This plan has GitHub do
the building, so people download a finished copy instead.

```
Today:   get the source ─▶ build it ─▶ start it
After:   get two small files ─▶ start it
```

Making a release:

```
you name a version ─▶ GitHub builds and tests everything ─▶ you read the draft ─▶ you press Publish ─▶ anyone can get it
                                    │
                                    └─ something fails: there is no draft, and nobody sees anything
```

| Version | Who it is for | Do you keep your photos when you update? |
|---|---|---|
| `0.1.0-alpha.1`, `alpha.2`… | People who like to try things early | Yes |
| `0.1.0` | Everyone | Yes. It comes out once updating has been tried for real |

Before the first release:

- Altitude gets a license that lets anyone use and share it. One borrowed part is swapped for a newer version with a
  simpler license.
- The project moves to the `renegade-otter` account, since its address is hard to change later.
- The Setup screen says that the part that recognizes faces is not licensed for commercial use.
- The database upgrade feature, which is a separate plan, has to be finished.

## Goals

- Someone installs Altitude under Docker without cloning the repository or building anything.
- A release is public at one moment, when its draft is published by hand, and the image people get is the one that was
  tested.
- Updating is one changed version line, and it keeps the data.
- What is published may legally be used and passed on, and what restricts its use is said where people see it.
- A running server can tell which version it is.

**Depends on** the Migration feature, planned and built separately. It has to be on `trunk` before the first pre-release
(group 6). Groups 1 to 5 do not wait for it.

**Out of scope:** Docker Hub, an install script, an update check in the app, signing the native libraries, a changelog
file, automated tests of installing or upgrading a published image, scheduled backups.

## Where things stand

- `release.yml` runs on a version tag. It builds, tests and smoke-tests the four native jars through `jars.yml`, attests
  them, and drafts a GitHub Release. It has never run for a release.
- The `Dockerfile` builds for `linux/amd64` and `linux/arm64`, and `scripts/smoke-docker.sh` tests the result. No workflow
  does either. `compose.yaml` builds from source and tags the image `altitude:local`.
- No workflow runs the PostgreSQL and Controller suites.
- The version is in the native jar's name and manifest alone. `altitude.jar`, which the image runs, has none.
- The repository is public and has no LICENSE file. `build.mill` declares MIT.
- The vendored sqlite-vector is 0.9.92, under a modified Elastic License 2.0 that allows free redistribution only in a
  project under an OSI-approved license. It is Apache 2.0 from 1.1.2 on, and 1.2.0 fixes three memory-safety bugs.
- The image has none of the license texts in bytedeco's jars (FFmpeg, OpenCV, OpenBLAS), since `distNative` extracts
  libraries only. The native jars keep them.

## Decisions

| Area | Decision |
|---|---|
| First versions | Pre-releases: `0.1.0-alpha.1`, `0.1.0-alpha.2` and so on. Never "preview" in names or text: a Preview is an asset's small still image. |
| Data | Every published version, pre-releases included, upgrades an older published version's database by a Migration. |
| Bar for `0.1.0` | Two pre-releases are published, each installs cleanly on x86 and ARM, and an upgrade from the first to the second keeps everything. Its notes list the known limitations, the open risks of losing photos first. |
| License | Apache 2.0. |
| Address | `ghcr.io/renegade-otter/altitude`. The repository moves to the `renegade-otter` organization before any image is pushed. |
| Tags | The exact version, never moved. `latest` follows normal releases alone, and does not exist until `0.1.0`. |
| Install | `compose.yaml` and `example.env` from the release's page. |
| Going public | The tag builds and tests the image and stores it under its digest alone. Publishing the draft gives that digest its version. |
| Release gate | Everything `jars.yml` checks, the image's smoke test on both architectures, and the PostgreSQL and Controller suites. |
| Face model | ArcFace stays. Its non-commercial license is disclosed in the install guides, in the release notes and on the Setup screen. |
| Version | Shown in the start log and on the Defaults page. |

How a release goes:

```
git tag v0.1.0-alpha.1 ──▶ release.yml
                             ├─ jars.yml: four jars, built and tested
                             ├─ PostgreSQL and Controller suites
                             └─ image, on an x86 and an ARM runner:
                                build ─▶ store by digest ─▶ smoke-test that digest
                                             │ all passed
                                             ▼
                             draft release: jars, SHA256SUMS, compose.yaml, example.env, image-digests
                                             │ you read it and press Publish
                                             ▼
                           publish-image.yml: the version tag (and latest, for a normal release) on those digests
```

## Tasks

### Group 1: Licensing

1. **Add `LICENSE` (Apache 2.0) and `NOTICE` at the root, and declare `Apache-2.0` in `build.mill`'s `pomSettings`.**
   Without a license nobody may reuse or pass on what is published. `NOTICE` names Altitude's copyright, and lists the
   vendored sqlite-vector and the bundled FFmpeg (LGPL), OpenCV and OpenBLAS with their licenses.
2. **Upgrade the vendored sqlite-vector to 1.2.0 on all four platforms, with its license text beside it.** This ends the
   Elastic License's restriction and brings the memory-safety fixes. The unit and SQLite suites, `make smoke-jar` and
   `make smoke-docker` have to pass. Check the macOS and glibc floors of the new builds against the table in
   `README-NATIVE.md`.
3. **Put the license files in what is shipped.** `LICENSE` and `NOTICE` go into `altitude.jar`, which both the native jars
   and the image hold, so the Dockerfile's `lib` stage copies the two files in. `distNative` also extracts bytedeco's
   license folders, into a folder beside `native/` that the image copies. `native/` itself stays libraries only, as the
   smoke test checks that every file there is an ELF file.
4. **Disclose the face model's license.** One short notice on the Setup screen: recognizing people uses a model licensed
   for non-commercial research only, with a link to its terms. The same goes in `README-DOCKER.md` and
   `README-NATIVE.md`, ahead of the install steps. The words of the notice go in `docs/ui/user-facing-messages.md`. Check
   it in a browser.

### Group 2: The move to `renegade-otter`

5. **By hand: transfer `papito/altitude` to `renegade-otter`** (repository Settings > Transfer ownership). Check
   afterwards that Actions is enabled and that the organization allows public packages. GitHub redirects the old
   repository's links, and `git remote set-url origin` updates each clone.
6. **Change the repository's address where it is written:** `build.mill`, `GeocoderService.USER_AGENT`, `README.md`,
   `README-DOCKER.md` and `README-NATIVE.md`, its `gh attestation verify --repo` included. An attestation is checked
   against the repository that made it, so the old name would fail there.

### Group 3: The running version

7. **Write `Implementation-Version` into `altitude.jar`'s manifest in `distLib`, and pass `ALTITUDE_VERSION` to the
   Dockerfile's `lib` stage as a build argument.** The image then carries a version as the native jars do. `distLib` may
   read the variable, as `compile` does not depend on it.
8. **Read the version from the manifest in one place, and show it.** Add it to the first line of `App.logStart` and to the
   Defaults page. A run from the sources has no manifest and says it is a development build. Before rewording the log
   line, search `scripts/smoke-*.sh` for its text.

### Group 4: The release workflow

9. **Run the PostgreSQL and Controller suites in `release.yml`,** as a job on Linux with the database of
   `compose.test.yaml`. PostgreSQL is an install option, so no release ships without its suite.
10. **Build and smoke-test the image in `release.yml`,** in one job each on `ubuntu-24.04` and `ubuntu-24.04-arm`, so
    nothing runs under emulation. Each job pushes its image to `ghcr.io/renegade-otter/altitude` by digest with no tag,
    pulls that digest, runs `scripts/smoke-docker.sh` on it through `IMAGE`, and attests it. The image has the
    `org.opencontainers.image` labels for source, version and license; the source label links the package to the
    repository. The model files come from the same cache as `jars.yml`'s.
11. **Extend the draft release.** It also waits for the jobs of tasks 9 and 10. It attaches `compose.yaml`, `example.env`
    with the version filled in, and `image-digests`, the two digests. The notes start with a fixed text: how to install
    and update, that a pre-release is one, and the face model's license.
12. **Add `publish-image.yml`, on `release: published`.** It reads `image-digests`, joins the two digests into one image
    under the version tag with `docker buildx imagetools create`, attests it, and moves `latest` only if the version has
    no suffix. It refuses a version tag that exists with other digests, so a published version never changes. It builds
    nothing.

### Group 5: Installing from a release

13. **Have `compose.yaml` pull the published image.** `build: .` goes, and `image` becomes
    `${ALTITUDE_IMAGE:-ghcr.io/renegade-otter/altitude:${ALTITUDE_VERSION:?…}}`, whose message says to set the version in
    `.env`. A local build runs with `make docker`, then `ALTITUDE_IMAGE=altitude:local docker compose up -d`. Compose
    checks a required variable before it merges files, so a second compose file for local builds would still ask for a
    version.
14. **Rename `.env.example` to `example.env`, with `ALTITUDE_VERSION` as its first line.** One name then serves the
    repository and the release, whose files should not start with a period. Update `.gitignore`, `docs/packaging.md` and
    `docs/runtime.md`, which name it.
15. **Rewrite the install and update parts of `README-DOCKER.md`, and shorten `README-NATIVE.md`'s to match.**
    - Install: download the two files, name the second `.env`, `docker compose up -d`.
    - Update: back up, change `ALTITUDE_VERSION`, `docker compose up -d`, and an Admin runs the Migration.
    - Building from source moves to its own section at the end.
    - The "Start anew" instructions go, once the Migration feature is on `trunk`.
16. **Bring the guides up to date.** `docs/packaging.md`: the workflows, the tags, where an image's version comes from.
    `README.md`: **Releases** and **Packaging**. `docs/READINESS.md`: close the items on the local-only image, the
    LICENSE file and the version in the UI and the log, and narrow the one on releases to what is left.

### Group 6: The first releases, by hand

17. **Publish `v0.1.0-alpha.1`,** once groups 1 to 5 and the Migration feature are on `trunk`. Tag a commit without
    `[skip ci]`. After the tag's run, make the new package public in its settings: GitHub creates it private, and this
    cannot be undone. Read the draft, publish it, then follow `README-DOCKER.md` on an x86 and an ARM machine that have
    never had Altitude.
18. **Publish `v0.1.0-alpha.2` and upgrade both machines to it.** Before the upgrade, one runs on SQLite and the other on
    PostgreSQL, each with photos, a named person, an album, a Location and an edited photo. After it, check that all of
    them are there and that an original opens.
19. **Publish `v0.1.0`,** once task 18 has passed. Its notes list the known limitations from the "Before real data" list of
    `docs/READINESS.md` that are still open, and say to keep a backup of the photos elsewhere.

Optional, at any time: ask InsightFace (`recognition-oss-pack@insightface.ai`) for permission to use the model in
Altitude, as Immich has. It would probably not cover commercial use by the people who run Altitude.

## Tests

1. **A packaged build reports the version in its manifest, and a run from the sources reports a development build.** Unit,
   one table-driven test over a small jar made with a version and classes with none (task 8).
2. **The Defaults page shows the running version to an Admin.** Controller, in `SettingsControllerTests` (task 8).

No other test is added. The existing suites and both smoke scripts cover the sqlite-vector upgrade and the image.
Installing and upgrading a published image is checked by hand, in tasks 17 and 18.

## To check while building

- That publishing a draft pre-release starts `publish-image.yml`. GitHub's documentation and reports suggest that
  `published` covers pre-releases, but it was not tried here. Give the workflow a manual trigger that takes a tag, for a
  run that fails or does not start.
- That the organization's settings allow a public package, before the first tag.
