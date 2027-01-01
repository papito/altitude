---
title: Libraries, Features and Overrides
group: Run Altitude
guests: false
needs: Admin
---

Each Library can have its own set of Features and its own Settings. Use this page to leave out what a Library does not
need, or to rename or delete a Library.

![The Library Features page.](library-features "1240x960")

[Your first Library](02-first-library.md#make-another-library) explains how to make a new one.

## Turn a Feature on or off

1. Open the Library.
2. Click **Settings** in the bar at the top, then **Features** with the label **Library**.
3. Check or clear the Feature, and click **Save**.

This changes the Library for everyone who uses it. **Turning off Triage moves all its items out.**
Turning off other Features hides their contents.

| Feature | While it is off | When it is on again |
|---|---|---|
| Triage | **All its items have moved out for good.** New ones skip it | Triage starts empty |
| Folders | They are hidden, and the items stay in them | They are back |
| Albums | They are hidden | They are back |
| Locations | They are hidden. The map shows only items whose files hold a place | They are back |
| People | They are hidden. Altitude looks for no faces in new items | They are back, and it finds the faces it missed |

## Before you turn Triage off

- **Guests see the items at once**, also those that nobody has checked yet.
- Items without a folder go to the top folder, **/**.
- [Curation](12-curation.md) goes away too, as it works only in Triage.
- Altitude stops looking for [duplicates](12-duplicates.md), and hides those it found.
- **You cannot undo this.** The page says how many items will move before you save. If you want to check them first, do
  that in [Triage](11-triage.md).

## Before you turn Folders off

[Watch folders](04-watch-folders.md) and [External folders](05-external-folders.md) go on working. But you cannot manage
the External folders until Folders is on again. If one is on hold, decide about it first. Also get back any lost items
that you need, as [their days](05-external-folders.md#get-lost-items-back) run on.

## Change a Setting for one Library

A Library follows the [System Defaults](25-defaults.md). An Override is its own value instead.

1. Open the Library.
2. Click **Settings** in the bar at the top, then **Overrides** with the label **Library**.
3. Change the value, and click **Save**. The Setting is now marked **Overridden**.

To follow the Default again, click **Revert to default**, then **Save**. To find the Overrides, check **Show only
overridden**.

## Rename a Library

1. Click **Settings** in the bar at the top, then **Libraries** with the label **System**.
2. Click **Rename…** beside the Library, type the name and click **Rename**.

## Delete a Library

**You cannot undo this.** There is no Trash for a Library.

| Gone for good | Stays |
|---|---|
| All its photos and videos, with their versions, also in Triage and the Trash | The files in its External folders |
| Its folders, albums, Locations, people and Custom fields | The files that are still in its Watch folders |
| Its Overrides and its history | Backups made before, until Altitude deletes them as old ones |

If a Watch folder had **Delete imported files** on, its files are already gone, and the Library has the last copy.

1. [Make a backup](26-backups.md#make-a-backup), unless you are sure that nobody needs the Library any more. **A backup
   does not hold the files of a Library whose Storage is not This server.** The Backup page names these Libraries. Copy
   the Library's bucket first, or [export](20-export.md) its items.
2. Click **Settings** in the bar at the top, then **Libraries** with the label **System**.
3. Click **Delete…** beside the Library.
4. Type its name, and click **Delete**.

After that, only a backup, or your own copy, still has the Library. Altitude
[deletes old backups by itself](26-backups.md#how-long-a-backup-lasts). To keep the Library for longer, copy the whole
backup folder to another place.

You cannot delete the only Library.

## Related pages

- [Accounts and Permissions](23-accounts.md) explains who can open a Library.
