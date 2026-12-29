# Install natively

Only what differs from [README-DOCKER.md](README-DOCKER.md), which holds for the jar too wherever this page is silent.
The jar's own messages say which Java or jar to take instead, and
[reference.conf](altitude/resources/reference.conf) describes every config key and its environment variable.

| System | Jar | At least |
|---|---|---|
| Linux on 64-bit x86 | `linux-x86_64` | glibc 2.29: Ubuntu 20.04, Debian 11, RHEL or Rocky 9 |
| Linux on 64-bit ARM | `linux-arm64` | glibc 2.29, on a kernel of 4, 16 or 64 KB pages; a Raspberry Pi 4 or 5 needs 8 GB and a 64-bit OS |
| macOS on Apple Silicon | `macosx-arm64` | macOS 15 |
| Windows on 64-bit x86 | `windows-x86_64` | Smart App Control off |
| Intel Mac, Windows on ARM | None: Docker Desktop | |
| 32-bit ARM, RISC-V, ppc64le, musl systems (Alpine) | None, and no Docker image | |

The jars are under [Releases](https://github.com/renegade-otter/altitude/releases), or built from this repository
([Native cross-platform builds](README.md#native-cross-platform-builds)). Each needs a 64-bit Java 21 or later of the
jar's own processor. Put the jar in a folder of its own that its user can write to, then:

```sh
java -jar altitude-<version>-<platform>.jar
```

A release's page does not show that each jar has a build provenance attestation:

```sh
gh attestation verify altitude-<version>-<platform>.jar --repo renegade-otter/altitude
```

- **Linux without a desktop** lacks libraries that OpenCV and FFmpeg link:

  ```sh
  sudo apt install libgtk2.0-0 libasound2 libxcb1 libxcb-shm0          # Debian, Ubuntu
  sudo apt install libgtk2.0-0t64 libasound2t64 libxcb1 libxcb-shm0    # Ubuntu 24.04, Debian 13 and later
  ```

- **Linux: start under a UTF-8 locale** (`LANG=C.UTF-8`). Under the C or POSIX locale, a Watch folder skips all but
  one of the files whose names differ only in non-ASCII characters, and an External folder cannot show such a photo.
- **Windows: Smart App Control** blocks the jar's unsigned native libraries, so the start fails as they load. Turn it
  off in Windows Security > App & browser control > Smart App Control; this needs no reinstall of Windows.
- **Unlike the container, the jar listens on `localhost` alone**, and runs in the machine's own time zone. For a LAN
  or a VPN, set `server.host="0.0.0.0"` with `server.secure_cookies=false`. A reverse proxy on the same machine needs
  neither.

## Where the jar keeps its files

Altitude's folder is the jar's, wherever it is started from. Relative paths in the config are under it.

| Where | What it holds |
|---|---|
| `application.conf`, beside the jar | The config file, if there is one |
| `data/`, beside the jar | The Data directory. **A backup must cover it** |
| `~/.cache/altitude/models/` | The model files |
| `~/.cache/altitude/natives/` | Native libraries, in a folder for each build of a jar. A start that cannot write here fails. A folder not used for 30 days is removed |
| `~/.javacpp/cache/` | OpenCV's, FFmpeg's and OpenBLAS's native libraries |

Where `XDG_CACHE_HOME` names an absolute path, `altitude/` is in it, in place of `~/.cache/altitude/`.

To start anew from a database that cannot be upgraded, move `data/` away, and give PostgreSQL an empty database.

## Back up

**Settings** > **Backup** takes the folder's full path on the machine, such as `/mnt/backup/altitude` or
`D:\Backups`. Keep `application.conf` and the jar with the Backups.

## Restore a Backup

In the jar's folder, before the first start:

```sh
java -jar altitude-<version>-<platform>.jar --restore /mnt/backup/altitude/altitude-20261224T030000Z
```

A Backup made under Docker works here too. In place of the Docker guide's new volumes:

- **To keep what you have,** rename `data` to a name not in use, such as `data-old`. To return, rename it back.
- **PostgreSQL** needs a new, empty database with the pgvector extension, which only a superuser may add, and its
  address in `application.conf`:

  ```sh
  createuser -h localhost -U postgres --pwprompt altitude
  createdb -h localhost -U postgres --owner=altitude altitude
  psql -h localhost -U postgres --dbname=altitude --command="CREATE EXTENSION vector"
  ```

- **To go back to an older version,** keep the old jar beside the new one and start that.

## Upgrade to a newer version

Put the new jar beside the old one and start it. Do not close its terminal during the upgrade.

- **SQLite:** the upgrade's copy is in `data/db`. While it runs, the upgrade also needs the database's size free in
  the system's temp folder. To go back, copy the copy over `data/db/altitude.db` and delete `altitude.db-wal` and `altitude.db-shm`, then start the old jar.
- **PostgreSQL:** copy the database with a `pg_dump` no older than the server. To go back, run `dropdb`, `createdb`
  and `pg_restore` as the superuser, as no one else may install `vector`:

  ```sh
  pg_dump -h localhost -U altitude --format=custom --file=altitude.dump altitude
  pg_restore -h localhost -U postgres --exit-on-error --dbname=altitude altitude.dump
  ```

## Object stores

The keys go in the environment of the user who starts the jar. On macOS the jar ignores `HTTP_PROXY`: pass
`-Dhttp.proxyHost=<host> -Dhttp.proxyPort=<port>` to `java`, before `-jar`.

## External folders

A drive may come and go while the jar runs: the next scan finds it again. This was tried with disk images on a Mac,
not yet with a USB drive. External folders were not tried on Windows at all.

## ONNX Runtime's telemetry

ONNX Runtime sends usage data to Microsoft unless `ORT_DISABLE_TELEMETRY=1` is in the environment as its library
loads. So the jar starts Java once more with the variable set: a running jar is two `java` processes, and the second
is the server. Set the variable yourself, and it runs in one.

## Stopping the jar

Ctrl-C in its terminal, or a SIGTERM to the `java` process you started, stops it as
[Stopping](README-DOCKER.md#stopping) describes. A service manager must allow three times the Pipeline shutdown
timeout Setting plus 30 seconds: 120 seconds at the default. On Windows, Ctrl-C in the jar's window is the only stop
that drains.
