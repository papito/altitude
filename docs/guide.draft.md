# Altitude: First Time Guide (draft)

> Draft. Written for the person who sets Altitude up: an Admin, who can do everything described here. Someone invited
> later sees only what their permissions allow, and a Guest can only look and download copies.

Altitude keeps your photos and videos in one place and helps you find them again. This guide walks through a first
session: get your photos in, sort them, then find them. "Photos" below means videos too, unless a section says
otherwise.

## 1. Create your Library

A Library is one self-contained collection, with its own folders, albums, People, Locations, Triage and Trash. Nothing
crosses from one Library to another, so family photos and client work can live apart.

1. Open Altitude for the first time. It shows the setup screen.
2. Give the Library a name. "Personal" is filled in for you.
3. Enter your name, username and email address, then enter and confirm your password. This creates the Admin account.
4. Press **Take Off**.

Good to know:

- You can add more Libraries later: open the Library menu (the Library's name at the top, beside Browse) and choose
  **New library…**.
- Triage, Folders, Albums, Locations and People are Features that a Library can do without. All are on in your first
  Library. You choose them for each new one, and an Admin can change them later in **Settings**.
- A Feature that you turn off is nowhere in the Library, and comes back with everything in it when you turn it on again.
  Triage is the exception: turning it off moves everything in it into your Library for good.
- You work in one Library at a time and switch between them from the same menu.
- Set up backups before you rely on Altitude: open **Settings**, choose **Backup**, and enter a directory on another disk.
  The [Docker](../README-DOCKER.md#back-up) and [native jar](../README-NATIVE.md#back-up) guides show how, and how to
  restore a Backup.

## 2. Bring your photos in

Everything starts on the **Import** page, in the bar at the top.

1. To add loose files, drop them on **File upload**, or press **Choose files**.
2. To add a whole folder with everything inside it, drop it on **Folder upload**, or press **Choose folder**.
3. Keep the page open until the upload ends. The **Import history** beside it shows the progress of each Import, file
   by file.

Good to know:

- New photos land in Triage unless you say otherwise. To skip it, switch **To Triage** to **Skip Triage** (files) or
  **Keep folder structure** (folders) and choose the folder they go into. With Triage off they go straight into the
  Library. With Folders off there is nothing to choose.
- A file you already have is not added twice. The history marks it as already in the Library.
- An Admin can also set up a **Watch folder** on the server, which Altitude checks for new files by itself.

### Photos that stay where they are

Use an **External folder** for photos that should stay on a drive the server can read, such as a mounted NAS share.

1. In Browse, under **Folders**, press **Add External folder**.
2. Enter the directory path as the server sees it. If you run Altitude in Docker, [mount the directory into the
   container](../README-DOCKER.md#external-folders) first and use the path inside the container.
3. Press **Save**. An eye marks the folder and its photos. Open **⋯** and choose **Scan now** to check for changes
   immediately.

Altitude reads the originals in place. Back up the directory separately from Altitude's data. You can edit an asset
or add it to an album or Location. To move or remove the source file, work on the drive. If an operation also includes
uploaded photos, Altitude reports how many External assets it skipped.

- **Unavailable** means Altitude cannot currently verify the directory. You can browse previews while the originals are
  unavailable. Reconnect the drive before editing a photo or playing a video.
- **On hold** means Altitude needs to verify missing or changed files before removing assets. Open **⋯**
  and choose **External folder…** to see what needs attention.
- If you remove a file by mistake, return it to the same External folder within its **Recovery window**,
  30 days by default. Keep its original name if you rewrote its tags.
- To move the whole directory, **Pause** first in the **External folder…** dialog. After the move, use **Edit…**
  to update the path, then **Resume**.
- **Delete…** removes the External folder from the Library and leaves the files on the drive. The top folder's
  **⋯** menu opens **External folder history**, where you can **Restore** a deleted folder during its Recovery
  window or **Purge now** to end recovery.

See the [Docker](../README-DOCKER.md#external-folders) or [native jar](../README-NATIVE.md#external-folders) guide
for storage setup and recovery details. Keep Watch folders that delete imported files away from External originals,
including when the same drive is mounted under another path.

## 3. Sort new arrivals in Triage

Triage holds the photos you have imported and not yet sorted. Think of it as the desk where new photos sit until you
have filed them.

1. Open **Triage** at the top. The number beside it is how many photos are waiting.
2. Read the sentence above the photos. It counts what is still missing: photos with no folder, with no Location, with
   unknown people, or with no Date Taken. Click a count to see just those photos.
3. Fill in what you care about. Drag photos onto a folder or a Location in the explorer (the panel beside your photos),
   and name the people Altitude found.
4. Press **Move all … out of Triage** and confirm to file the current results. For a subset, pick the photos first
   and press **Move … selected out of Triage**.

Good to know:

- The to-dos are reminders, not rules. You can move a photo out of Triage with any of them open.
- A photo with no folder lands in the top folder when it moves out of Triage.
- Moved photos out of Triage by mistake? Press **Undo** on the message before it goes away. After that, you cannot put them
  back in Triage.
- Triaged photos also show in Browse. To hide them there, open **⚙ View** and turn off **Show triaged items**.

## 4. Put names to faces

Altitude finds faces as photos come in and gathers each person's photos together. Your part is the names.

1. Open the **People** tab in the explorer. Each person shows a face and a count of their photos. People without a
   name are called "Unknown 1", "Unknown 2" and so on.
2. Click a person to see their photos.
3. Click the name above the photos and type the real one.
4. If the same person appears twice, drag one onto the other and press **Merge**.

Good to know:

- The list starts with **Matched** people: those who are named, or who appear in at least three photos. Turn on
  **Unmatched** to see the rest.
- **Duplicate Split View** shows the list twice, which makes dragging one person onto another easier in a long list.
- Someone you would rather not see in the list? Open them and press **Hide**. Their photos stay.
- A face on the wrong person? Open the photo, press **M** for the Detail panel, select the face under People and
  press **Change** or **Remove**.

## 5. Browse your Library

**Browse** is the home view. The explorer has four tabs, and a click on anything in them shows its photos.

- **Folders**: where a photo lives. A photo is in one folder. Press **Add folder** to make one, or **Add multiple** there
  to make up to five at once, and use a folder's **⋯** menu to add folders inside it, or to rename or delete it.
- **Albums**: sets you put together. A photo can be in any number of albums without leaving its folder.
- **People**: everyone Altitude found (section 4).
- **Locations**: the places you have pinned on the map (section 9).

Above the photos:

- **Grid** and **Map** switch between a grid of photos and a map of where they are.
- **Group** arranges the grid by day or by Location. **Sort** sets the order.
- **⚙ View** chooses which details show under each photo, such as the file name, the folder it is in or the date.

Click a photo to open it at full size. The arrow keys step to the previous and next photo, **M** opens its details,
and **F** goes fullscreen.

Good to know:

- To file photos, select them and drag them onto a folder, an album or a Location. See
  [Selecting photos](#selecting-photos).
- The explorer can sit on any side of the window. Use the small menu at the end of its tabs.

## 6. Find anything

There are two ways to search, and they can be combined.

**By name.** Type into the quick search at the top and press Enter. It finds photos by the names of people,
Locations, folders and albums, and by file name. A word matches the start of a name, so "ann" finds Anna.

**By what the photo shows.** Press the sliders button beside the quick search to open the Advanced search, and write
in **Describe** what you are looking for, such as "woman in a park". Altitude finds the photos that look like it, the
most alike first.

The Advanced search also narrows by **Folder**, **People**, **Locations**, **Date Taken** and **Date Imported**. Every
filter applies to the results. For example, choose a Person and a year to narrow a Describe search for "dog on a beach".

Good to know:

- In the quick search, put a phrase in quotes, start a word with `-` to leave it out, and write `OR` between two words
  to accept either.
- When **Weaker matches** appears, check that group before rewording your description.
- Describe looks at still images only, not videos. No search looks in the Trash.
- Each filter of a search shows above the results as a chip. Click a chip to remove it, or **Edit** to change the
  search.

## 7. Keep the best shot

When you take five photos of the same moment, Altitude notices. It calls them a Sequence, and Curation is where you
keep the good ones and move the rest to Trash.

1. Open **Triage**. If Altitude found any Sequences, a button reads **Curate all 3 sequences**. Press it.
2. Two photos show side by side. The list beside them sets apart the frames with a problem: **Poor faces**, **Eyes closed**,
   **Blurry**, **Too dark** or **Too bright**.
3. Use the arrow keys to move through the frames. Press **1** to toggle a Pick on the left photo or **2** for the right.
4. With your Picks marked, press **Enter** to keep them, move the other frames to Trash and open the next Sequence.
   After the last one, Curation closes and you are back in Triage.

Good to know:

- Want them all? Press **A** for **Keep all**. Changed your mind? Press **Z** to undo. If Curation has already
  closed, press **Undo** in the message that appears.
- Want them all, but only one in your way? Focus the best shot and press **S** for **Stack**. Your Library then shows that
  shot alone, with the number of shots behind it. Open it and press **S** to step through the others.
- Click a face in the strip under the photos to zoom both photos to that person. Press **L** for a magnified look at
  the detail under the pointer.
- You can compare any photos you like in Triage: pick two or more in its grid and press **Curate Selected**.
- Frames moved to Trash are not gone yet (section 10).

## 8. Edit without worry

You can crop, straighten and adjust a photo without ever touching the file you imported. Altitude keeps your changes
beside the original and shows the result.

1. Open a photo and press **E**, or the Edit button above it.
2. Work through the sections you need: **Crop & rotate**, **Light**, **Color** and **Effects**.
3. Press **Done** to save, or **Cancel** to drop the changes.

Good to know:

- Hold **\\** at any time to see the original, and let go to see your edit again.
- **Undo** and **Redo** step through your changes while the panel is open. Double-click a slider's name to reset it.
- For a tilted horizon, use **Level (draw line)** and draw along something that should be level.
- **Revert to original** takes every change off.
- Editing is for still images, not videos.

## 9. Put photos on the map with Locations

A Location is a place you name and pin on a map: a home, a beach, a venue. Any number of photos can be added to it.

1. Open the **Locations** tab in the explorer and press **Add location**.
2. Give it a name and click the map where it is. That places its pin.
3. Press **Add**.
4. Select some photos, open the **Actions** menu and choose **Move to location**, or drag them onto the Location.

Good to know:

- Press **Map** above the photos to see them on a map. A photo that carries its own position from the camera shows
  where it was taken. One that does not shows at the pin of its Location.
- A pin with a number stands for several photos. Click it to zoom in.
- **Add category** groups Locations under one heading, such as a country over its cities.

## 10. Restore or purge photos

Removing a photo takes two steps, and only the second is final.

1. Select photos and press **Trash**. They move to the **Trash**, at the top.
2. Open the Trash to see them. Select any you want back and press **Restore**.
3. To delete for good, select photos there and press **Purge**. **Empty Trash** empties the whole Trash.

Good to know:

- Purge cannot be undone. Altitude asks before it deletes anything permanently.
- A photo in the Trash is out of its albums and Locations. Restoring it, or moving it out of the Trash to a folder,
  puts it back in those that still exist.

## 11. Download copies of your photos

An Export gives you copies of your photos to keep or to share. Nothing in your Library changes.

1. Select some photos and choose **Export** in the **Tools** menu. For a whole folder, with every folder inside it, open
   its **⋯** menu and choose **Export**.
2. Choose **Export files** to get all the files together, or **Export tree** to keep them in their folders.
3. Under **Download as**, choose **Separate files** for up to 25 photos, or **Zip** or **Tar** to get one file that
   holds them all. Export tree needs one of these two.
4. Press **Download**.

Good to know:

- An edited photo comes with its edits, at full size. A JPEG usually stays a JPEG, and any other format comes as a PNG.
  Every other photo is an exact copy of the original.
- In an Export tree, photos that are in the top folder itself are in a folder named "root".
- If something went wrong with a photo, the zip or tar has a file named `NOT EXPORTED.txt` that says which one and why.
- A zip or tar is made while it downloads, so your browser cannot say how much is left. If the download breaks off,
  start it again from the beginning.
- In Browse, a folder's Export takes photos that are still in Triage only while **Show triaged items** is on.

## Selecting photos

Several sections above start with "select some photos". There are three ways:

- Click a photo's check mark, or hold Shift and click the photo. A plain click opens it instead.
- Drag from the space between thumbnails to select the photos touched by the rectangle. Hold Shift to start over
  a thumbnail.
- Press **Select all**, beside the total, or Ctrl+A (Cmd+A on a Mac). This selects everything the results hold, the
  photos you have not scrolled to included, and Altitude asks you to confirm before it acts on that many.

Once photos are selected, the buttons for them appear above the grid. **Trash** sends them to the Trash. The
**Actions** menu has the places they can go:

- **Move to folder** shows your folders. Choose one by its name and press **Move**. A click on a folder's icon shows the
  folders inside it. The folders you last moved photos into are at the top, under **Recent**. To find another folder quickly,
  type part of its name in **Filter folders**, above the list. To move the photos to a folder you do not have yet,
  choose where it should go, press **New folder**, type its name and press **Move**.
- **Move to album** and **Move to location** add the photos to an album or a Location, and the photos stay in their folder.

Moved photos to the wrong place or out of Triage, added them to the wrong album or Location, or removed them from one by
mistake? Press **Undo** on the message at the bottom of the page, or Ctrl+Z (Cmd+Z on a Mac), before the message goes
away. Undo also brings back a folder, an album, a Location or a category that you just deleted, and puts back a folder
that you dropped in the wrong place.

If a camera's clock was wrong, select its photos and choose **Shift created date** in the **Tools** menu. Set the right
date and time for the earliest photo, and the dates of all the selected photos shift by the same amount. To get the old
dates back, press **Undo** on the message at the bottom of the page. The original files do not change. **Export**, in the
same menu, downloads copies (section 11).

You can also drag one of the selected photos onto a folder, an album or a Location, and the whole selection goes with
it.
