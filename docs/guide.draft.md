# Altitude: First Time Guide (draft)

> Draft. Written for the person who sets Altitude up: an Admin, who can do everything described here. Someone invited
> later sees only what their permissions allow, and a Guest can only look.

Altitude keeps your photos and videos in one place and helps you find them again. This guide walks through a first
session: get your photos in, sort them, then find them. "Photos" below means videos too, unless a section says
otherwise.

The first six sections are the core. The last four can wait until you need them.

| # | Section | In one line |
|---|---|---|
| 1 | [Create your Library](#1-create-your-library) | Name it, make your account, and you are in. |
| 2 | [Bring your photos in](#2-bring-your-photos-in) | Drop files or a whole folder onto the Import page. |
| 3 | [Sort new arrivals in Triage](#3-sort-new-arrivals-in-triage) | New photos wait in Triage until you move them into the Library. |
| 4 | [Put names to faces](#4-put-names-to-faces) | Altitude finds the faces, you name the people. |
| 5 | [Browse your Library](#5-browse-your-library) | Folders, albums, People and Locations, on a grid or a map. |
| 6 | [Find anything](#6-find-anything) | Search by name, or describe what the photo shows. |
| 7 | [Keep the best shot](#7-keep-the-best-shot) | Compare near-identical photos and move the rest to Trash. |
| 8 | [Edit without worry](#8-edit-without-worry) | Crop and adjust; the original is never changed. |
| 9 | [Put photos on the map with Locations](#9-put-photos-on-the-map-with-locations) | Drop a pin, name it, add photos. |
| 10 | [Nothing is lost by accident](#10-nothing-is-lost-by-accident) | Photos moved to Trash wait there. |

## 1. Create your Library

A Library is one self-contained collection, with its own folders, albums, People, Locations, Triage and Trash. Nothing
crosses from one Library to another, so family photos and client work can live apart.

1. Open Altitude for the first time. It shows the setup screen.
2. Give the Library a name. "Personal" is filled in for you.
3. Enter your name, a username, an email address and a password. This account is the Admin.
4. Press **Take Off**.

Good to know:

- You can add more Libraries later: open the Library menu (the Library's name at the top, beside Browse) and choose
  **New library…**.
- You work in one Library at a time and switch between them from the same menu.

## 2. Bring your photos in

Everything starts on the **Import** page, in the bar at the top.

1. To add loose files, drop them on **File upload**, or press **Choose files**.
2. To add a whole folder with everything inside it, drop it on **Folder upload**, or press **Choose folder**.
3. Keep the page open until the upload ends. The **Import history** beside it shows the progress of each Import, file
   by file.

Good to know:

- New photos land in Triage unless you say otherwise. To skip it, switch **To Triage** to **Skip Triage** (files) or
  **Keep folder structure** (folders) and choose the folder they go into.
- A file you already have is not added twice. The history marks it "already in the Library".
- An Admin can also set up a **Watch folder** on the server, which Altitude checks for new files by itself.

### Photos that stay where they are

Photos on a drive of the server, such as a NAS, need not be copied. An Admin can show a whole directory as an **External
folder**:

1. In Browse, under **Folders**, press **Add External folder**.
2. Enter the path of the directory on the server. The name is filled in for you; change it if you like. Under Docker the
   directory must be [mounted into the container](../README-DOCKER.md#external-folders) first, and the path is the one in
   there.
3. Press **Save**. The folder fills as Altitude reads the files. An eye on its icon tells it from the others.

Altitude only reads these files. It never changes, moves or deletes one, so you cannot move them or move them to Trash here either. You
can put them in albums, name the people and edit them as any other photo. If you move a mix of photos, or move it to Trash, the ones from
the drive stay where they are, and Altitude tells you how many.

Each of these photos has the same eye in its corner, wherever you see it. The eye is crossed out while Altitude cannot get at
the file.

- New photos in the directory show here within a minute or so. On some network drives it takes a few minutes, since Altitude
  is not told of changes there and only looks every now and then. To have it look at once, an Admin opens the **⋯** menu of
  the folder and chooses **Scan now**.
- Move or rename files within the directory as you like. Altitude follows them.
- A photo whose file you delete, or move out of the directory, leaves the Library after a while. It can come back for 30 days,
  or as many as an Admin sets in Settings (**External folder recovery window (days)**): once the file is anywhere in the
  directory again, renamed or with its tags rewritten but not both, the photo is back with its albums, Locations, people and
  edits. After that it is gone for good, though not while the drive is away.
- To move the whole directory to another drive, an Admin first presses **Pause**, under **External folder…** in the **⋯**
  menu. Once everything is in the new place they enter the new path under **Edit…** and press **Resume**. Otherwise Altitude
  may take the files that go first for deleted, and their photos leave the Library until the new path is entered.
- "(unavailable)" after the name means that the directory cannot be read, as when a drive is unplugged. Nothing is lost: plug it
  in again. Meanwhile you still see the photos, smaller, with a note that the original is unavailable. You cannot edit one
  then, or play a video. Once the drive is back, open the photo again. An empty directory is "(unavailable)" too while photos
  that left it can still come back: if you emptied it on purpose, an Admin purges them with **Purge now** in its history
  (below).
- "(on hold)" means that many files are gone at once, or that Altitude cannot tell whether they are gone. It removes nothing
  until an Admin says so. They choose **External folder…** in the **⋯** menu to see which files, and why.
- **Delete…** in the same menu takes the folder and its photos out of the Library at once, and leaves the files on the drive. It
  is an Admin's too: for anybody else the menu has only **Search here**. For the same 30 days the folder can come back as it
  was, photos included: an Admin chooses **External folder history** in the **⋯** menu of the top folder, and presses
  **Restore** on its deletion. If another External folder has its path by then, or another folder its name, change that
  one first. As long as it can come back, no Watch folder deletes what it imports while its drive is away; **Purge now**
  on its deletion ends that, and the folder can no longer come back.
- **History**, in an External folder's **⋯** menu and under **External folder…**, tells an Admin what became of that folder
  and its files, and why, or with **All** of every External folder, as **External folder history** in the top folder's
  **⋯** menu does. **Changes** and **Dates** narrow it to some kinds of change and to some days. With **Purge now** there,
  photos that could still come back are gone for good at once; their files stay. History goes back 90 days, or as many
  as **External folder history (days)** in Settings says.
- Altitude keeps no copy of these files. Back them up yourself, beside Altitude's own data.
- A **Watch folder** that deletes what it imports must not lead to the same files by another path. The
  [setup guide](../README-DOCKER.md#a-watch-folder-that-deletes) says what to avoid.

## 3. Sort new arrivals in Triage

Triage holds the photos you have imported and not yet sorted. Think of it as the desk where new photos sit until you
have filed them.

1. Open **Triage** at the top. The number beside it is how many photos are waiting.
2. Read the sentence above the photos. It counts what is still missing: photos with no folder, with no Location, with
   unknown people, or with no Date Taken. Click a count to see just those photos.
3. Fill in what you care about. Drag photos onto a folder or a Location in the explorer (the panel beside your photos),
   and name the people Altitude found.
4. Press **Move all 120 out of Triage** to file everything, or pick some photos first and press
   **Move 12 selected out of Triage**.

Good to know:

- The to-dos are reminders, not rules. You can move a photo out of Triage with any of them open.
- Moving out of Triage is for good: nothing puts a photo back. One with no folder lands in the top folder.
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
filter you fill in must hold, so "dog on a beach" with a person and a year finds exactly that.

Good to know:

- In the quick search, put a phrase in quotes, start a word with `-` to leave it out, and write `OR` between two words
  to accept either.
- A Describe search ends with a group called **Weaker matches**. If what you want is not above it, look there before
  rewording.
- Describe looks at still images only, not videos. No search looks in the Trash.
- Each filter of a search shows above the results as a chip. Click a chip to remove it, or **Edit** to change the
  search.

## 7. Keep the best shot

When you take five photos of the same moment, Altitude notices. It calls them a Sequence, and Curation is where you
keep the good ones and move the rest to Trash.

1. Open **Triage**. If Altitude found any Sequences, a button reads **Curate all 3 sequences**. Press it.
2. Two photos show side by side. The list beside them sets apart the frames with a problem: **Poor faces**, **Blurry**,
   **Too dark** or **Too bright**.
3. Use the arrow keys to move through the frames. Press **1** to keep the left photo or **2** to keep the right one.
4. Press **Enter**. Altitude keeps your picks, moves the others to Trash and goes on to the next Sequence.

Good to know:

- Want them all? Press **A** for **Keep all**. Changed your mind? Press **Z** to undo.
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
4. Select some photos, press **Move to…** and choose **Location**, or drag them onto the Location.

Good to know:

- Press **Map** above the photos to see them on a map. A photo that carries its own position from the camera shows
  where it was taken. One that does not shows at the pin of its Location.
- A pin with a number stands for several photos. Click it to zoom in.
- **Add category** groups Locations under one heading, such as a country over its cities.

## 10. Nothing is lost by accident

Removing a photo takes two steps, and only the second is final.

1. Select photos and press **Move to Trash**. They move to the **Trash**, at the top.
2. Open the Trash to see them. Select any you want back and press **Restore**.
3. To delete for good, select photos there and press **Purge**. **Empty Trash** empties the whole Trash.

Good to know:

- Purge cannot be undone. Altitude asks before it deletes anything permanently.
- A photo moved to Trash leaves its albums and Locations, and restoring it does not put it back in them.

## Selecting photos

Several sections above start with "select some photos". There are three ways:

- Click a photo's check mark, or hold Shift and click the photo. A plain click opens it instead.
- Drag a rectangle across the grid to pick every photo it touches.
- Press **Select all**, beside the total, or Ctrl+A (Cmd+A on a Mac). This selects everything the results hold, the
  photos you have not scrolled to included, and Altitude asks you to confirm before it acts on that many.

Once photos are selected, the buttons for them appear above the grid. **Move to Trash** sends them to the Trash. **Move to…**
opens a menu of the places they can go:

- **Folder** shows your folders. Choose one by its name and press **Move**. A click on a folder's icon shows the folders
  inside it. The folders you last moved photos into are at the top, under **Recent**. To find another folder quickly,
  type part of its name in **Filter folders**, above the list. To move the photos to a folder you do not have yet,
  choose where it should go, press **New folder**, type its name and press **Move**.
- **Location** and **Album** add the photos to a Location or an album, and the photos stay in their folder.

You can also drag one of the selected photos onto a folder, an album or a Location, and the whole selection goes with
it.
