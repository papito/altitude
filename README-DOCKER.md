# Install with Docker

Altitude runs as one container, built on your machine from this repository: no image is published. You will need
Docker Engine 25 or later with the Compose plugin (2.20 or later) and Buildx; Docker Desktop has all three. The image
is built for 64-bit x86 (`linux/amd64`) or 64-bit ARM (`linux/arm64`), whichever the machine is. Without Docker,
Altitude runs as one jar on Java 21: see [README-NATIVE.md](README-NATIVE.md).

```sh
git clone https://github.com/renegade-otter/altitude.git
cd altitude
docker compose up -d
```

The first run builds the image. The first start then downloads the model files (close to 2GB) and answers no request
until it has them. Follow it with:

```sh
docker compose logs -f altitude
docker compose ps
```

`docker compose ps` shows the container as `starting` until the server answers, then `healthy`. A download that takes
more than about 15 minutes shows it as `unhealthy` and goes on all the same. A container is also `healthy` while it
waits for an Admin to start a [database upgrade](#upgrade-to-a-newer-version), and during the upgrade.

Then open http://localhost:8080 and run Setup **at once**. Altitude is published on port 8080 of every network
interface of the machine, and until Setup is done, whoever reaches that address first creates the Admin account. The
log carries a warning for as long as no Admin exists.

What you may change goes in a file named `.env` beside `compose.yaml`. [.env.example](.env.example) lists every
setting, each commented out:

```sh
cp .env.example .env
```

A change to `.env` takes effect at the next `docker compose up -d`. `ALTITUDE_PUBLISH_PORT=9000` in it, for one,
publishes Altitude on port 9000 instead of 8080.

Changes to the container itself (a folder of the host, another user) go in a file named `compose.override.yaml`
beside `compose.yaml`, which Compose reads with it. The sections below each show the lines they need; one file holds
them all, under one `services:` key.

Altitude is a technology preview. After a `git pull`, `docker compose up -d --build` builds the image again. A newer
version upgrades the database of an older one, so before you update, read
[Upgrade to a newer version](#upgrade-to-a-newer-version).

**A database from a version before 26 December 2026 cannot be upgraded.** Altitude may not start with it, or may fail
later. Start anew then, which deletes your Libraries, so have your photos elsewhere first. With the Data directory in its
volume:

```sh
docker compose down -v
docker compose up -d
```

## Sign in from another machine

A browser keeps Altitude's session cookie over HTTPS, or over plain HTTP on `localhost` alone. So
`http://localhost:8080` works as it is, while at `http://192.168.1.20:8080`, from another machine, a sign-in does not
hold: the login page comes back. For a server reached on a LAN or a VPN only, put this line in `.env`:

```sh
ALTITUDE_SECURE_COOKIES=false
```

The session cookie then travels over plain HTTP, where the network can read it, and every start logs a warning that
says so. Anywhere else, leave the line out and serve [HTTPS](#https).

## Time zone

Set the server's time zone in `.env` before the first Import:

```sh
TZ=Europe/Berlin
```

The day an asset was imported on (Date Imported) is a day in the server's time zone, which is UTC unless this line
names another. Each start logs the zone it runs in.

## Look

Altitude has four looks besides its own: `graphite`, `darkroom`, `contact-sheet` and `blueprint`. To use one, set it in
`.env` and run `docker compose up -d`:

```sh
ALTITUDE_UI_LOOK=graphite
```

Every account then sees that look. These four are dark only, so the switch between the light and the dark theme is not
shown. A name that is none of them stops the start.

## Memory

Altitude needs 6 GB of memory at least, and 8 GB or more is recommended. `compose.yaml` sets no limit, so the
container has what the machine has. Docker Desktop runs containers in a virtual machine with a memory limit of its
own, which must allow as much (Settings → Resources, or `.wslconfig` with the WSL 2 backend).

An import works on several files at once: half the cores at most, and fewer where the memory is short. On a small
machine, cap it in `.env` (2 is the least):

```sh
ALTITUDE_IMPORT_PARALLELISM_MAX=2
```

Most of the memory is for imports. If nothing new comes into your Libraries, turn Import off in `.env` and run
`docker compose up -d`:

```sh
ALTITUDE_IMPORT_ENABLED=false
```

Altitude then starts at about 300 MB, instead of 1.4 GB. Editing and exporting photos takes it to about 800 MB, and a
search by description to about 1 GB. There is no Import page, and Watch folders and External folders are not scanned.
No scan removes anything from your Libraries, and what changed in the folders is found once Import is on again.

## Your data, and what to back up

| Docker volume | In the container | What it holds |
|---|---|---|
| `altitude-app_data` | `/data` | The Data directory: the database, the files of every Library on This server, and the uploads not yet imported. **A backup must cover it.** Under [PostgreSQL](#postgresql), the database is in a volume of its own. |
| `altitude-app_models` | `/models` | The Models directory: the model files. They can be downloaded again, so they are never part of a backup. |

Altitude [backs up](#back-up) both the database and the files while it runs. If you have lost a server, go straight to
[Restore a Backup](#restore-a-backup).

**Back up Altitude even if every Library is on an [Object store](#object-stores).** A Backup then has the database and
none of these Libraries' files. Without the database, the bucket is a heap of files named by ID: no folders, albums,
people, Locations or edits. The bucket needs a copy of its own too, at another provider or on a disk of yours: the
service guards against its own broken disks, not against a delete, a stolen key or a closed account. Make the Backup
first and copy the bucket after it. Files that the database does not know do no harm, while photos whose files are
missing cannot be shown.

The Data directory holds no original of an [External folder](#external-folders), so **back those directories up on
their own**. Restored alone, neither half makes up for the other:

- From a Backup, the Library has these photos with their small Previews, and no original to open or edit.
- From the photos, Altitude imports them anew. Their albums, names, Locations and edits are gone.
- A backup of the photos that is older than the Library lacks files, which then look deleted. Restore it to a new path
  and enter that path under **Edit…** in the folder's dialog: after a change of the path, Altitude asks before it
  removes anything.

You can also copy the volumes yourself, for example with backup software that you already use, or to move everything to
another computer as it is. Stop the server first (`docker compose stop`), so that the database is copied whole. Under
[PostgreSQL](#postgresql), copy its volume together with the Data directory. If a Library is on an
[Object store](#object-stores), never run such a copy and the original at the same time: Altitude cannot tell the two
apart, and each would delete files that the other uses.

`docker compose down` removes the container and keeps the volumes. `docker compose down -v` deletes them, **your
Libraries included**. A plain `down` also leaves behind the unnamed volume that was the container's `/tmp`;
`docker volume prune` removes such leftovers. While the container exists that volume holds the server's temporary
files, which every start clears, so it does not grow from one run to the next.

## Back up

1. Create a folder for the Backups, best on another disk. On a Mac or Windows, make it in the Finder or Explorer, such as
   `/Volumes/Backup/altitude` or `D:\Backups\altitude`. On Linux, also give it to user 1000, the user the container runs as
   unless `user:` in `compose.override.yaml` names another:

   ```sh
   sudo mkdir -p /mnt/backup/altitude
   sudo chown 1000:1000 /mnt/backup/altitude
   ```

2. Mount it in `compose.override.yaml`, with the path of your folder before `:/backups`:

   ```yaml
   services:
     altitude:
       volumes:
         - /mnt/backup/altitude:/backups
   ```

3. Run `docker compose up -d`.
4. In Altitude, as an Admin, open **Settings** > **Backup** and enter `/backups` as the directory. Choose a format and a
   schedule, then press **Save**. The time is in the server's [time zone](#time-zone), which is UTC unless `.env` has a
   `TZ` line.
5. Press **Back up now** to make the first Backup at once.

There are two formats, and you can restore the whole server from any Backup of either:

- **Incremental** copies only what is new or has changed, so it suits a backup every night. These Backups share the folder
  `files` beside them, so move or copy the whole directory, never one Backup alone.
- **Archive** puts everything into one `.zip` file each time. You can carry that file away by itself.

If you check **Leave out Previews**, Backups have far fewer files, though they take up nearly as much space. A Preview is
the small picture that stands for a photo or a video, and a restored server makes it again from the original. Previews that
it could not make again, such as those of External folders, are always in the Backup.

If you check **Include a JSON copy of the database**, each Backup holds the database a second time, as JSON text. With it you
can [move between SQLite and PostgreSQL](#move-between-sqlite-and-postgresql), and your own scripts can read your data:
`database-json.zip` has a file for each table, such as `asset.jsonl`, with a row on each line. Each backup then takes longer
and needs more space.

Altitude keeps the latest 7 Backups unless you change the number. If a backup fails, a warning icon shows on **Settings**,
and the **System Backups** page says why. Altitude does not notify you in any other way, so check that page now and then.

If the backup drive was not connected when the container started, connect it and run `docker compose restart`. On a Mac, do
not unplug the drive while Altitude runs: Docker Desktop cannot find it again, and Altitude then does not start. If you need
to unplug it, run Altitude [without Docker](README-NATIVE.md#back-up). Docker Desktop on Windows has not been tried
with such a drive.

**What a Backup does not hold:**

- The originals of External folders, and all files of Libraries on Object stores. Back them up
  [on their own](#your-data-and-what-to-back-up).
- `.env`, `compose.override.yaml`, and a config file if you use one. Keep copies of them with the Backups, and a note of
  the version you run, which `git rev-parse HEAD` prints.
- The model files, which are downloaded again, and uploads that are not yet imported.

**Whoever can read the Backups can read everything**: every photo, the password hashes of all accounts, and the key that
signs links. The JSON copy has the hashes and the key too. Backups are not encrypted, so keep them where only you can read
them.

## Restore a Backup

A Backup can be restored only into an empty server, one that has never been started. That server must use the same database
as the old one, SQLite or PostgreSQL, unless the Backup has a [JSON copy](#move-between-sqlite-and-postgresql).

### On a new computer

Do not run `docker compose up` before step 7. If you already have, run `docker compose down` now, and do steps 2 and 3 of
[On the same computer](#on-the-same-computer) after step 4. That deletes nothing.

1. Get Altitude:

   ```sh
   git clone https://github.com/renegade-otter/altitude.git
   cd altitude
   ```

2. Use the version of the old server or a newer one, as an older one may refuse the Backup. A newer one may ask an Admin
   to [upgrade the database](#upgrade-to-a-newer-version) after step 7. If the old version is from before 26 December 2026,
   use that same version. To switch to the version you noted, put it in place of `<version>`. Before a later update, run
   `git checkout trunk` to leave it.

   ```sh
   git checkout <version>
   ```

3. Build the image:

   ```sh
   docker compose build
   ```

4. Put your copies of `.env`, `compose.override.yaml` and, if you have one, the config file beside `compose.yaml`, and
   create the folders that `compose.override.yaml` mounts. On Linux, those that Altitude writes to must belong to user
   1000, or to the user that `user:` names in that file.
   If you have no copies, mount the folder of the Backups as step 2 of [Back up](#back-up) shows. If the old server used
   PostgreSQL, `.env` also needs the [three lines](#postgresql) for it; the password can be a new one. If you also restore
   the photos of an External folder from a copy, give them [a new path](#your-data-and-what-to-back-up).
5. Look in the folder of the Backups for the latest one, which is the last by name (`ls /mnt/backup/altitude` on Linux).
   The name of an Archive backup ends in `.zip`. Skip a name that ends in `.partial`.
6. Restore it, with its name after `/backups/`:

   ```sh
   docker compose run --rm altitude --restore /backups/altitude-20261224T030000Z
   ```

   Wait for `The Server restore is complete`. If you see `The Server restore failed` instead, that line says why and what
   to do. If the restore is interrupted, run the same command again before you start Altitude.
7. Start Altitude, and sign in with your old username and password. The first start downloads the model files again.

   ```sh
   docker compose up -d
   ```

Then read [After a restore](#after-a-restore).

### On the same computer

These steps go back to a Backup and keep the Libraries you have now, in case you need them again.

1. Stop Altitude:

   ```sh
   docker compose down
   ```

2. Give it new, empty volumes: add this line to `.env`, and leave it there. The name can be any that you have not used yet,
   of lowercase letters, digits and hyphens. The names of the volumes start with it from then on, and the model files are
   downloaded again.

   ```sh
   COMPOSE_PROJECT_NAME=altitude-2
   ```

3. If your Data directory is [a folder of the host](#a-folder-of-the-host-as-the-data-directory), rename it to a
   name not in use, and create an empty one in its place. Do the same with a folder that you mount as `/data/db`. On Linux,
   the new ones must belong to user 1000, or to the user that `user:` names in `compose.override.yaml`:

   ```sh
   sudo mv /srv/altitude/data /srv/altitude/data-old
   sudo mkdir /srv/altitude/data
   sudo chown 1000:1000 /srv/altitude/data
   ```

4. If you are going back because of an update, switch to the version you had before it and build that, as steps 2 and 3
   above show. In the next step, take the Backup that you made before the update, not a later one.
5. Restore the Backup and start Altitude, as steps 5 to 7 above show.

To return to what you had:

1. Run `docker compose down`, and undo your change to `.env`.
2. If you renamed a folder, rename the restored one too, then give the old one its name back:

   ```sh
   sudo mv /srv/altitude/data /srv/altitude/data-restored &&
     sudo mv /srv/altitude/data-old /srv/altitude/data
   ```

3. If you switched to another version, run `git checkout trunk`, then `docker compose build`.
4. Run `docker compose up -d`.
5. If the restored server took over the files of a Library on an Object store, take them back: open the Library as an Admin
   and press **Use files on this server…** in the notice.

Remove the old volumes only once the restored server has everything you need. **This deletes the old Libraries for good**:

```sh
docker compose -p altitude-app down -v
```

`altitude-app` is the name before the first restore. After a later one, use the name that `.env` had before. A folder that
you renamed is not deleted.

### Move between SQLite and PostgreSQL

To change the database of a server, restore a Backup with a JSON copy into an empty server that uses the other one. Your old
Libraries stay as they are, so you can go back.

1. In Altitude, as an Admin, open **Settings** > **Backup**, check **Include a JSON copy of the database** and press **Save**.
   If you have not set up backups yet, do all of [Back up](#back-up) first.
2. Press **Back up now**, and wait until the new Backup is in the list, marked **JSON copy**. Changes that you make in
   Altitude after that are not moved.
3. Stop Altitude and give it new, empty volumes, as steps 1 to 3 of [On the same computer](#on-the-same-computer) show.
4. Choose the other database in `.env`:
   - For PostgreSQL, add the [three lines](#postgresql), with a password of your own.
   - For SQLite, delete these three lines. If your Data directory is
     [a folder of the host](#a-folder-of-the-host-as-the-data-directory), `compose.override.yaml` also needs the `db` lines
     shown there.
5. Restore the Backup that you just made and start Altitude, as steps 5 to 7 of [On a new computer](#on-a-new-computer) show.

Photos without a Date Taken change places. If you sort or group by Date Taken with the newest first, PostgreSQL has them first
and SQLite last. With the oldest first, it is the other way around.

Then read [After a restore](#after-a-restore). The end of [On the same computer](#on-the-same-computer) says how to return to
what you had, and how to delete it for good. To return, undo step 4 as well. After a move to SQLite, the old PostgreSQL volume
is deleted only if you add the profile to the command:

```sh
docker compose --profile postgres -p altitude-app down -v
```

You can also change the database as you move to a new computer: follow [On a new computer](#on-a-new-computer) with a Backup
that has a JSON copy, and at its step 4 choose the other database in `.env`.

### After a restore

- Everyone has to sign in again.
- If the Backup was made without Previews, Altitude makes them again in the background. With many photos this takes a while,
  but you can use Altitude meanwhile. The bottom of the page shows the progress, and a photo without its Preview shows an
  hourglass. Reload the page to see new Previews.
- Watch folders are paused, so that they do not import or delete files meant for the old server. Resume each one on the
  Import page.
- Backups are off until an Admin saves the **System Backups** page. The old directory is refused as long as the file
  `altitude-backups.json` in it names the old server. If you will not use that server again, delete the file and save the
  page. Otherwise choose another directory, which can be a new folder inside the old one, such as `/backups/second`.
- The files of Libraries on Object stores stay out of reach until an Admin says that this server may use them. The config
  file must name the same Object stores as before. **Stop the old server for good first**: if both use the files, each
  can delete photos that the other still shows. Then open each of these Libraries and press **Use files on this
  server…** in the notice. Photos purged since the Backup was made are still listed, but cannot be opened unless you put
  their files back into the bucket.

### If a Backup is damaged

The restore checks every file. If some are damaged, it stops, says how many, and names other Backups to try. To restore
everything else from this one, add `--skip-damaged` to the end of the same command. It lists what it left out in a file
that you can read with:

```sh
docker compose run --rm --entrypoint cat altitude /data/server-restore-left-out.txt
```

If you still have one of those photos, copy the unchanged file to the path that the list gives, **before you start
Altitude**. The photo then keeps its albums, people and edits:

```sh
docker compose run --rm -v /home/me/photos:/photos --entrypoint cp altitude /photos/IMG_0001.jpg /data/<path in the list>
```

## Upgrade to a newer version

Some newer versions of Altitude have to change the database first. Altitude then shows a page that says so, and an Admin
starts the upgrade there. Nobody can use Altitude until the upgrade is done, which can take hours with a large Library. You
can skip versions, as one upgrade does all that is needed. It never changes your originals.

A database from a version before 26 December 2026 cannot be upgraded. The top of this page says how to start anew.

Run all the commands below in Altitude's folder, the one with `compose.yaml`.

1. In the version you have, make a [Backup](#back-up) with **Back up now**.
2. Make sure that you know an Admin's password. Only an Admin can start the upgrade, and the page has no way to reset a
   password.
3. Note the version you have, which this command prints:

   ```sh
   git rev-parse HEAD
   ```

4. Get the newer version, build it and start it:

   ```sh
   git checkout trunk
   git pull
   docker compose up -d --build
   ```

   For a certain version, run `git fetch --tags` and `git checkout <version>` in place of the first two commands, with the
   tag of a release, such as `v0.2.0`, or a commit. Altitude is built from what is checked out, so it stays at that version
   until you check out another one and build again.
5. Open Altitude as usual. If you see the login page, there is nothing to upgrade, and you are done.
6. On SQLite, skip this step, as the upgrade begins with a copy of its own. Under [PostgreSQL](#postgresql), copy the
   database now, while nobody can change it:

   ```sh
   docker compose exec postgres pg_dump -U altitude --format=custom --file=/tmp/altitude.dump altitude
   docker compose cp postgres:/tmp/altitude.dump altitude.dump
   ```

   Then check **I have a backup of the database** on the page. Keep the file `altitude.dump` where only you can read it.
7. Enter an Admin's username or email and password, and press **Start upgrade**. You can close the page meanwhile. When the
   upgrade is done, the login page opens.

On SQLite, the copy is `altitude-v<version>-<time>.db`, beside the database in `/data/db`. It takes as much space as the
database, and the upgrade does not begin unless another 1 GB stays free. While it runs, the upgrade can need twice
the size of the database on top of the copy: once in `/data/db`, and once in the container's `/tmp`. Altitude never deletes
these copies. Once you are sure that you will not go back, delete the copy yourself. The first command lists the files. Use
the name of your copy in the second:

```sh
docker compose exec altitude ls -l /data/db
docker compose exec altitude rm /data/db/altitude-v1-2026-12-24-1402.db
```

### If the upgrade stops

- **The server was stopped or restarted.** Start it again. The upgrade goes on from the work that was saved, and nobody has
  to press anything. But if it was still copying the database, an Admin has to start the upgrade again.
- **A step failed.** The page says which one, and `docker compose logs altitude` says why. Finished work is saved. Fix
  the cause, such as a full disk, then enter an Admin's login and press **Try again**. Or go back, as below.

### Go back to the previous version

If no Admin has pressed **Start upgrade** yet, or if the page says that nothing was changed, the database is as it was. Then
you only have to start the previous version, as step 3 for SQLite below shows. Once the upgrade has changed the
database, the previous version refuses it, even if the upgrade did not finish. Its log then names both database versions.

There are two ways to go back. With either, you lose what was done in Altitude after the copy or the Backup was made.

- **Put back the copy of the database**, as the steps below show. This is quick, but the copy has no photos and no other
  files. Photos that you imported after it was made are no longer in the Library, and photos that you purged are listed but
  cannot be opened. An upgrade can also change files that Altitude makes itself, such as Previews, and those stay changed.
- **Restore the Backup** from before the upgrade, as [On the same computer](#on-the-same-computer) shows. It holds the
  database and the files, so take this way if you have used the newer version for a while, or if images are missing or
  wrong after the first way.

On SQLite:

1. Stop Altitude and find the copy, the latest if there are several. The time in its name is in UTC. The number after `v` is
   the version of the database, not of Altitude.

   ```sh
   docker compose stop
   docker compose run --rm --entrypoint ls altitude -l /data/db
   ```

2. Put the copy in place of the database, and delete the two files that belong to the newer database. Use the name of your
   copy in the first command:

   ```sh
   docker compose run --rm --entrypoint cp altitude /data/db/altitude-v1-2026-12-24-1402.db /data/db/altitude.db
   docker compose run --rm --entrypoint rm altitude -f /data/db/altitude.db-wal /data/db/altitude.db-shm
   ```

   **Do not leave out the second command**, even if you see no such files. They hold the last changes of the newer database,
   and SQLite would add these to the copy, which can damage it or bring the upgrade back.
3. Start the previous version, with what you noted before the upgrade in place of `<version>`:

   ```sh
   git checkout <version>
   docker compose up -d --build
   ```

Under PostgreSQL:

1. Stop Altitude, but leave PostgreSQL running:

   ```sh
   docker compose stop altitude
   ```

2. Delete the newer database, create an empty one, and load the copy:

   ```sh
   docker compose cp altitude.dump postgres:/tmp/altitude.dump
   docker compose exec postgres dropdb -U altitude altitude
   docker compose exec postgres createdb -U altitude altitude
   docker compose exec -e "PGOPTIONS=-c max_parallel_maintenance_workers=0" postgres pg_restore -U altitude --exit-on-error --dbname=altitude /tmp/altitude.dump
   ```

   Without `PGOPTIONS`, the last command can fail with `could not resize shared memory segment`, as a container has little
   shared memory. If it fails for any reason, repeat the commands from `dropdb` on.
3. Start the previous version, as step 3 above shows.

## A folder of the host as the Data directory

To keep the Data directory in a folder of the host, create the folder first and give it to user 1000, the user the
container runs as. Docker creates a folder that does not exist as root, and Altitude cannot write there.

```sh
sudo mkdir -p /srv/altitude/data
sudo chown 1000:1000 /srv/altitude/data
```

Then, in `compose.override.yaml`:

```yaml
services:
  altitude:
    volumes:
      - /srv/altitude/data:/data
      - db:/data/db
volumes:
  db:
```

The second line keeps the SQLite database in a Docker volume of its own, `altitude-app_db`. SQLite needs a local
disk, and a network share is none, nor is any folder of the host under Docker Desktop: the database can be corrupted
there, and a start that recognizes such a folder under its database logs a warning. If you copy the data yourself instead
of using [Backups](#back-up), copy both the folder and the `altitude-app_db` volume. [PostgreSQL](#postgresql) is the other
way to keep the database off such a folder, and needs no `db` line.

The folder starts empty: what the `altitude-app_data` volume held stays in that volume.

## Object stores

A Library can keep its files (originals, Previews, edited images and face images) on Amazon S3 or a service compatible
with it, instead of on the server's disk. You name such a service, an **Object store**, in a config file. The New
library dialog and Setup then ask for each Library's **Storage**: This server, or one of your Object stores.

Every file passes through the server, so an import takes longer than on This server: over twice as long in a trial with
DigitalOcean Spaces. Browsing is hardly slower.

A Library's Storage never changes, and the Library records only the Object store's name. So keep the entry, under the
same name, for as long as a Library is on it. The address, the bucket and the keys may change, for example after you
copy the whole bucket to another one.

### The bucket and its key

Create a private bucket, with no period in its name: the HTTPS certificates of AWS and DigitalOcean do not cover an
address that begins with such a name. Then create a key for this bucket alone:

- **DigitalOcean Spaces:** a key with limited access, set to Read/Write/Delete on the bucket.
- **AWS:** the key of an IAM user with this policy. The first statement covers `HeadBucket` and `ListObjectsV2`, the
  second everything else that Altitude asks for, uploads in parts included:

  ```json
  {
    "Version": "2012-10-17",
    "Statement": [
      {
        "Effect": "Allow",
        "Action": "s3:ListBucket",
        "Resource": "arn:aws:s3:::my-photos"
      },
      {
        "Effect": "Allow",
        "Action": ["s3:GetObject", "s3:PutObject", "s3:DeleteObject", "s3:AbortMultipartUpload"],
        "Resource": "arn:aws:s3:::my-photos/*"
      }
    ]
  }
  ```

Without the right to list, no Library can be created on the Object store, and when a file is missing, AWS answers that
access is refused, which Altitude cannot tell from wrong keys.

### The config file

Create a file named `application.conf` beside `compose.yaml`, with an entry for each Object store. This example has one
on AWS, named `archive`, and one on DigitalOcean, named `spaces`. Copy only what you need:

```
storage.object_stores {
  archive {
    region = "eu-central-1"
    bucket = "my-photos"
    access_key = ${ALTITUDE_ARCHIVE_ACCESS_KEY}
    secret_key = ${ALTITUDE_ARCHIVE_SECRET_KEY}
  }
  spaces {
    endpoint = "https://nyc3.digitaloceanspaces.com"
    region = "us-east-1"
    bucket = "my-photos"
    access_key = ${ALTITUDE_SPACES_ACCESS_KEY}
    secret_key = ${ALTITUDE_SPACES_SECRET_KEY}
  }
}
```

- `endpoint` is the service's address, and is left out for AWS alone. Leave out the bucket's name, which DigitalOcean's
  page shows in front: `https://nyc3.digitaloceanspaces.com`, not `https://my-photos.nyc3.digitaloceanspaces.com`.
- `region` on Spaces is always `us-east-1`. The endpoint tells where the bucket really is.
- The keys come from variables that you name. Only names that start with `ALTITUDE_` work. Write `${…}`, never `${?…}`,
  which silently drops a key whose variable is not set. Without its `endpoint`, an entry means AWS.
- [reference.conf](altitude/resources/reference.conf) has the rules for an Object store's name, and `path_style`, which
  few services need.

Put the keys in `.env`, those of `archive` here:

```sh
ALTITUDE_ARCHIVE_ACCESS_KEY=the-access-key
ALTITUDE_ARCHIVE_SECRET_KEY=the-secret-key
```

`compose.yaml` passes neither the file nor these variables on to the container. Do so in `compose.override.yaml`:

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

User 1000 must be able to read the file. Then run `docker compose up -d`, and again after any change to
`compose.override.yaml` or `.env`: a restart alone keeps the container's old variables and mounts. Altitude reads
`application.conf` only at startup. After you change it, run `docker compose restart altitude`.

The log then names each Object store with its bucket and address. If a value is missing or empty, for example because
its variable is not passed on, Altitude does not start, and the log names the key.

### HTTPS and proxies

Use an `https` endpoint. Over plain `http`, anyone on the network path can read and alter your photos, and sees
the access key, though not the secret key.

Altitude follows the `HTTP_PROXY` and `NO_PROXY` variables of its environment, for an `https` endpoint too, and ignores
`HTTPS_PROXY`. The proxy can read what goes to an `http` endpoint. For an `https` one it sees only the address.

It takes no address, region or key from `AWS_…` variables or `~/.aws`. But where there is a `~/.aws/config` that
Amazon's client cannot parse, a server with an Object store does not start.

### Rules for the bucket

Set these up at the service:

- **End unfinished uploads after a week** (`AbortIncompleteMultipartUpload`). An original over 16 MB is uploaded in
  parts, and a crash or an outage can leave some behind. Altitude does not see them, and you pay for them. Spaces
  deletes them after 30 days by itself.
- **Turn on versioning**, if the service has it. The bucket then keeps an old version of each file that is deleted or
  overwritten. The policy above does not let the key delete old versions. On Spaces, only the API turns it on. A photo
  that you purge in Altitude stays there too, so add a rule that deletes old versions. Keep them for as long as you keep
  backups of the database: an older one still shows the photos purged since.
- **Never let a rule expire current files, or move them to an archive that must restore a file before it can be read.**
  Altitude needs each at any time.
- **Never point a Watch folder or an External folder at a mount of the bucket**, or of a part of it. Altitude would take
  its own files for new photos.

### When an Object store cannot be reached

The Library shows a notice, and grey tiles in place of photos that do not load, and takes no uploads and no exports. Its
folders, names and searches still work, nothing already imported is lost, and an upload that was cut off is listed as
failed in the Import history, so you can upload it again. If an export was cut off, the browser shows a failed
download. Start the export again once the notice is gone.

An Admin sees the reason in the notice. The log has it too, with the details, in a line with `is Unreachable`. The
Library comes back by itself within about half a minute after the Object store is back, or after you correct the bucket
or the key's rights. In the first minute of an outage it takes about 10 seconds. A change to the config file or to
`.env` takes effect only once you run the command for it, as above.

## Watch folders

A Watch folder is a directory on the server, which under Docker means a directory inside the container. Mount the
folder of the host in `compose.override.yaml`:

```yaml
services:
  altitude:
    volumes:
      - /mnt/incoming:/watch/incoming
```

After `docker compose up -d`, add the Watch folder on the Import page, as an Admin, with the path inside the
container: `/watch/incoming`. User 1000 must be able to read the folder. A Watch folder that deletes the files it has
imported must also be able to write to it; any other can be mounted read-only (`/mnt/incoming:/watch/incoming:ro`).
Mount it outside `/data`: a Watch folder may not overlap the Data directory. One that deletes must also stay
[clear of every External folder](#a-watch-folder-that-deletes).

## External folders

An External folder shows a directory of the server in the Library as it is. Altitude only reads the photos there: an
External folder never changes, moves or deletes one. So mount the directory read-only, in `compose.override.yaml`:

```yaml
services:
  altitude:
    volumes:
      - /mnt/photos:/external/photos:ro
```

After `docker compose up -d`, press **Add External folder** in Browse, as an Admin, and enter the path inside the
container: `/external/photos`. It may overlap neither `/data` nor a Watch folder.

User 1000 must be able to read the files, and to list and enter every directory; what it cannot enter is left out, and
named in the folder's dialog (**⋯** > **External folder…**). Where only a group of the host may read them, give the
container that group's number, under `altitude:`:

```yaml
    group_add:
      - "1001"
```

### What takes a photo out of the Library

| What happens | What Altitude does |
|---|---|
| A file is deleted, or moved out of the directory | Its photo leaves the Library once two scans at least 90 seconds apart, with no stop, pause or outage between them, have missed the file. If the file comes back within the Recovery window, so does the photo, edits and albums included |
| 50 files or more are gone, or more than half | Nothing until an Admin decides: the folder is "on hold" |
| The drive is away, or the directory is empty or cannot be read | Nothing, however long it lasts |
| A file is moved, renamed or changed within the directory | The photo stays, with its albums and edits |
| You delete the External folder | Its photos leave the Library at once, and the files stay. Within the Recovery window an Admin can restore it, with its photos |

Photos that left unasked within the last 24 hours count towards the 50. It is the Setting **External folder removal
limit (files)**: at 1, Altitude asks about every file.

A photo that left can come back for the Recovery window, the Setting **External folder recovery window (days)**: 30 to
365 days, 30 by default. Meanwhile it is out of sight, its Preview still stored, and it comes back as it was once a scan
finds its file in the directory again, renamed or with its tags rewritten, though not both. A file moved to another
External folder is a new photo there. After the window the photo is purged, but not while its file may be there unseen,
as on a drive that is away; a deleted External folder's photos go by the date alone. A directory emptied on purpose
looks like a drive that is away: it stays unavailable until an Admin purges the photos that left it (**Purge now**,
below).

To restore a deleted External folder, choose **External folder history** in the **⋯** menu of the top folder, as an
Admin, then **Restore** on the entry of its deletion. It comes back with its photos as they were, and unless it was
paused a scan catches up with its directory. Restore is refused while another External folder overlaps its path, or
another folder has its name: edit or delete that one first. Adding the directory again instead makes new photos,
without albums or edits.
**Purge now**, on an entry there or in the folder's dialog, purges at once what could still come back, and a deleted
External folder can then no longer be restored. The history tells what left the Library and why, with the names of the
files and who acted, and keeps each entry for **External folder history (days)**: 90 by default, never shorter than
the window, and 0 keeps the history forever.

**Pause an External folder before you move its directory to another disk**, with **Pause** in its dialog. Files that
go one after another look deleted, and up to 49 photos can leave the Library before Altitude asks, to come back only
once their files are where it looks again. When all files are in their new place, enter the new path under **Edit…**,
if it is another one, and press **Resume**. Do the same before you take a disk out of a pool (Unraid, mergerfs), which
does not tell that one is away.

### A drive that is not always there

A drive that is away when the container starts leaves an empty directory in its place. The External folder is then
unavailable, and keeps every photo with its Preview. But a container keeps what was mounted as it started, so once the
drive is back, run `docker compose restart`.

On a Linux host the container can follow the drive instead. In place of the line above, mount the directory **above**
the drive's mount point, with `rslave`:

```yaml
      - /mnt:/external:ro,rslave
```

A drive at `/mnt/photos` is then at `/external/photos`, and the next scan finds it, within 10 minutes or at once with
**Scan now**. Where Docker says `not a shared or slave mount`, run `sudo mount --make-rshared /` on the host first, at
each boot. `ro` does not cover a drive that is mounted later. Altitude writes nothing to it all the same; mount it
read-only on the host to rule that out.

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

Altitude refuses a path that it can tell overlaps, and before it deletes a file it lists every External folder and
keeps what one of them may have. It cannot keep what the External folder's own path does not show: on a share that
lists an old state or hides files, or on a drive that is away and was never scanned.

So these deletions wait while any External folder cannot be checked, a paused one included, and a deleted one until
its Recovery window ends: its drive is away, its directory is empty or cannot be read, or a directory in it has lost
all its files. They wait for **every Watch folder of the server**. Imports go on, and the Watch folder's card says that
it is keeping imported files, and until when a deleted one holds them up. To end
it, bring the drive back or decide on what is on hold. Deleting the External folder does not end it while it can be
restored: **Purge now** on the entry of its deletion, in **History**, does.

### Network shares

Mount the share on the host, and its mount point into the container as above. As a Docker volume of type `nfs` or
`cifs`, a share whose server is away keeps the container from starting. On Linux, add these options in `/etc/fstab`:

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

Altitude keeps its database in SQLite unless `.env` holds these three lines, with a password of your own:

```sh
COMPOSE_PROFILES=postgres
ALTITUDE_DB_ENGINE=postgres
ALTITUDE_DB_POSTGRES_PASSWORD=choose-a-password
```

The first starts a PostgreSQL container beside Altitude, with a volume of its own, `altitude-app_postgres`, and the
second points Altitude at it. It is best to decide before Setup: the two databases share no data, so switching starts with
an empty one. To take your Libraries along later, follow
[Move between SQLite and PostgreSQL](#move-between-sqlite-and-postgresql).

The password is set when the PostgreSQL volume is first filled. Changing the line afterwards changes what Altitude
sends, not what PostgreSQL expects.

Without a password neither container runs, and `docker compose up -d` does not stop for it: PostgreSQL refuses to
create its database, Altitude's start fails naming `ALTITUDE_DB_POSTGRES_PASSWORD`, and both are started again and
again. `docker compose ps` and `docker compose logs` show it.

## Files that belong to another user

The container runs as user 1000, group 1000. Where the folders of the host belong to another user, as on many NAS
systems, run it as that user in `compose.override.yaml`:

```yaml
services:
  altitude:
    user: "1001:1001"
    volumes:
      - /srv/altitude/data:/data
      - /srv/altitude/models:/models
```

Every folder the server writes to must then be that user's. A Docker volume is created for user 1000, so mount
`/data` and `/models` on folders of the host that the user owns, as here. Where `/data` is a network share, give a
SQLite database a folder of a local disk as `/data/db`, owned by that user too, in place of the `db` volume above.

To read an [External folder](#external-folders), which Altitude never writes to, a group is enough.

## Stopping

`docker compose stop` gives the server 120 seconds to finish: it refuses new requests, lets those under way end,
and imports the files it has already accepted before it closes the database.

- How long the queues get is the Pipeline shutdown timeout Setting, 30 seconds by default. Whatever stops the
  container must allow three times that Setting plus 30 seconds. If you raise the Setting, raise
  `stop_grace_period` in `compose.override.yaml` with it (`stop_grace_period: 300s` under `altitude:`).
- A NAS's container manager, or anything else that stops containers with a timeout of its own, must be given 120
  seconds or more for this one.
- A stop cut short loses nothing already imported. The uploaded files it cut off are listed as failed in the Import
  history at the next start, to upload again; a Watch folder reads its files again.

## Without a route to the internet

The first start downloads the model files from GitHub and Hugging Face. A server that cannot reach them does not
start, and its log (`docker compose logs altitude`) lists each missing file with its URL, size and SHA-256. Download
the eight files on another machine ([Models](README.md#models) lists them), put them in a folder named `v1`, and mount that
folder's parent as `/models`:

```sh
sudo mkdir -p /srv/altitude/models/v1
# copy the eight files into /srv/altitude/models/v1, then:
sudo chown -R 1000:1000 /srv/altitude/models
```

```yaml
services:
  altitude:
    volumes:
      - /srv/altitude/models:/models
```

Building the image needs the internet as well. Build it with `docker compose build` on a connected machine of the
server's architecture, and move it: `docker save -o altitude.tar altitude:local` there, `docker load -i altitude.tar`
on the server.

## HTTPS

To sign in from another machine without `ALTITUDE_SECURE_COOKIES=false`, put a reverse proxy that serves HTTPS in
front of Altitude. `compose.yaml` holds none. With [Caddy](https://caddyserver.com) on the same machine, this is the
whole `Caddyfile`:

```
altitude.example.com {
	reverse_proxy 127.0.0.1:8080
}
```

Caddy gets a certificate for a public name by itself. For a name only your network knows, add a line `tls internal`
inside the braces: Caddy then signs the certificate itself, and each device must trust Caddy's root certificate.

So that only the proxy reaches port 8080, publish it on the machine's loopback address alone, in `.env`:

```sh
ALTITUDE_PUBLISH_PORT=127.0.0.1:8080
```

Any other proxy must do four things, which Caddy does unasked:

- Pass the `Host` header on as the browser sent it. Otherwise the Import page's live status is refused.
- Let WebSocket connections through, which carry that live status.
- Take a request body of any size: an upload is one request per file, however large the file.
- Talk HTTP/1.1 to Altitude. Over HTTP/1.0 an export that fails midway looks like a finished download, as that protocol
  cannot tell the two apart.

Traefik does all four unasked, but its entry point's read timeout (`respondingTimeouts.readTimeout`) must allow the
longest upload. nginx needs all four set: `proxy_set_header Host $http_host`, the `Upgrade` and `Connection` headers of
its WebSocket proxying, `client_max_body_size 0` (it refuses a body over 1 MB otherwise), and `proxy_http_version 1.1`,
which is its default only since version 1.29.7.
