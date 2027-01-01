---
title: Import and upload
group: Add photos and videos
guests: false
needs: Import
---

Import adds photos and videos to the Library. Use this page to upload them from your computer. The Library gets a copy,
and the files on your computer stay as they are.

![The Import page while files upload.](import-upload-running "1240x960")

## Upload files

1. Click **Import** in the bar at the top.
2. Drop the files into the box under **File upload**, or click **Choose files**.
3. Keep the page open until it says how many files it sent.

The new items go to [Triage](11-triage.md), where they wait until you have sorted them. In a Library without Triage,
they go straight into the Library.

## Upload a folder

Drop the folder into the box under **Folder upload**, or click **Choose folder**. The upload includes files in all
subfolders.

The items go to **Triage** without their folders. To keep the folders, read on.

## Skip Triage and use folders

`needs: Organize` `feature: Folders`

1. Under **File upload**, click **Skip Triage**, or **To a folder** in a Library without Triage. Under **Folder
   upload**, click **Keep folder structure**.
2. Click the box named **into** and choose a [folder](15-folders.md) of the Library.
3. Drop or choose the files or the folder, as before.

With **Keep folder structure**, the subfolders are made again inside the folder that you chose. The uploaded folder's
own name is left out: if you upload "Wedding 2026" into "Family", its subfolder "Ceremony" becomes "Family › Ceremony".

## Check what happened to each file

**Import history** lists the uploads of everyone, the newest first. Click **Files** under an upload to see each file:

- **imported**: it is now in the Library.
- **already in the Library**: the same photo or video is there, perhaps under another name, so it was not added again.
  A smaller or compressed copy is added, and may show up under [Duplicates](12-duplicates.md).
- **unsupported**: Altitude cannot read this kind of file.
- **failed**: something went wrong, and the reason is under the name. Upload the file again.

## Good to know

- If you click **Cancel** or leave the page, the upload stops. Files that were already sent stay in the Library. Your
  browser asks before you leave the page during an upload.
- A file whose copy is in the [Trash](21-trash.md) is imported again, as a new item.

## Related pages

- [Watch folders](04-watch-folders.md) import new files from the server without an upload.
- [External folders](05-external-folders.md) show files on the server without a copy.
