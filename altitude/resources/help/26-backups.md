---
title: Backups and restore
group: Run Altitude
guests: false
needs: Admin
---

A backup is a copy of your Libraries, accounts and Settings, for the day when a disk fails or something was deleted by
mistake. [Some files are not in it](#what-a-backup-holds). **Altitude makes none until you set it up.**

![The Backup page after a finished backup.](backups "1240x960")

## Set up backups

1. Create the backup folder on a separate drive so a single drive failure can’t destroy both copies. With Docker, the
   server needs
   [access to the folder](https://github.com/renegade-otter/altitude/blob/trunk/README-DOCKER.md#back-up) first.
2. Click **Settings** in the bar at the top, then **Backup** with the label **System**.
3. Under **Directory**, type the path of the folder on the server.
4. Choose a **Format**. **Incremental** saves space, as its backups share their files. Never move or copy one of them
   alone, only the whole folder. **Archive** puts each backup into one file.
5. Under **Automatic backups**, choose **Daily** or **Weekly**, and a time.
6. Click **Save**.

**Limit access to the backup folder.** Anyone who can open it can read the files the backup includes.

## Make a backup

Click **Back up now**. You can go on using Altitude meanwhile. Do this before you install a new version or
[delete a Library](24-libraries.md#delete-a-library). Check first that
[its files are in the backup](#what-a-backup-holds).

## Check that it worked

Look at **Status** at the top of the page:

- **Succeeded** beside **Last backup** with nothing under it means that all is well. Check that the date is recent, too.
- **Failed** comes with the reason. Often the drive is not connected.
- **Original files were missing or damaged** means that Altitude could not read some photos or videos on its own disk.
  The disk may be failing, so look into it soon.

If the last backup failed or found missing files, **Settings** in the bar at the top shows a warning triangle to Admins.
Altitude sends no email.

## What a backup holds

It holds all Libraries:

- photos and videos with their versions, also those in Triage and the Trash
- folders, albums, Locations, people and Custom fields
- accounts with their Permissions, the Settings and the history

**It does not hold these. Copy them yourself:**

- the files in [External folders](05-external-folders.md)
- the files of a Library whose **Storage** is not **This server**. The Backup page names these Libraries
- files in Watch folders that are not imported yet
- the files that Altitude was set up with, such as its config file

The [Docker guide](https://github.com/renegade-otter/altitude/blob/trunk/README-DOCKER.md#your-data-and-what-to-back-up)
says what else to copy.

## How long a backup lasts

Altitude deletes old backups by itself. **Backups to keep** says how many stay. With daily backups and the number 7, a
photo that was purged more than a week ago is no longer in any of them. Backups that you make with **Back up now** count
too. If you want to go back further, keep more.

## Restore a backup

**A restore brings back the whole server as it was then.** You cannot pick one photo or one Library. What was done after
the backup is not in it.

You cannot restore from inside Altitude. It takes an empty server and a command, which these guides explain step by
step:

- [Restore with Docker](https://github.com/renegade-otter/altitude/blob/trunk/README-DOCKER.md#restore-a-backup)
- [Restore without Docker](https://github.com/renegade-otter/altitude/blob/trunk/README-NATIVE.md#restore-a-backup)

Under **Backups** on the page, **Restore commands** shows the command for each backup. Keep the guide and the backup
where you can reach them without Altitude.

After a restore, everyone has to log in again. Watch folders are paused, and there are no backups until you save the
Backup settings again.

## Get a few purged photos back

If everything else is fine, leave your server as it is:

1. Restore the backup into an empty server on another computer.
2. Find the photos there and [export](20-export.md) them.
3. [Upload](03-import.md) them to your own server. They become new items, without their albums and older versions.

Do not do this if the Backup page names Libraries that it leaves out: two servers that use the same files can delete
each other's photos.

## Related pages

- [Trash, purge and Undo](21-trash.md#if-you-made-a-mistake) says what you can get back without a backup.
