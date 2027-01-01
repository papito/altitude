---
title: Watch folders
group: Add photos and videos
guests: false
needs: Admin
---

A Watch folder is a folder on the server that Altitude checks for new photos and videos, to import them without an
upload. Use one where new files keep arriving, such as the folder that a camera or a phone sends its photos to.

![A Watch folder's card on the Import page.](watch-folder-card "472x167")

Everyone who can import sees these cards on the **Import** page. Only an Admin can add or change a Watch folder.

## Add a Watch folder

1. Click **Import** in the bar at the top, then **Add Watch folder**.
2. Type a name, and the folder's **Path on the server**. This is a path on the computer that Altitude runs on, which may
   not be yours. With Docker, the server needs
   [access to the folder](https://github.com/renegade-otter/altitude/blob/trunk/README-DOCKER.md#watch-folders) first.
3. To skip Triage, turn on **Keep folder structure** and choose a **Destination folder**. The subfolders are made again
   inside it.
4. Decide on **Delete imported files**. Read [the next section](#what-happens-to-the-original-files) first.
5. Click **Save**, or **Save and delete imported files**.

Altitude checks the folder [every few minutes](25-defaults.md#settings-you-may-want-to-change), and its subfolders too.
To check at once, click **Scan now** on the card. A new file is usually imported by the second check, as Altitude first
makes sure that it is complete.

You own the items that your Watch folder imports.

## What happens to the original files

**With Delete imported files off**, Altitude copies the files and never changes or deletes them.

**With Delete imported files on**, Altitude deletes files from the Watch folder for good. They do not go to the Trash.

![The dialog that adds a Watch folder, with the warning about deleted files.](watch-folder-delete-files "562x717")

| Altitude deletes | Altitude keeps |
|---|---|
| Files that it has imported | Files that it cannot read as a photo or video |
| Files that the Library already has | Files that failed to import |
| Subfolders that this leaves empty | Files that may belong to an [External folder](05-external-folders.md) |

The Library then has the only copy. If you [purge](21-trash.md#purge-items) such an item, the photo or video is gone.

## Pause, change or remove a Watch folder

Click **⋯** on its card:

- **Pause** stops the checks, and **Resume** starts them again.
- **Retry failed** tries the failed files again at the next check.
- **Edit…** changes the name, the path and the other choices.
- **Remove…** ends the checks for good. The files still in the folder and the items in the Library stay.

## Good to know

- If you turn on **Delete imported files** later, Altitude also deletes the files that it imported before.
- If the server has an External folder, deletions come later than the import. Altitude waits to delete imported files
  while it can’t check an External folder, for example when its drive is disconnected. The card then says that it
  keeps files.

## Related pages

- [External folders](05-external-folders.md) show files where they are, without a copy.
- [Import and upload](03-import.md) explains **Import history**, which also lists what a Watch folder imported.
