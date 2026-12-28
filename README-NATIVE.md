# Install natively

Without Docker, Altitude runs as one jar on Java 21. There is a jar per platform, each holding that platform's native
libraries alone. A release's jars are on its page under [Releases](https://github.com/renegade-otter/altitude/releases), with
what [checks a download](#checking-a-download). Where there is no release yet, or to run the sources as they are, build
the jars from this repository, as [Building the jars](#building-the-jars) shows. To run Altitude under Docker instead,
see [README-DOCKER.md](README-DOCKER.md).

| System | Jar | At least |
|---|---|---|
| Linux on 64-bit x86 | `altitude-<version>-linux-x86_64.jar` | glibc 2.29: Ubuntu 20.04, Debian 11, RHEL or Rocky 9 |
| Linux on 64-bit ARM: a Raspberry Pi 4 or 5 with 8 GB on a 64-bit OS, Ampere, Graviton | `altitude-<version>-linux-arm64.jar` | glibc 2.29, on a kernel of 4, 16 or 64 KB pages |
| macOS on Apple Silicon | `altitude-<version>-macosx-arm64.jar` | macOS 15 |
| macOS on Intel | None: run [Docker Desktop](README-DOCKER.md), macOS 14 or later | |
| Windows on 64-bit x86 | `altitude-<version>-windows-x86_64.jar` | Smart App Control off ([Windows](#windows)) |
| Windows on ARM | None of its own: run Docker Desktop, or the `windows-x86_64` jar on an x64 Java, emulated (not verified) | |
| 32-bit ARM, RISC-V, ppc64le, Alpine and other musl systems | None, and no Docker image either | |

Each jar needs a 64-bit Java 21 or later, of the same processor as the jar; a runtime (JRE) is enough. Eclipse Temurin
21, from [adoptium.net](https://adoptium.net), is one. Put the jar in a folder of its own, and start it with:

```sh
java -jar altitude-<version>-<platform>.jar
```

The jar checks the Java and the system before anything else. A Java older than 21, or the jar of another system, stops
it with a line that says what to install, which jar to take instead, or that Altitude runs there with Docker.

The first start downloads the model files, about 1.6 GB, and answers no request until it has them; the log, in the
terminal, shows the progress. Then open http://localhost:8080 and run Setup.

Altitude needs 6 GB of memory at least, and 8 GB or more is recommended. On a small machine, cap the import threads as
[Memory](README-DOCKER.md#memory) in the Docker guide says, with `import.parallelism.max=2` in `application.conf` or
`ALTITUDE_IMPORT_PARALLELISM_MAX=2` in the environment. A server that takes no new photos needs far less with
`import.enabled=false` or `ALTITUDE_IMPORT_ENABLED=false`, as the same section says.

## Linux

bytedeco's OpenCV and FFmpeg link GTK 2, ALSA and XCB, which a desktop has and a headless server often lacks. On Debian
or Ubuntu, install them with:

```sh
sudo apt install libgtk2.0-0 libasound2 libxcb1 libxcb-shm0
```

On Ubuntu 24.04, Debian 13 and later, two of them have new names:

```sh
sudo apt install libgtk2.0-0t64 libasound2t64 libxcb1 libxcb-shm0
```

Other distributions have the same libraries under names of their own. A start that misses one fails with one line,
`Altitude could not start:`, which names the missing file and both sets of packages.

```sh
java -jar altitude-<version>-linux-x86_64.jar
```

On a 64-bit ARM machine, the jar is `altitude-<version>-linux-arm64.jar`.

## macOS

The jar is for an Apple Silicon Mac on macOS 15 or later. Install an arm64 Java 21 (Temurin's `aarch64` build for
macOS), then start the jar in Terminal:

```sh
java -jar altitude-<version>-macosx-arm64.jar
```

An Intel Java, which Rosetta runs on an Apple Silicon Mac, reports an Intel Mac: the jar then stops and says to install
an arm64 Java. An Intel Mac has no jar, since ONNX Runtime ships no native libraries for it. Run Altitude there with
[Docker Desktop](README-DOCKER.md), on macOS 14 or later.

## Windows

Install an x64 Java 21, then start the jar in PowerShell or a Command Prompt:

```sh
java -jar altitude-<version>-windows-x86_64.jar
```

Smart App Control blocks libraries that are not signed, and most of the jar's native libraries are not. When it is
on, which a new installation of Windows 11 can have, the start fails as they load. Turn it off in Windows Security > App &
browser control > Smart App Control; no reinstall of Windows is needed. Or run Altitude with
[Docker Desktop](README-DOCKER.md) instead.

Windows on ARM has no jar: neither bytedeco nor ONNX Runtime builds for it. Docker Desktop runs the image there. The
`windows-x86_64` jar on an x64 Java 21, which Windows runs emulated, may run too, but that is not verified.

On Windows, Ctrl-C in the jar's window is the stop that drains ([Stopping the jar](#stopping-the-jar)).

## Where the jar keeps its files

Altitude's folder is the jar's, wherever it is started from, so the user who starts it must be able to write to the
jar's folder.

| Where | What it holds |
|---|---|
| `application.conf`, beside the jar | The config file, if there is one. Without it, the defaults apply. |
| `data/`, beside the jar | The Data directory: the database, the files of every Library on This server, and the uploads not yet imported. **A backup must cover it.** |
| `~/.cache/altitude/models/` | The Models directory: the model files. They can be downloaded again, so they are never part of a backup. |
| `~/.cache/altitude/natives/` | ONNX Runtime's, SQLite's and sqlite-vector's native libraries, and on macOS JNA's. The first start of each build of a jar unpacks them into a folder of that build's own, and later starts load them from there. A folder no start has used for 30 days is removed. |
| `~/.javacpp/cache/` | OpenCV's, FFmpeg's and OpenBLAS's native libraries, which javacpp, the library that loads them, unpacks itself. |

`~` is the home folder, `C:\Users\<you>` on Windows. Where `XDG_CACHE_HOME` names an absolute path, the
`altitude/` folder is in it, in place of `~/.cache/altitude/`. A start that cannot write the natives folder fails,
naming it.

`application.conf` takes the keys of [reference.conf](altitude/resources/reference.conf), which describes each one.
To keep the Data directory and the model files elsewhere, for one:

```
fs.data.dir="/srv/altitude/data"
models.dir="/srv/altitude/models"
```

A relative path is under the jar's folder; in `models.dir` alone, `~/` is the home folder. An environment variable wins
over the file: `ALTITUDE_DATA_DIR` and `ALTITUDE_MODELS_DIR` here, and `reference.conf` names the variable of each key
that has one. `ALTITUDE_CONFIG` names another config file, a relative one under the jar's folder.

Keep the Data directory on a local disk: on a network share SQLite's database can be corrupted, and a start that
recognizes one under its database logs a warning. It holds no original of an [External folder](#external-folders): back
those directories up on their own, as [Your data](README-DOCKER.md#your-data-and-what-to-back-up) in the Docker guide
says.

A Watch folder can be any folder of the machine outside the Data directory. The user who starts the jar must be able to
read it, and to write to it when the Watch folder deletes the files it has imported. On Linux, start the jar under a UTF-8
locale (`LANG=C.UTF-8`, or another UTF-8 one): under the C or POSIX locale Java reads file names as ASCII, so a Watch
folder takes names that differ only in other characters for one file and skips all but one, an External folder cannot
show a photo with such a name, and the start logs a warning. Date Imported's day is a day in the machine's own time
zone, which each start logs.

A newer jar upgrades the database of an older one, so before you change the jar, read
[Upgrade to a newer version](#upgrade-to-a-newer-version).

**A database from a version before 26 December 2026 cannot be upgraded.** Altitude may not start with it, or may fail
later. Start anew then: move the `data/` folder away (and give PostgreSQL an empty database), run Setup, and import your
photos again.

## Back up

Altitude backs itself up while it runs, the database included.

1. Create a folder for the Backups, best on another disk. The user who starts the jar must be able to write to it.
2. As an Admin, open **Settings** > **Backup** and enter the folder's full path, such as `/mnt/backup/altitude` or, on
   Windows, `D:\Backups`. Choose a format and a schedule, then press **Save**. The time is in the machine's own time zone.
3. Press **Back up now** to make the first Backup at once.

[Back up](README-DOCKER.md#back-up) in the Docker guide explains the two formats, the options to leave out Previews and to
include a JSON copy, what a Backup does not hold, and why only you should be able to read it. Here, the files to keep with
the Backups yourself are `application.conf`, if you have one, and the jar.

You can also copy the Data directory yourself, for example with backup software that you already use. Stop the server first,
so that the database is copied whole. On PostgreSQL, copy its database too.

## Restore a Backup

A Backup can be restored only into an empty server, one that has never been started. A Backup made under Docker works here
too. The server must use the same database as the old one, SQLite or PostgreSQL, unless the Backup has a
[JSON copy](#move-between-sqlite-and-postgresql).

### On a new computer

1. Install Java, and put the jar in a folder of its own, but **do not start it yet**. If you already have, stop it and do
   step 2 of [On the same computer](#on-the-same-computer), which deletes nothing. Use the same version as before
   or a newer one, as an older one may refuse the Backup. A newer one may ask an Admin to
   [upgrade the database](#upgrade-to-a-newer-version) after step 4. If the old version is from before 26 December 2026, use
   that same version.
2. Put your copy of `application.conf` beside the jar, if you had one. If the old server used PostgreSQL, create a new, empty
   database with the pgvector extension, as step 4 of
   [Move between SQLite and PostgreSQL](#move-between-sqlite-and-postgresql) shows, and enter its address, user and password
   there. If you also restore the photos of an External folder from a copy, give them
   [a new path](README-DOCKER.md#your-data-and-what-to-back-up).
3. In the jar's folder, restore the latest Backup, which is the last by name. The name of an Archive backup ends in `.zip`.
   Skip a name that ends in `.partial`.

   ```sh
   java -jar altitude-<version>-<platform>.jar --restore /mnt/backup/altitude/altitude-20261224T030000Z
   ```

   On Windows:

   ```sh
   java -jar altitude-<version>-windows-x86_64.jar --restore "D:\Backups\altitude-20261224T030000Z"
   ```

   Wait for `The Server restore is complete`. If you see `The Server restore failed` instead, that line says why and what
   to do. If the restore is interrupted, run the same command again before you start Altitude.
4. Start the jar as usual, and sign in with your old username and password. The first start downloads the model files again.

Then read [After a restore](README-DOCKER.md#after-a-restore) in the Docker guide.

### On the same computer

These steps go back to a Backup and keep the Libraries you have now, in case you need them again.

1. Stop Altitude.
2. Rename the Data directory, `data` beside the jar unless your config names another, to a name that is not in use, such as
   `data-old`. On PostgreSQL, also create a new, empty database with the pgvector extension, as step 4 of
   [Move between SQLite and PostgreSQL](#move-between-sqlite-and-postgresql) shows, and enter it in `application.conf` in
   place of the old one.
3. If you are going back because of an update, put the old jar beside the new one, and use it from here on. In the next
   step, take the Backup that you made before the update, not a later one.
4. Restore the Backup and start Altitude, as steps 3 and 4 above show.

To return to what you had, stop Altitude, rename `data` to another name that is not in use, then `data-old` to `data`. On
PostgreSQL, enter the old database again. If you changed the jar, start the newer one. Delete `data-old` only once the
restored server has everything you need: **it holds your old Libraries**.

### Move between SQLite and PostgreSQL

Altitude keeps its database in SQLite unless your config says otherwise. To change the database of a server, restore a Backup
with a JSON copy into an empty server that uses the other one. Your old Libraries stay as they are, so you can go back.

1. In Altitude, as an Admin, open **Settings** > **Backup**, check **Include a JSON copy of the database** and press **Save**.
   If you have not set up backups yet, do all of [Back up](#back-up) first.
2. Press **Back up now**, and wait until the new Backup is in the list, marked **JSON copy**. Changes that you make in
   Altitude after that are not moved.
3. Stop Altitude, and rename the Data directory, `data` beside the jar unless your config names another, to a name that is not
   in use, such as `data-old`.
4. Choose the other database in `application.conf` beside the jar. If you set `ALTITUDE_DB_ENGINE` in the environment,
   change it there instead, as it wins over the file.
   - For PostgreSQL, you need a PostgreSQL server that has the pgvector extension. Altitude is tested with PostgreSQL 18 and
     pgvector 0.8. Create a user and an empty database, and add the extension to it. This needs a superuser of PostgreSQL,
     here `postgres`:

     ```sh
     createuser -h localhost -U postgres --pwprompt altitude
     createdb -h localhost -U postgres --owner=altitude altitude
     psql -h localhost -U postgres --dbname=altitude --command="CREATE EXTENSION vector"
     ```

     Then enter these lines, with the address of your PostgreSQL server and the password that you gave the user:

     ```
     db.engine=postgres
     db.postgres.url="jdbc:postgresql://localhost/altitude"
     db.postgres.user="altitude"
     db.postgres.password="the-password"
     ```

   - For SQLite, change `db.engine` to `sqlite`. You can leave the other lines.
5. With the same jar as before, restore the Backup that you just made and start Altitude, as steps 3 and 4 of
   [On a new computer](#on-a-new-computer) show.

Photos without a Date Taken change places. If you sort or group by Date Taken with the newest first, PostgreSQL has them first
and SQLite last. With the oldest first, it is the other way around.

Then read [After a restore](README-DOCKER.md#after-a-restore) in the Docker guide. To return to what you had, stop Altitude,
undo step 4, rename `data` to another name that is not in use, then `data-old` to `data`. Delete `data-old` and the old
PostgreSQL database only once the new server has everything you need.

You can also change the database as you move to a new computer: follow [On a new computer](#on-a-new-computer) with a Backup
that has a JSON copy, and at its step 2 choose the other database, as step 4 above shows.

### If a Backup is damaged

The restore checks every file. If some are damaged, it stops, says how many, and names other Backups to try. To restore
everything else from this one, add `--skip-damaged` to the end of the same command. What it left out is listed in
`server-restore-left-out.txt` in the Data directory. If you still have one of those photos, copy the unchanged file to the path
that the list gives, **before you start Altitude**, and it keeps its albums, people and edits.

## Upgrade to a newer version

[Upgrade to a newer version](README-DOCKER.md#upgrade-to-a-newer-version) in the Docker guide says what an upgrade does, and
[If the upgrade stops](README-DOCKER.md#if-the-upgrade-stops) says what to do then. Both hold for the jar too. A
database from a version before 26 December 2026 cannot be upgraded:
[Where the jar keeps its files](#where-the-jar-keeps-its-files) says how to start anew.

1. With the jar you have, make a [Backup](#back-up) with **Back up now**, and make sure that you know an Admin's password.
2. [Stop Altitude](#stopping-the-jar). Put the new jar in the same folder and keep the old one, so that you can go back to it.
3. Start the new jar, and open Altitude as usual. If you see the login page, there is nothing to upgrade, and you are done.
4. On SQLite, skip this step, as the upgrade begins with a copy of its own. On PostgreSQL, copy the database now, while nobody
   can change it. Run this in the jar's folder, with the address, user and database of your `application.conf` and a `pg_dump`
   that is no older than the PostgreSQL server:

   ```sh
   pg_dump -h localhost -U altitude --format=custom --file=altitude.dump altitude
   ```

   Then check **I have a backup of the database** on the page. Keep the file `altitude.dump` where only you can read it.
5. Enter an Admin's username or email and password, and press **Start upgrade**. You can close the page meanwhile, but not
   the terminal. When the upgrade is done, the login page opens.

On SQLite, the copy is `altitude-v<version>-<time>.db`, beside the database in `data/db`. It takes as much space as the
database, and the upgrade does not begin unless another 1 GB stays free. While it runs, the upgrade can need twice
the size of the database on top of the copy: once in `data/db`, and once in the system's temp folder. Altitude never deletes
these copies. Delete the copy yourself once you are sure that you will not go back.

### Go back to the previous version

Read [Go back to the previous version](README-DOCKER.md#go-back-to-the-previous-version) in the Docker guide first. It says
when nothing has to be put back, what you lose, and when to take the other way, [restoring the Backup](#on-the-same-computer).
These steps put back the copy of the database alone, without photos or other files.

On SQLite:

1. Stop Altitude, and find the copy in `data/db`, the latest if there are several. The time in its name is in UTC. The number
   after `v` is the version of the database, not of Altitude.
2. Put the copy in place of the database, and delete the two files that belong to the newer database. Run this in the jar's
   folder, with the name of your copy in the first command. If your config names another Data directory, use its path in place
   of `data`:

   ```sh
   cp data/db/altitude-v1-2026-12-24-1402.db data/db/altitude.db
   rm -f data/db/altitude.db-wal data/db/altitude.db-shm
   ```

   On Windows, do the same in File Explorer. **Always delete the two files if they are there**: they hold the last changes of
   the newer database, and SQLite would add these to the copy, which can damage it or bring the upgrade back.
3. Start the old jar.

On PostgreSQL:

1. Stop Altitude.
2. Delete the newer database, create an empty one, and load the copy. Run this in the jar's folder, with your own
   address and database, and your user after `--owner=`. It needs a superuser of PostgreSQL, here `postgres`, as no one else
   may install the `vector` extension:

   ```sh
   dropdb -h localhost -U postgres altitude
   createdb -h localhost -U postgres --owner=altitude altitude
   pg_restore -h localhost -U postgres --exit-on-error --dbname=altitude altitude.dump
   ```

   If the last command fails with `could not resize shared memory segment`, as it can where PostgreSQL runs in a container,
   set the environment variable `PGOPTIONS` to `-c max_parallel_maintenance_workers=0` and repeat all three commands.
3. Start the old jar.

## Object stores

A Library can keep its files on Amazon S3 or a service compatible with it, instead of in the Data directory. Put the
entry in `application.conf` beside the jar, and its keys in the environment of the user who starts the jar:

```sh
export ALTITUDE_ARCHIVE_ACCESS_KEY=the-access-key
export ALTITUDE_ARCHIVE_SECRET_KEY=the-secret-key
java -jar altitude-<version>-<platform>.jar
```

The entry, the rights of the key, the rules for the bucket and what an outage looks like are under [Object
stores](README-DOCKER.md#object-stores) in the Docker guide. Read [what to back
up](README-DOCKER.md#your-data-and-what-to-back-up) there too: Altitude needs [backups](#back-up) even if every Library
is on an Object store. They hold the database, but none of these Libraries' files.

On macOS, the jar ignores `HTTP_PROXY`. To reach an Object store through a proxy there, pass
`-Dhttp.proxyHost=<host> -Dhttp.proxyPort=<port>` to `java`, before `-jar`.

## External folders

An External folder shows a directory of the machine in the Library as it is. Altitude only reads the photos there: an
External folder never changes, moves or deletes one. Press **Add External folder** in Browse, as an Admin, and enter the
path, such as `/mnt/photos` or `/Volumes/Photos`. It may overlap neither the Data directory nor a Watch folder. The user
who starts the jar must be able to read the files, and to list and enter every directory.

Read these parts of the Docker guide before you rely on one. They hold for the jar too:

- [What takes a photo out of the Library](README-DOCKER.md#what-takes-a-photo-out-of-the-library), how long it can come
  back with its file, how an Admin restores a deleted External folder or purges now what could still come back, and why
  to pause an External folder before you move its directory to another disk.
- [A Watch folder that deletes](README-DOCKER.md#a-watch-folder-that-deletes), which must not reach the same files by
  another path.
- [Network shares](README-DOCKER.md#network-shares), with the mount options for Linux.
- On Linux, [the limit of file watches](README-DOCKER.md#changes-that-show-late-on-linux), and
  [a hanging mount](README-DOCKER.md#a-container-that-does-not-end) that keeps the server from ending.

A drive may come and go while the jar runs. Its photos stay in the Library with their Previews, and the next scan finds
it again, within 10 minutes or at once with **Scan now**. This was tried with disk images on a Mac, not yet with a USB
drive, and External folders were not tried on Windows at all.

## Reaching it from another machine

The jar listens on `localhost`, port 8080, so this machine alone can reach it, and each start logs the address. Run
Setup before you open it to the network: until Setup is done, whoever reaches the address first creates the Admin
account, and the log carries a warning for as long as no Admin exists.

For a server reached on a LAN or a VPN only, put these lines in `application.conf` beside the jar:

```
server.host="0.0.0.0"
server.secure_cookies=false
```

`ALTITUDE_HOST=0.0.0.0` and `ALTITUDE_SECURE_COOKIES=false` in the environment do the same. The first takes requests on
every network interface of the machine. The second lets the session cookie travel over plain HTTP, as
[Sign in from another machine](README-DOCKER.md#sign-in-from-another-machine) in the Docker guide explains, and every
start then logs a warning that says so. `server.port`, or `ALTITUDE_PORT`, moves it off port 8080; 0 takes any free
port, which the start logs.

Anywhere else, keep both lines out and serve HTTPS through a reverse proxy, as [HTTPS](README-DOCKER.md#https) in the
Docker guide shows: a proxy on the same machine reaches the jar on `localhost` as it is.

## ONNX Runtime's telemetry

ONNX Runtime, which runs the Scene models, sends usage data to Microsoft unless `ORT_DISABLE_TELEMETRY=1` is in the
process's environment when its library loads, and a running Java cannot set its own environment. So the jar starts Java
once more, with the same options and arguments and the variable set, and waits for it: a running jar is two `java`
processes, and the second one is the server.

Where `ORT_DISABLE_TELEMETRY=1` is set already, the jar runs in the one process. Set it yourself for a debugger or JMX,
whose port the second process would otherwise take a second time, and for a Java agent (`-javaagent:`, `-agentlib:`,
`-agentpath:`) or a flight recording (`-XX:StartFlightRecording`), which would otherwise run in both processes; the jar
says so when it sees one among the options.
On Linux and macOS:

```sh
ORT_DISABLE_TELEMETRY=1 java -jar altitude-<version>-<platform>.jar
```

In PowerShell, `$env:ORT_DISABLE_TELEMETRY = "1"` first.

## Stopping the jar

Ctrl-C in its terminal, or a SIGTERM to the `java` process you started (`kill <pid>` on Linux and macOS), stops it as
[Stopping](README-DOCKER.md#stopping) in the Docker guide describes for the container: it refuses new requests, lets
those under way end, and imports the files it has already accepted before it closes the database. Anything that stops it with a timeout of its own, such as a
service manager, must allow three times the Pipeline shutdown timeout Setting plus 30 seconds: 120 seconds at the
Setting's default.

On Windows, Ctrl-C in the jar's window is the one stop that drains: nothing outside the window can ask it to.

## Checking a download

A release holds a `SHA256SUMS` file beside its jars. With it in the jar's folder, this says `OK` for a jar that arrived
whole:

```sh
sha256sum --ignore-missing -c SHA256SUMS        # Linux
shasum -a 256 --ignore-missing -c SHA256SUMS    # macOS
```

On Windows, `Get-FileHash altitude-<version>-windows-x86_64.jar` in PowerShell prints the jar's SHA-256, to compare with
its line of the file.

Each jar also has a build provenance attestation: GitHub's signed record that its Actions built that file from this
repository at the release's tag. The [GitHub CLI](https://cli.github.com) checks it:

```sh
gh attestation verify altitude-<version>-<platform>.jar --repo renegade-otter/altitude
```

## Building the jars

With the JDK of [Development setup](README.md#development-setup), from a clone of this repository:

```sh
make dist-jars
```

It builds the four jars, `out/dist-jars/altitude-<version>-<platform>.jar`, whichever machine it runs on; copy the one
for your system to the machine it is to run on. `<version>` is `0.1.0-SNAPSHOT`, or what `ALTITUDE_VERSION` names, as
it does in a release's build (`publishVersion` in `build.mill`). Windows has no `make`:
there, `.\mill.bat altitude.platformJar` builds the Windows jar alone, into `out\altitude\platformJar.dest\`.
