---
title: Trash, purge and Undo
group: Export and remove items
guests: false
---

Items that you remove go to the Trash first, and you can get them back from there. To purge an item is to delete it from
the Trash. **What is purged is gone for good, and Undo does not bring it back.**

![The Trash with its header and photos.](trash-overview "1240x960")

Click **Trash** in the bar at the top to open it. It holds what everyone has removed from this Library. Guests do not
see it.

## If you made a mistake

Try these in order:

1. Click **Undo** in the message at the bottom, or press {undo-change} while you see it.
2. If the message is gone, [use History](#undo-a-change). You have about an hour.
3. If items are missing, look in the Trash and [restore them](#restore-items). This works until somebody purges them.
4. If a saved edit was wrong, [go back to an older version](10-versions.md#go-back-to-an-older-version).
5. If the items were purged, look for the files outside Altitude, such as on your computer, your camera or in a Watch
   folder, and [upload them](03-import.md) again. They become new items, without their albums and edits.
6. If you have no other copy, ask an Admin at once about [a backup](26-backups.md#get-a-few-purged-photos-back) from
   before the purge. There may be none, and it may not hold your files. A backup brings back everything as it was then,
   not single photos.

## What you can take back

| What you did | Take it back with | For how long |
|---|---|---|
| Moved items to the Trash | Undo or **Restore** | Undo for about an hour. **Restore** until they are purged |
| Deleted a folder | Undo, or **Restore** its items. Empty folders come back only with Undo | The same |
| Made another change that [Undo covers](#undo-a-change) | Undo | About an hour |
| Saved an edit of a photo | [Versions](10-versions.md) | As long as the photo has its older versions |
| Purged items or emptied the Trash | **Nothing** | **Gone for good** |

## Move items to the Trash

`needs: Recycle or CurateOwn or CurateAll`

1. [Select the items](14-select.md#select-items).
2. Click **Trash** above the grid, or drag the items onto **Trash** in the bar at the top.

Nobody sees them in Browse, albums or searches any more. If you select a [stack](13-stacks.md), the hidden items go too.

The Permission Trash covers items that are out of Triage. For items in Triage, you need Curate all, or Curate own if you
imported them. The same goes for **Restore**. To move items that are in Triage to the Trash from Browse, you need the
Permission Trash too.

## Restore items

`needs: Recycle or CurateOwn or CurateAll`

1. Click **Trash** in the bar at the top.
2. Hold <kbd>Shift</kbd> and click the items, or click **All**.
3. Click **Restore** above the grid, and again to confirm.

They go back to their folder, and to their albums and their Location if those still exist. Items that were in
[Triage](11-triage.md) are in Triage again. If the folder was deleted, it comes back too.

An item stays in the Trash if the same file has been imported again since. The Library then has it already.

## Purge items

`needs: Purge`

**This deletes the photos and videos for good.** Altitude deletes each file with all its versions, and what was noted
about it. Nobody can bring it back from inside Altitude, not even an Admin. Only a backup may still have it.

To purge some items:

1. Click **Trash** in the bar at the top.
2. Hold <kbd>Shift</kbd> and click the items.
3. Click **Purge** above the grid.
4. Check the number of items, then click **Delete**.

To purge everything, click **Empty Trash**, then **Delete everything permanently**. **This includes what others moved to
the Trash.**

Nothing leaves the Trash by itself. Items stay there, and take up space, until somebody purges them.

To keep a copy of an item in the Trash, restore it and [export it](20-export.md) first. You cannot download it from the
Trash.

## Undo a change

Undo takes back a change for everyone. It covers:

- moving items to a folder, to the Trash or out of Triage
- adding items to an album or a Location, and taking them out
- [setting](14-select.md#set-the-date) or [shifting](14-select.md#correct-wrong-dates) dates
- changing the Custom fields of selected items
- taking one item out of a stack
- moving a folder, and deleting a folder, an album or a Location
- what you decided in [Curation](12-curation.md#take-back-a-choice) or on the
  [Duplicates page](12-duplicates.md#take-back-a-choice)

If the message with **Undo** is gone:

1. Click **Settings** in the bar at the top, then **History** with the label **User**.
2. Click the change, then **Undo**.

This works for about an hour, or until the server restarts. You need the same Permission as for the change. An Admin can
also undo [what others did](27-history.md#see-what-everyone-changed), in **History** with the label **Library**.

Undo skips items that someone has changed since. The message shows how many it skipped.

## What Undo never covers

**These delete something for good:**

- purging items and emptying the Trash
- [deleting a version](10-versions.md#delete-the-latest-version)
- [deleting a Custom field or a Preset](19-custom-fields.md#change-or-delete-a-field), with its values
- [deleting a whole Library](24-libraries.md#delete-a-library), which only an Admin can do

Undo does not cover these either. At best, you can put them right by hand:

- [merging](18-people.md#put-two-people-together) or [discarding](18-people.md#hide-or-discard-a-person) people
- unstacking a whole [stack](13-stacks.md#take-a-stack-apart)
- changing a name
- [filling in a Custom field](19-custom-fields.md#fill-in-a-field-for-one-item) in the Detail panel
- [turning Triage off](24-libraries.md#before-you-turn-triage-off), which moves all its items out

## Watch folders and External folders

**Watch folders**: with **Delete imported files** on, the files in the
[Watch folder](04-watch-folders.md#what-happens-to-the-original-files) are deleted once they are imported. The Library
then has the only copy, so a purge deletes the last one. With it off, a purge does not touch the files in the Watch
folder.

**External folders**: you cannot move their items to the Trash, and Altitude never deletes their files. If a file goes
missing, its item can leave the Library without going to the Trash. An Admin can
[get it back](05-external-folders.md#get-lost-items-back) for 30 days or longer. After that it is purged by itself, with
its albums and names, but no file is deleted.

## Related pages

- [Select items and act on many at once](14-select.md) explains more ways to select and drag.
- [Folders](15-folders.md#delete-a-folder) explains what happens to the items of a deleted folder.
