---
title: External folders
group: Add photos and videos
guests: false
needs: Admin
feature: Folders
---

An External folder shows a folder on the server in your Library and leaves the files where they are. Use one for a
collection that has its own place, such as an archive on a network drive. **Altitude never changes, moves or deletes the
files in it.**

![The dialog that adds an External folder.](external-folder-add "562x338")

## Add an External folder

1. Click **Browse** in the bar at the top, then the **Folders** tab.
2. Click **Add External folder**.
3. Type the **Path on the server**. This is a path on the computer that Altitude runs on, which may not be yours. With
   Docker, the server needs
   [access to the folder](https://github.com/renegade-otter/altitude/blob/trunk/README-DOCKER.md#external-folders)
   first.
4. Change the name if you like, and click **Save**.

The folder appears in the list with an eye on its icon. Its items skip Triage. Altitude scans for new files and keeps
existing items when their files move or get renamed. Reload the page to see the changes.

## What you can do with its items

You can search and [export](20-export.md) them, put them in [albums](16-albums.md), give them a
[Location](17-locations.md) and [set their dates](14-select.md#set-the-date). You cannot [edit](09-edit-image.md)
them, move them to another folder or move them to Trash. To take one out of the Library, move its file out of the folder
on the server.

## When files go missing

What happens depends on how many files are gone:

- **A few**: their items leave the Library after a while. You can still
  [get them back](#get-lost-items-back).
- **50 or more, or more than half**: nothing is removed yet, and the External folder is **On hold** until you decide. An
  Admin can [change the number 50](25-defaults.md#settings-you-may-want-to-change).
- **The whole folder**, for example because its drive is away: the External folder is **Unavailable**. Its items stay.

To decide about an External folder on hold:

1. Click **⋯** beside it, then **External folder…** in the menu. The dialog lists the missing files.
2. If the files should be there, put them back or connect the drive again. The hold ends by itself once a check finds
   them all.
3. If they are gone on purpose, click **Remove assets…** and confirm. You can still get the items back for a while.

The dialog may also say that files now show different images. Click **Accept changed files…** to show the new images in
the Library. The items stay in their albums and keep the dates that you set or shifted, but corrections to their faces
are lost.

## Get lost items back

An item whose file went missing can come back for 30 days, or for as long as an Admin
[has chosen](25-defaults.md#settings-you-may-want-to-change).

1. Put the file back into the External folder. It may have another name or be in another subfolder.
2. Click **⋯** beside the External folder, then **Scan now**, or wait for the next check.

The item returns with its albums and its Location. To see what you can get back, and until when, click **⋯**, then
**History**, and open the files of an entry.

After that day the item is purged. If its file returns later, it becomes a new item without albums. **Purge now** in the
history does the same at once. Neither touches a file on the server.

## Move the folder to another place

1. Click **⋯** beside the External folder, then **External folder…** and **Pause**. Otherwise items can leave the
   Library while you move their files.
2. Move the files.
3. Open the same dialog again, click **Edit…**, type the new path and click **Save**.
4. Open the dialog once more and click **Resume**.

The items keep their albums and Locations.

## Delete an External folder

Click **⋯** beside it, then **Delete…** in the menu, and confirm. Its items leave the Library, and the files on the
server stay.

To get it back with its items:

1. Click **⋯** beside **/** at the top of the folder list, then **External folder history**.
2. Find the entry that says the folder was deleted, and click **Restore…** in it. The entry shows the deadline for
   restoring the folder.

Do not add the same path again instead: that makes new items without albums.

## Good to know

- The Library has no copy of the original files, and [a backup of Altitude](26-backups.md#what-a-backup-holds) does not
  include them. Back them up yourself.

## Related pages

- [Watch folders](04-watch-folders.md) copy new files into the Library.
