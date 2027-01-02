# Install with Docker

No image is published: Docker builds it from this repository, for `linux/amd64` or `linux/arm64`. You need Docker
Engine 25, Compose 2.20 and Buildx, or later. Without Docker, see [README-NATIVE.md](README-NATIVE.md).

```sh
git clone https://github.com/renegade-otter/altitude.git
cd altitude
docker compose up -d
```

- The first start downloads the model files (around 2GB) and answers no request until it has them. If that takes
  more than about 15 minutes, `docker compose ps` shows `unhealthy`, and the download goes on. A container is also
  `healthy` while a [database upgrade](#upgrade-to-a-newer-version) waits for an Admin or runs.
- **Run Setup at once**, at http://localhost:8080. The port is published on every network interface, and until Setup is
  done, whoever reaches it first creates the Admin account.
- Settings go in `.env` beside `compose.yaml`: [.env.example](.env.example) lists and explains them all. Changes to
  the container go in `compose.override.yaml`, under one `services:` key. Both take effect at `docker compose up -d`; a
  restart keeps the old variables and mounts.
- The container runs as user 1000, group 1000. On Linux, a host folder that it writes to must belong to that user
  (`sudo chown 1000:1000 <folder>`). Create the folder first: Docker creates a missing one as root.
- To update, run `git pull`, then `docker compose up -d --build`. Read
  [Upgrade to a newer version](#upgrade-to-a-newer-version) first.

**A database from a version before 26 December 2026 cannot be upgraded.** Altitude may not start with it, or may fail
later. Start anew with `docker compose down -v`, then `docker compose up -d`. This deletes your Libraries.

## Sign in from another machine

A browser keeps the session cookie over HTTPS, or over plain HTTP on `localhost` alone. At
`http://192.168.1.20:8080` the login page comes back. For a server reached on a LAN or a VPN only, set
`ALTITUDE_SECURE_COOKIES=false` in `.env`: the network can then read the cookie. Anywhere else, serve [HTTPS](#https).

## Memory

Altitude needs 6 GB of memory at least, and 8 GB or more is recommended. Docker Desktop's virtual machine must allow
as much (Settings → Resources, or `.wslconfig`).

An import works on several files at once: half the cores at most, and fewer where the memory is short. On a small
machine, set `ALTITUDE_IMPORT_PARALLELISM_MAX=2`.

With `ALTITUDE_IMPORT_ENABLED=false`, Altitude starts at about 300 MB instead of 1.4 GB. A search by description takes
it to about 1 GB. There is no Import page, and Watch folders and External folders are not scanned. No scan removes
anything, and what changed in the folders is found once Import is on again.

## Your data, and what to back up

| Docker volume | In the container | What it holds |
|---|---|---|
| `altitude-app_data` | `/data` | The Data directory. **A backup must cover it.** |
| `altitude-app_postgres` | | The database, under [PostgreSQL](#postgresql) |
| `altitude-app_models` | `/models` | The model files, which are downloaded again |

Altitude [backs up](#back-up) the database and the files while it runs.

- **Back up Altitude even if every Library is on an [Object store](#object-stores).** A Backup then has the database
  and none of these Libraries' files. Without the database, the bucket is a heap of files named by ID.
- Copy the bucket too, to another provider or a disk of yours. Make the Backup first and copy the bucket after it:
  files that the database does not know do no harm, while photos whose files are missing cannot be shown.
- **Back up the directories of [External folders](#external-folders) on their own.** A Backup has their photos with
  small Previews and no originals. Photos imported anew from the directory have no albums, names or Locations.
- A copy of an External folder's directory that is older than the Library lacks files, which then look deleted.
  Restore it to a new path and enter that path under **Edit…** in the folder's dialog: after a change of the path,
  Altitude asks before it removes anything.
- To copy the volumes yourself, stop the server first (`docker compose stop`), and copy the PostgreSQL volume together
  with the Data directory.
- Never run such a copy and the original at the same time if a Library is on an Object store: each would delete files
  that the other uses.

## Back up

1. Create a folder for the Backups, best on another disk, and mount it in `compose.override.yaml`:

   ```yaml
   services:
     altitude:
       volumes:
         - /mnt/backup/altitude:/backups
   ```

2. Run `docker compose up -d`.
3. As an Admin, open **Settings** > **Backup**, enter `/backups` as the directory, and press **Save**. The schedule's
   time is in the server's time zone (`TZ` in `.env`, else UTC).

The page explains the formats and the options. What it does not say:

- Incremental Backups share the folder `files` beside them. Move or copy the whole directory, never one Backup alone.
- Previews that a restored server could not make again, such as those of External folders, are always in the Backup.
- The JSON copy is `database-json.zip`, with a file for each table, such as `asset.jsonl`, and a row on each line.
- A failed backup shows only as a warning icon on **Settings**, with the reason on the **System Backup** page.
- If the backup drive was not connected when the container started, connect it and run `docker compose restart`.
- On a Mac, do not unplug the drive while Altitude runs: Docker Desktop cannot find it again, and Altitude then does
  not start. If you need to unplug it, run Altitude [without Docker](README-NATIVE.md#back-up). Docker Desktop on
  Windows has not been tried with such a drive.

**What a Backup does not hold:**

- The originals of External folders, and all files of Libraries on Object stores.
- `.env`, `compose.override.yaml`, and a config file if you use one. Keep copies of them with the Backups, and a note
  of the version you run, which `git rev-parse HEAD` prints.
- The model files, and uploads that are not yet imported.

**Whoever can read the Backups can read everything**: every photo, the password hashes of all accounts, and the key
that signs links. The JSON copy has the hashes and the key too. Backups are not encrypted.

## Restore a Backup

A Backup can be restored only into an empty server, one that has never been started. That server must use the same
database as the old one, SQLite or PostgreSQL, unless the Backup has a
[JSON copy](#move-between-sqlite-and-postgresql).

### On a new computer

Do not run `docker compose up` before step 5. If you already have, run `docker compose down` now, and do steps 2 and 3
of [On the same computer](#on-the-same-computer) after step 3. That deletes nothing.

1. Clone the repository and check out the version of the old server or a newer one (`git checkout <version>`), as an
   older one may refuse the Backup. A newer one may ask an Admin to
   [upgrade the database](#upgrade-to-a-newer-version) after step 5. If the old version is from before 26 December
   2026, use that same version. Before a later update, run `git checkout trunk`.
2. Run `docker compose build`.
3. Put your copies of `.env`, `compose.override.yaml` and the config file beside `compose.yaml`, and create the
   folders that `compose.override.yaml` mounts. Without copies, mount the folder of the Backups as in
   [Back up](#back-up). If the old server used PostgreSQL, `.env` needs the [three lines](#postgresql); the password
   can be a new one. If you also restore the photos of an External folder from a copy, give them
   [a new path](#your-data-and-what-to-back-up).
4. Restore the latest Backup, which is the last by name. The name of an Archive backup ends in `.zip`. Skip a name
   that ends in `.partial`.

   ```sh
   docker compose run --rm altitude --restore /backups/altitude-20261224T030000Z
   ```

   Wait for `The Server restore is complete`. `The Server restore failed` says why and what to do. If the restore is
   interrupted, run the same command again before you start Altitude.
5. Run `docker compose up -d`, and sign in with your old username and password.

Then read [After a restore](#after-a-restore).

### On the same computer

These steps go back to a Backup and keep the Libraries you have now.

1. Run `docker compose down`.
2. Give Altitude new, empty volumes: add this line to `.env`, and leave it there. The name can be any that you have
   not used yet, of lowercase letters, digits and hyphens.

   ```sh
   COMPOSE_PROJECT_NAME=altitude-2
   ```

3. If your Data directory is [a folder of the host](#a-folder-of-the-host-as-the-data-directory), rename it to a name
   not in use, and create an empty one in its place. Do the same with a folder that you mount as `/data/db`.
4. If you are going back because of an update, check out the version you had before it and build that. In the next
   step, take the Backup that you made before the update, not a later one.
5. Restore the Backup and start Altitude, as steps 4 and 5 above show.

To return to what you had:

1. Run `docker compose down`, and undo your change to `.env`.
2. If you renamed a folder, rename the restored one too, then give the old one its name back.
3. If you switched to another version, run `git checkout trunk`, then `docker compose build`.
4. Run `docker compose up -d`.
5. If the restored server took over the files of a Library on an Object store, take them back: open the Library as an
   Admin and press **Use files on this server…** in the notice.

Remove the old volumes only once the restored server has everything you need. **This deletes the old Libraries for
good**:

```sh
docker compose -p altitude-app down -v
```

`altitude-app` is the name before the first restore. After a later one, use the name that `.env` had before. A folder
that you renamed is not deleted.

### Move between SQLite and PostgreSQL

Restore a Backup with a JSON copy into an empty server that uses the other database. Your old Libraries stay as they
are, so you can go back.

1. As an Admin, open **Settings** > **Backup**, check **Include a JSON copy of the database** and press **Save**.
2. Press **Back up now**, and wait until the new Backup is in the list, marked **JSON copy**. Changes that you make in
   Altitude after that are not moved.
3. Do steps 1 to 3 of [On the same computer](#on-the-same-computer).
4. Choose the other database in `.env`: add the [three lines](#postgresql) for PostgreSQL, or delete them for SQLite.
   For SQLite with the Data directory in [a folder of the host](#a-folder-of-the-host-as-the-data-directory),
   `compose.override.yaml` also needs the `db` lines shown there.
5. Restore the Backup that you just made and start Altitude, as steps 4 and 5 of
   [On a new computer](#on-a-new-computer) show.

Photos without a Date Taken change places. Sorted or grouped by Date Taken with the newest first, PostgreSQL has them
first and SQLite last. With the oldest first, it is the other way around.

Then read [After a restore](#after-a-restore). To return to what you had, follow the end of
[On the same computer](#on-the-same-computer), and undo step 4 as well. After a move to SQLite, the old PostgreSQL
volume is deleted only with the profile in the command:

```sh
docker compose --profile postgres -p altitude-app down -v
```

To change the database as you move to a new computer, follow [On a new computer](#on-a-new-computer) with a Backup
that has a JSON copy, and at its step 3 choose the other database in `.env`.

### After a restore

- Everyone has to sign in again.
- If the Backup was made without Previews, Altitude makes them again in the background. A photo without its Preview
  shows an hourglass. Reload the page to see new Previews.
- Watch folders are paused, so that they do not import or delete files meant for the old server. Resume each one on
  the Import page.
- Backups are off until an Admin saves the **System Backup** settings. The old directory is refused as long as the file
  `altitude-backups.json` in it names the old server. If you will not use that server again, delete the file and save
  the page. Otherwise choose another directory, which can be a new folder inside the old one.
- The files of Libraries on Object stores stay out of reach until an Admin says that this server may use them. The
  config file must name the same Object stores as before. **Stop the old server for good first**: if both use the
  files, each can delete photos that the other still shows. Then open each of these Libraries and press **Use files on
  this server…** in the notice. Photos purged since the Backup was made are still listed, but cannot be opened unless
  you put their files back into the bucket.

### If a Backup is damaged

The restore checks every file. If some are damaged, it stops, says how many, and names other Backups to try. To
restore everything else from this one, add `--skip-damaged` to the end of the same command. It lists what it left out:

```sh
docker compose run --rm --entrypoint cat altitude /data/server-restore-left-out.txt
```

If you still have one of those photos, copy the unchanged file to the path that the list gives, **before you start
Altitude**. The photo then keeps its albums and people:

```sh
docker compose run --rm -v /home/me/photos:/photos --entrypoint cp altitude /photos/IMG_0001.jpg /data/<path in the list>
```

## Upgrade to a newer version

Some newer versions have to change the database first. Altitude then shows a page that says so, and an Admin starts
the upgrade there. Nobody can use Altitude until it is done, which can take hours with a large Library. One upgrade
covers any number of skipped versions. It never changes your originals.

1. In the version you have, make a [Backup](#back-up) with **Back up now**.
2. Make sure that you know an Admin's password. Only an Admin can start the upgrade, and the page has no way to reset
   a password.
3. Note the version you have, which `git rev-parse HEAD` prints. Connect the drives of your External folders: the
   upgrade goes on without a photo that it cannot find, but the grid then keeps showing its smaller, softer Preview.
4. Get the newer version, build it and start it:

   ```sh
   git checkout trunk
   git pull
   docker compose up -d --build
   ```

   For a certain version, run `git fetch --tags` and `git checkout <version>` in place of the first two commands, with
   a release's tag, such as `v0.2.0`, or a commit.
5. Open Altitude. If you see the login page, there is nothing to upgrade, and you are done.
6. On SQLite, skip this step, as the upgrade begins with a copy of its own. Under [PostgreSQL](#postgresql), copy the
   database now, while nobody can change it:

   ```sh
   docker compose exec postgres pg_dump -U altitude --format=custom --file=/tmp/altitude.dump altitude
   docker compose cp postgres:/tmp/altitude.dump altitude.dump
   ```

   Then check **I have a backup of the database** on the page. Keep `altitude.dump` where only you can read it.
7. Enter an Admin's username or email and password, and press **Start upgrade**. You can close the page meanwhile.

On SQLite, the copy is `altitude-v<version>-<time>.db`, beside the database in `/data/db`. It takes as much space as
the database, and the upgrade does not begin unless another 1 GB stays free. While it runs, the upgrade can need twice
the size of the database on top of the copy: once in `/data/db`, and once in the container's `/tmp`. Altitude never
deletes these copies. Once you are sure that you will not go back, delete the copy yourself:

```sh
docker compose exec altitude ls -l /data/db
docker compose exec altitude rm /data/db/altitude-v1-2026-12-24-1402.db
```

### If the upgrade stops

- **The server was stopped or restarted.** Start it again. The upgrade goes on from the work that was saved. But if it
  was still copying the database, an Admin has to start the upgrade again.
- **A step failed.** The page says which one, and `docker compose logs altitude` says why. Finished work is saved. Fix
  the cause, such as a full disk or a missing original, then enter an Admin's login and press **Try again**. Or go back,
  as below.

### Go back to the previous version

If no Admin has pressed **Start upgrade** yet, or if the page says that nothing was changed, the database is as it
was: start the previous version, as step 3 for SQLite below shows. Once the upgrade has changed the database, the
previous version refuses it, even if the upgrade did not finish.

There are two ways to go back. With either, you lose what was done in Altitude after the copy or the Backup was made.

- **Put back the copy of the database**, as the steps below show. This is quick, but the copy has no photos and no
  other files. Photos that you imported after it was made are no longer in the Library, and photos that you purged are
  listed but cannot be opened. An upgrade can also change files that Altitude makes itself, such as Previews, and
  those stay changed.
- **Restore the Backup** from before the upgrade, as [On the same computer](#on-the-same-computer) shows. Take this
  way if you have used the newer version for a while, or if images are missing or wrong after the first way.

On SQLite:

1. Stop Altitude and find the copy, the latest if there are several. The time in its name is in UTC. The number after
   `v` is the version of the database, not of Altitude.

   ```sh
   docker compose stop
   docker compose run --rm --entrypoint ls altitude -l /data/db
   ```

2. Put the copy in place of the database, and delete the two files that belong to the newer database:

   ```sh
   docker compose run --rm --entrypoint cp altitude /data/db/altitude-v1-2026-12-24-1402.db /data/db/altitude.db
   docker compose run --rm --entrypoint rm altitude -f /data/db/altitude.db-wal /data/db/altitude.db-shm
   ```

   **Do not leave out the second command**, even if you see no such files. They hold the last changes of the newer
   database, and SQLite would add these to the copy, which can damage it or bring the upgrade back.
3. Start the previous version, with what you noted before the upgrade in place of `<version>`:

   ```sh
   git checkout <version>
   docker compose up -d --build
   ```

Under PostgreSQL:

1. Stop Altitude, but leave PostgreSQL running: `docker compose stop altitude`.
2. Delete the newer database, create an empty one, and load the copy:

   ```sh
   docker compose cp altitude.dump postgres:/tmp/altitude.dump
   docker compose exec postgres dropdb -U altitude altitude
   docker compose exec postgres createdb -U altitude altitude
   docker compose exec -e "PGOPTIONS=-c max_parallel_maintenance_workers=0" postgres pg_restore -U altitude --exit-on-error --dbname=altitude /tmp/altitude.dump
   ```

   Without `PGOPTIONS`, the last command can fail with `could not resize shared memory segment`, as a container has
   little shared memory. If it fails for any reason, repeat the commands from `dropdb` on.
3. Start the previous version, as step 3 above shows.

## A folder of the host as the Data directory

In `compose.override.yaml`:

```yaml
services:
  altitude:
    volumes:
      - /srv/altitude/data:/data
      - db:/data/db
volumes:
  db:
```

The `db` lines keep the SQLite database in a Docker volume of its own, `altitude-app_db`. SQLite needs a local disk,
and a network share is none, nor is any folder of the host under Docker Desktop: the database can be corrupted there.
If you copy the data yourself, copy both the folder and that volume. Under [PostgreSQL](#postgresql), leave the `db`
lines out.

The folder starts empty: what the `altitude-app_data` volume held stays in that volume.

## Object stores

A Library can keep its files on Amazon S3 or a service compatible with it. The **Object store** is named in a config
file, and each Library's **Storage** is chosen when it is created.

- Every file passes through the server, so an import takes longer: over twice as long in a trial with DigitalOcean
  Spaces. Browsing is hardly slower.
- A Library's Storage never changes, and the Library records only the Object store's name. Keep the entry, under the
  same name, for as long as a Library is on it. The address, the bucket and the keys may change.

### The bucket and its key

Create a private bucket, with no period in its name: the HTTPS certificates of AWS and DigitalOcean do not cover an
address that begins with such a name. Then create a key for this bucket alone:

- **DigitalOcean Spaces:** a key with limited access, set to Read/Write/Delete on the bucket.
- **AWS:** an IAM user's key that allows `s3:ListBucket` on the bucket, and `s3:GetObject`, `s3:PutObject`,
  `s3:DeleteObject` and `s3:AbortMultipartUpload` on `<bucket>/*`.

Without the right to list, no Library can be created on the Object store, and when a file is missing, AWS answers that
access is refused, which Altitude cannot tell from wrong keys.

### The config file

Create `application.conf` beside `compose.yaml`, which user 1000 must be able to read.
[reference.conf](altitude/resources/reference.conf) shows an entry and its rules. Beyond it:

- Leave `endpoint` out for AWS alone.
- On Spaces, `region` is always `us-east-1`, and `endpoint` is the region's address without the bucket's name:
  `https://nyc3.digitaloceanspaces.com`.
- Write `${…}`, never `${?…}`, which silently drops a key whose variable is not set.

Put the keys in `.env`. `compose.yaml` passes neither the file nor these variables on to the container, so do that in
`compose.override.yaml`:

```yaml
services:
  altitude:
    environment:
      ALTITUDE_CONFIG: /config/application.conf
      ALTITUDE_ARCHIVE_ACCESS_KEY:
      ALTITUDE_ARCHIVE_SECRET_KEY:
    volumes:
      - ./application.conf:/config/application.conf:ro
```

After a change to `application.conf` alone, `docker compose restart altitude` is enough. The log names each Object
store with its bucket and address.

### HTTPS and proxies

- Over a plain `http` endpoint, anyone on the network path can read and alter your photos, and sees the access key,
  though not the secret key.
- Altitude follows `HTTP_PROXY` and `NO_PROXY`, for an `https` endpoint too, and ignores `HTTPS_PROXY`.
- It takes no address, region or key from `AWS_…` variables or `~/.aws`. But where there is a `~/.aws/config` that
  Amazon's client cannot parse, a server with an Object store does not start.

### Rules for the bucket

- **End unfinished uploads after a week** (`AbortIncompleteMultipartUpload`). An original over 16 MB is uploaded in
  parts, and a crash or an outage can leave some behind. Altitude does not see them, and you pay for them. Spaces
  deletes them after 30 days by itself.
- **Turn on versioning**, if the service has it; on Spaces, only the API does. The key above cannot delete old
  versions. A photo that you purge stays there too, so add a rule that deletes old versions. Keep them for as long as
  you keep backups of the database: an older one still shows the photos purged since.
- **Never let a rule expire current files, or move them to an archive that must restore a file before it can be
  read.**
- **Never point a Watch folder or an External folder at a mount of the bucket**, or of a part of it. Altitude would
  take its own files for new photos.

### When an Object store cannot be reached

The Library shows a notice, with the reason for an Admin, and takes no uploads and no exports. The log has a line with
`is Unreachable`. Nothing already imported is lost, and an upload that was cut off is listed as failed in the Import
history. The Library comes back by itself within about half a minute after the Object store is back.

## Watch folders

Mount the folder of the host outside `/data`, and add the Watch folder with its path inside the container:

```yaml
services:
  altitude:
    volumes:
      - /mnt/incoming:/watch/incoming
```

User 1000 must be able to read the folder, and to write to it if the Watch folder deletes the files it has imported;
any other can be mounted read-only (`:ro`). One that deletes must stay
[clear of every External folder](#a-watch-folder-that-deletes).

## External folders

Altitude only reads the photos of an External folder, so mount its directory read-only, and add it with the path
inside the container. It may overlap neither `/data` nor a Watch folder.

```yaml
services:
  altitude:
    volumes:
      - /mnt/photos:/external/photos:ro
```

User 1000 must be able to read the files, and to list and enter every directory; what it cannot enter is left out, and
named in the folder's dialog. Where only a group of the host may read them, give the container that group's number,
under `altitude:`:

```yaml
    group_add:
      - "1001"
```

### What takes a photo out of the Library

| What happens | What Altitude does |
|---|---|
| A file is deleted, or moved out of the directory | Its photo leaves the Library once two scans at least 90 seconds apart, with no stop, pause or outage between them, have missed the file. If the file comes back within the Recovery window, so does the photo, albums included |
| 50 files or more are gone, or more than half | Nothing until an Admin decides: the folder is "on hold" |
| The drive is away, or the directory is empty or cannot be read | Nothing, however long it lasts |
| A file is moved, renamed or changed within the directory | The photo stays, with its albums |
| You delete the External folder | Its photos leave the Library at once, and the files stay. Within the Recovery window an Admin can restore it, with its photos |

- Photos that left unasked within the last 24 hours count towards the 50, which is the Setting **External folder
  removal limit (files)**: at 1, Altitude asks about every file.
- The Recovery window is the Setting **External folder recovery window (days)**: 30 to 365 days, 30 by default. A
  photo that left comes back as it was once a scan finds its file in the directory again, renamed or with its tags
  rewritten, though not both. A file moved to another External folder is a new photo there.
- After the window the photo is purged, but not while its file may be there unseen, as on a drive that is away. A
  deleted External folder's photos go by the date alone.
- A directory emptied on purpose looks like a drive that is away: it stays unavailable until an Admin purges the
  photos that left it, with **Purge now**.
- To restore a deleted External folder, choose **External folder history** in the **⋯** menu of the top folder, as an
  Admin, then **Restore** on the entry of its deletion. Restore is refused while another External folder overlaps its
  path, or another folder has its name. Adding the directory again instead makes new photos, without albums.
- After **Purge now**, a deleted External folder can no longer be restored.
- The history keeps each entry for **External folder history (days)**: 90 by default, never shorter than the window,
  and 0 keeps it forever.

**Pause an External folder before you move its directory to another disk.** Files that go one after another look
deleted, and up to 49 photos can leave the Library before Altitude asks. When all files are in their new place, enter
the new path under **Edit…**, if it is another one, and press **Resume**. Do the same before you take a disk out of a
pool (Unraid, mergerfs), which does not tell that one is away.

### A drive that is not always there

A drive that is away when the container starts leaves an empty directory in its place. The External folder is then
unavailable, and keeps every photo with its Preview. Once the drive is back, run `docker compose restart`.

On a Linux host the container can follow the drive instead. Mount the directory **above** the drive's mount point,
with `rslave`:

```yaml
      - /mnt:/external:ro,rslave
```

A drive at `/mnt/photos` is then at `/external/photos`, and the next scan finds it, within 10 minutes or at once with
**Scan now**. Where Docker says `not a shared or slave mount`, run `sudo mount --make-rshared /` on the host first, at
each boot. `ro` does not cover a drive that is mounted later: mount it read-only on the host to rule writes out.

Docker Desktop on a Mac does not follow a drive: macOS will not eject one that a container has mounted, and one that
was unplugged stays away even after a restart of the container. For photos on such a drive, run Altitude
[without Docker](README-NATIVE.md#external-folders). Docker Desktop on Windows has not been tried with one.

### A Watch folder that deletes

A Watch folder that deletes what it has imported must not reach the files of an External folder by another path. So do
not give it:

- a directory inside the External folder's, mounted on its own: `/mnt/photos/incoming:/watch/incoming` beside
  `/mnt/photos:/external/photos`;
- the same network share, mounted a second time;
- a disk of the pool that the External folder is on (Unraid's `/mnt/disk1` beside `/mnt/user`, mergerfs), or a bind
  mount of its directory.

Altitude refuses a path that it can tell overlaps, and before it deletes a file it keeps what an External folder may
have. It cannot keep what the External folder's own path does not show: on a share that lists an old state or hides
files, or on a drive that is away and was never scanned.

So these deletions wait, for **every Watch folder of the server**, while any External folder cannot be checked: its
drive is away, its directory is empty or cannot be read, or a directory in it has lost all its files. A paused one
counts, and a deleted one until its Recovery window ends. Imports go on. To end the wait, bring the drive back or
decide on what is on hold. Deleting the External folder does not end it while it can be restored: **Purge now** on the
entry of its deletion does.

### Network shares

Mount the share on the host, and its mount point into the container. As a Docker volume of type `nfs` or `cifs`, a
share whose server is away keeps the container from starting. On Linux, add these options in `/etc/fstab`:

| Share | Option | Why |
|---|---|---|
| SMB | `nohandlecache` | Otherwise Linux may show a directory as it was many minutes ago |
| NFS | `noac` | For the same reason, at the cost of speed. Not tried with Altitude yet |
| NFS | `softerr`, or `soft` | Otherwise whatever asks for a file waits for as long as the server is gone, and that can stop all imports. Not tried either |

- A share may not tell of what other machines change. New photos then come with the next scan, every 10 minutes (the
  Setting **External folder scan interval (min)**), or with **Scan now**.
- A file that the share hides from Altitude looks deleted, and its photo leaves the Library: Samba's `veto files` and
  `hide unreadable` do that. Use an account that may read everything.

### Changes that show late on Linux

Altitude has Linux tell it of changes, with one watch for each directory, and the host limits the watches of each
user. When there are none left, the folder's dialog says so, and changes wait for the next scan. Raise the limit on
the host:

```sh
echo 'fs.inotify.max_user_watches=1048576' | sudo tee /etc/sysctl.d/60-altitude.conf
sudo sysctl --system
```

Altitude tries again after an hour, or at once when you pause and resume the External folder.

### A container that does not end

A mount that a program serves (sshfs, rclone, mergerfs) can hang, and Linux may then not end a server that waits for
it, not even by `docker kill`: its process stays, though Docker may call the container exited. End that program on
the host (`sudo pkill -KILL sshfs`) or the mount (`sudo umount -f /mnt/photos`), and the server ends too.

## PostgreSQL

`.env.example` has the three lines that switch to PostgreSQL. Decide before Setup: the two databases share no data. To
take your Libraries along later, follow [Move between SQLite and PostgreSQL](#move-between-sqlite-and-postgresql).

- The password is set when the PostgreSQL volume is first filled. Changing the line afterwards changes what Altitude
  sends, not what PostgreSQL expects.
- Without a password, `docker compose up -d` does not stop: both containers fail and are started again and again.
  `docker compose logs` shows it.

## Files that belong to another user

Where the folders of the host belong to another user, as on many NAS systems, run the container as that user:

```yaml
services:
  altitude:
    user: "1001:1001"
    volumes:
      - /srv/altitude/data:/data
      - /srv/altitude/models:/models
```

A Docker volume is created for user 1000, so mount `/data` and `/models` on folders of the host that the user owns.
Where `/data` is a network share, give a SQLite database a folder of a local disk as `/data/db`, owned by that user
too, in place of the `db` volume.

## Stopping

`docker compose stop` gives the server 120 seconds: it refuses new requests, lets those under way end, and imports the
files it has already accepted before it closes the database.

- Whatever stops the container must allow three times the Pipeline shutdown timeout Setting (30 seconds by default)
  plus 30 seconds. If you raise the Setting, raise `stop_grace_period` in `compose.override.yaml` with it.
- A NAS's container manager, or anything else that stops containers with a timeout of its own, must be given 120
  seconds or more.
- A stop cut short loses nothing already imported. The uploads it cut off are listed as failed in the Import history;
  a Watch folder reads its files again.

## Without a route to the internet

A server that cannot download the model files does not start, and its log lists each missing file with its URL, size
and SHA-256. Download the eight files on another machine ([Models](README.md#models) lists them), put them in a folder
named `v1` that user 1000 owns, and mount that folder's parent as `/models`:

```yaml
services:
  altitude:
    volumes:
      - /srv/altitude/models:/models
```

Building the image needs the internet as well. Build it on a connected machine of the server's architecture, and move
it: `docker save -o altitude.tar altitude:local` there, `docker load -i altitude.tar` on the server.

## HTTPS

Put a reverse proxy that serves HTTPS in front of Altitude; `compose.yaml` holds none. So that only a proxy on the
same machine reaches port 8080, set `ALTITUDE_PUBLISH_PORT=127.0.0.1:8080` in `.env`.

The proxy must do four things:

- Pass the `Host` header on as the browser sent it. Otherwise the Import page's live status is refused.
- Let WebSocket connections through, which carry that live status.
- Take a request body of any size: an upload is one request per file, however large the file.
- Talk HTTP/1.1 to Altitude. Over HTTP/1.0 an export that fails midway looks like a finished download.

Caddy does all four unasked. So does Traefik, but its entry point's read timeout (`respondingTimeouts.readTimeout`)
must allow the longest upload. nginx needs all four set: `proxy_set_header Host $http_host`, the `Upgrade` and
`Connection` headers of its WebSocket proxying, `client_max_body_size 0` and `proxy_http_version 1.1`.
