# Dialogs

The full text of every dialog in the app, as it reads today, with each permutation spelled out. To change a message's wording, use [MESSAGES.md](MESSAGES.md); this file shows what the app says now, in context.

- `{…}` is filled in at runtime: `{name}`, `{n}` and `{x}` for names and counts, `{path}` for a path on the server, `{date}` for a day in the viewer's date format.
- **Bold** in a message is bold in the app. A `>` quote is the body text, one paragraph for each quoted paragraph.
- Buttons are listed in the order they appear: Cancel first and the main action last (`altitude/views/includes/dialog_actions.scala.html`).
- A dialog that opens as a popover under the control that opened it hides Cancel, since its ×, Escape and a click outside close it. Cancel is listed anyway, as every dialog renders it and only the popover hides it.
- A dialog with nothing to act on has no buttons at all: the × and Escape close it.
- Where optional sentences combine freely, the fullest case is written out, followed by a list of how it changes.

## Contents

- **Batch ops and the dialogs that choose a target**: Batch op confirmation: what every op shares · Move to folder (a drop on a folder) · Recycle assets · Restore assets · Purge assets · Remove from album · Remove from location · Move out of Triage · Move to folder (the Move to menu) · Add to album · Add to location · Move to category · Purge recycle bin
- **Folders, albums, Locations, People and the Edit panel**: Add folder · Rename folder · Delete folder · Add album · Rename album · Delete album · Add location · Add category · Rename location and Rename category · Delete location and Delete category · Rename person · Merge people · Change cover image · Changes not saved (the Edit panel)
- **Accounts, Libraries, Watch folders and View settings**: Add User · Edit account · Set password · Delete account · Your account · Change password · New library · Add Watch folder · Edit Watch folder · Remove Watch folder · View settings
- **External folders**: Add External folder and Edit External folder · External folder · Delete External folder · Remove the assets on a Removal hold · Accept the changed files on a Removal hold · Purge now · Purge now of a deleted External folder · Restore External folder · External folder history

## 1. Batch ops and the dialogs that choose a target

### Batch op confirmation: what every op shares

Source: `altitude/views/htmx/batch_confirm_dialog.scala.html`, `altitude/views/includes/batch_assets.scala.html`, `BatchOp.allOf` and `BatchOp.externalStay` in `altitude/src/altitude/core/util/BatchOp.scala`, titles in `altitude/src/altitude/core/Const.scala`. It opens after Select all, for an op on everything the search matches. Purge and Restore also open it for picked assets, and Move out of Triage opens it with nothing selected.

The body is a single paragraph: the op's sentence for 1 or several assets, then the Exclusions sentence, then the External folders sentence, each only where it applies.

- **Exclusions** (every op but Restore; only after Select all, as picked assets have no Exclusions):
  - 1 excluded: "The 1 you excluded stays as it is."
  - Several: "The {x} you excluded stay as they are."
- **External folders** (Move and Recycle only):
  - 1: "The 1 in an External folder stays as it is."
  - Several: "The {x} in External folders stay as they are."
- **The count on the button** is "1" for one asset, "all {n}" for several, and "{n}" alone for several where External assets stay.
- **Over no asset** the dialog has only the op's "nothing to …" sentence (followed by the External folders sentence, for Move and Recycle) and **no buttons at all**, not even Cancel: the × and Escape close it.

### Move to folder (a drop on a folder)

Source: see "Batch op confirmation: what every op shares". Opens when assets are dropped on a folder in the explorer after Select all.

**Title:** Move to folder

#### 1 asset

> **1 asset** moves to folder **"{name}"**.

**Buttons:** Cancel · Move 1

#### Several assets

> **{n} assets** move to folder **"{name}"**.

**Buttons:** Cancel · Move all {n}

#### Several assets, some excluded, some in External folders (the fullest case)

> **{n} assets** move to folder **"{name}"**. The {x} you excluded stay as they are. The {x} in External folders stay as they are.

**Buttons:** Cancel · Move {n}

#### To the root folder

> **1 asset** moves to the root folder.

> **{n} assets** move to the root folder.

**Buttons:** Cancel · Move 1 / Move all {n} / Move {n}

#### Nothing to move

> There is nothing to move.

With External assets alone:

> There is nothing to move. The 1 in an External folder stays as it is.

> There is nothing to move. The {x} in External folders stay as they are.

**Buttons:** none

#### How it changes

- "folder **"{name}"**" becomes "the root folder" for the root folder.
- The Exclusions and External folders sentences follow in that order, each 1 or several, each only where it applies.
- The button is "Move {n}" (no "all") whenever External assets stay.

### Recycle assets

Source: see "Batch op confirmation: what every op shares". Opens from Recycle after Select all.

**Title:** Recycle assets

#### 1 asset

> **1 asset** goes to the Trash. It leaves its albums and Locations, and a restore does not put it back there.

**Buttons:** Cancel · Recycle 1

#### Several assets

> **{n} assets** go to the Trash. They leave their albums and Locations, and a restore does not put them back there.

**Buttons:** Cancel · Recycle all {n}

#### Several assets, some excluded, some in External folders (the fullest case)

> **{n} assets** go to the Trash. They leave their albums and Locations, and a restore does not put them back there. The {x} you excluded stay as they are. The {x} in External folders stay as they are.

**Buttons:** Cancel · Recycle {n}

#### Nothing to recycle

> There is nothing to recycle.

With External assets alone:

> There is nothing to recycle. The 1 in an External folder stays as it is.

> There is nothing to recycle. The {x} in External folders stay as they are.

**Buttons:** none

#### How it changes

- The Exclusions and External folders sentences follow, each 1 or several, each only where it applies.
- The button is "Recycle {n}" (no "all") whenever External assets stay.

### Restore assets

Source: see "Batch op confirmation: what every op shares". Opens in the Trash from Restore, after Select all or for picked assets.

**Title:** Restore assets

#### 1 asset

> Restore **1 asset**?

**Buttons:** Cancel · Restore 1

#### Several assets

> Restore **{n} assets**?

**Buttons:** Cancel · Restore all {n}

Exclusions are never mentioned in this dialog, and it has no External folders sentence.

#### Nothing to restore, after Select all

> There is nothing to restore.

**Buttons:** none

#### Nothing to restore, the only picked asset has left the Trash

> The asset you picked is not in the Trash any more.

**Buttons:** none

#### Nothing to restore, all the picked assets have left the Trash

> None of the assets you picked is in the Trash any more.

**Buttons:** none

Where only some of the picked assets have left the Trash, Restore counts the rest and says nothing of those that left.

### Purge assets

Source: see "Batch op confirmation: what every op shares". Opens in the Trash from Purge, after Select all or for picked assets.

**Title:** Purge assets

#### 1 asset

> **1 asset** is deleted permanently. Nothing brings it back.

**Buttons:** Cancel · Delete 1 permanently

#### Several assets

> **{n} assets** are deleted permanently. Nothing brings them back.

**Buttons:** Cancel · Delete all {n} permanently

#### After Select all, some excluded

> **{n} assets** are deleted permanently. Nothing brings them back. The {x} you excluded stay as they are.

(or "The 1 you excluded stays as it is.")

#### Picked assets, some have left the Trash

> **{n} assets** are deleted permanently. Nothing brings them back. {x} of the {picked} you picked are no longer in the Trash.

> **1 asset** is deleted permanently. Nothing brings it back. 1 of the {picked} you picked is no longer in the Trash.

`{picked}` is how many were picked, `{n}` how many are still in the Trash, `{x}` the difference. Any combination of 1 / several applies.

#### Nothing to delete, after Select all

> There is nothing to delete.

**Buttons:** none

#### Nothing to delete, the only picked asset has left the Trash

> The asset you picked is not in the Trash any more.

**Buttons:** none

#### Nothing to delete, all the picked assets have left the Trash

> None of the assets you picked is in the Trash any more.

**Buttons:** none

### Remove from album

Source: see "Batch op confirmation: what every op shares". Opens from Remove from album, while an album is viewed, after Select all.

**Title:** Remove from album

#### 1 asset

> **1 asset** leaves album **"{name}"**. The asset itself stays.

**Buttons:** Cancel · Remove 1

#### Several assets

> **{n} assets** leave album **"{name}"**. The assets themselves stay.

**Buttons:** Cancel · Remove all {n}

#### Several assets, some excluded

> **{n} assets** leave album **"{name}"**. The assets themselves stay. The {x} you excluded stay as they are.

(or "The 1 you excluded stays as it is.")

#### Nothing to remove

> There is nothing to remove.

**Buttons:** none

### Remove from location

Source: see "Batch op confirmation: what every op shares". Opens from Remove from location, while one Location is viewed, after Select all.

**Title:** Remove from location

#### 1 asset

> **1 asset** leaves Location **"{name}"**. The asset itself stays.

**Buttons:** Cancel · Remove 1

#### Several assets

> **{n} assets** leave Location **"{name}"**. The assets themselves stay.

**Buttons:** Cancel · Remove all {n}

#### Several assets, some excluded

> **{n} assets** leave Location **"{name}"**. The assets themselves stay. The {x} you excluded stay as they are.

(or "The 1 you excluded stays as it is.")

#### Nothing to remove

> There is nothing to remove.

**Buttons:** none

### Move out of Triage

Source: see "Batch op confirmation: what every op shares". Opens in Triage after Select all, or with nothing selected.

**Title:** Move out of Triage

#### 1 asset

> **1 asset** leaves Triage. Nothing puts it back.

**Buttons:** Cancel · Move 1 out of Triage

#### Several assets

> **{n} assets** leave Triage. Nothing puts them back.

**Buttons:** Cancel · Move all {n} out of Triage

#### Several assets, some excluded

> **{n} assets** leave Triage. Nothing puts them back. The {x} you excluded stay as they are.

(or "The 1 you excluded stays as it is.")

#### Nothing to move out of Triage

> There is nothing to move out of Triage.

**Buttons:** none

### Move to folder (the Move to menu)

Source: `altitude/views/htmx/move_to_folder_dialog.scala.html`; the Recent destinations in `altitude/static/js/fragments/recent-destinations-list.js`; the Destination in `altitude/static/js/fragments/move-to-folder.js` and `folders-on-show.js`; the errors in `altitude/src/altitude/core/Const.scala` (`Msg.Err`). Opens from Move to… › Folder in the toolbar of the selection.

**Title:** Move to folder

#### Picked assets

No sentence: the dialog is the folder chooser alone (see **Fields**).

**Buttons:** Cancel · Move

#### After Select all, 1 asset

> **1 asset** of these results moves to the folder you choose.

**Buttons:** Cancel · Move 1

#### After Select all, several assets

> All **{n} assets** of these results move to the folder you choose.

**Buttons:** Cancel · Move all {n}

#### After Select all, several assets, some excluded, some in External folders (the fullest case)

> **{n} assets** of these results move to the folder you choose. The {x} you excluded stay as they are. The {x} in External folders stay as they are.

**Buttons:** Cancel · Move {n}

#### After Select all, nothing to move

> There is nothing to move.

With External assets alone:

> There is nothing to move. The 1 in an External folder stays as it is.

> There is nothing to move. The {x} in External folders stay as they are.

No filter box, no tree, no Destination. **Buttons:** none

#### How the sentence changes

- "All" leads the several-assets sentence only where no External asset stays.
- The Exclusions and External folders sentences follow, each 1 or several, each only where it applies.

**Fields:**

- **Recent** (a label), over a row of chips, one per folder last moved into from this browser that the tree lists, most recent first. Each chip reads "{a} › {b} › {name}" (the folders above it, then its name); a chip of the root folder reads "The root folder". Not shown where none of them is in the tree.
- Filter box, placeholder: "Filter folders". Where nothing matches, the tree says "No folders match".
- Button beside it: "New folder".
- The tree (a list of folders, screen readers: "Folders"):
  - The root folder's row: "/" (tooltip "The root folder").
  - Every other row: the folder's name. A Triaged folder in Browse has "(triage)" after its name (screen readers: "{name}, Triaged folder").
  - A folder with subfolders has an expand button (screen readers: "Subfolders of {name}").
- The new folder's row, after New folder: a text field, placeholder "New folder name", and a × button (tooltip "Take the new folder away").
- **Destination** (a label), followed by:
  - Before a choice: "Choose a folder"
  - A new folder with no name yet: "Name the new folder"
  - A folder chosen: "{a} › {b} › **{name}**", the folders above it, then its name in bold; the root folder is "**The root folder**".
  - A new folder named: the same, with the new name in bold last.

The Move button stays disabled until a folder is chosen, or while the new folder has no name.

**Errors:**

- Under the new folder's name:
  - "This field is required"
  - "Value is longer than 250 characters"
  - "Remove the control characters"
  - "Value is too long: some of its characters stand for several"
  - "Folder name already exists at this level"
  - "A Triaged folder already has this name at this level"
  - "An External folder already has this name at this level"
- Under the Destination (the folder it was to go in):
  - "The parent folder does not exist"
  - "The parent folder is in the Trash"
  - "An External folder shows a directory on the server as it is, so it cannot be changed here"

### Add to album

Source: `altitude/views/htmx/add_to_album_dialog.scala.html`, `altitude/views/includes/added_assets.scala.html`; errors in `AlbumActionController` and `Const.Msg.Err`. Opens from Move to… › Album in the toolbar of the selection.

**Title:** Add to album

#### Picked assets

No sentence: the dialog is the album field alone (see **Fields**).

**Buttons:** Cancel · Add

#### After Select all, 1 asset

> 1 asset of these results is added.

**Buttons:** Cancel · Add

#### After Select all, several assets

> All {n} assets of these results are added.

**Buttons:** Cancel · Add

#### After Select all, several assets, some excluded

> All {n} assets of these results are added. The {x} you excluded stay as they are.

(or "The 1 you excluded stays as it is.")

**Buttons:** Cancel · Add

#### After Select all, nothing to add

> There is nothing to add.

No field. **Buttons:** none

**Fields:**

- A drop-down of every album by name (screen readers: "Album"), its last option "New album…".
- With "New album…" chosen, or where there is no album yet: a text field, placeholder "New album name".

**Errors:**

- Under the new album's name:
  - "This field is required"
  - "Value is longer than 250 characters"
  - "Remove the control characters"
  - "Value is too long: some of its characters stand for several"
  - "Album name already exists"
- Under the album field: the reason an album chosen is no longer there.
- Over the form, for picked assets the page sent none of: "This field is required".

### Add to location

Source: `altitude/views/htmx/add_to_location_dialog.scala.html`, `altitude/views/includes/added_assets.scala.html`; errors in `LocationActionController`. Opens from Move to… › Location in the toolbar of the selection.

**Title:** Add to location

#### Picked assets

No sentence: the dialog is the Location field alone (see **Fields**).

**Buttons:** Cancel · Add

#### After Select all, 1 asset

> 1 asset of these results is added.

**Buttons:** Cancel · Add

#### After Select all, several assets

> All {n} assets of these results are added.

**Buttons:** Cancel · Add

#### After Select all, several assets, some excluded

> All {n} assets of these results are added. The {x} you excluded stay as they are.

(or "The 1 you excluded stays as it is.")

**Buttons:** Cancel · Add

#### After Select all, nothing to add

> There is nothing to add.

No field. **Buttons:** none

**Fields:**

- A drop-down of the Locations (screen readers: "Location"), each "{category} › {name}", or "{name}" for one in no category. Where there is no Location the drop-down is empty and Add is disabled.

**Errors:**

- Under the Location field: the reason a Location chosen cannot take the assets, or is no longer there.
- Over the form, for picked assets the page sent none of: "This field is required".

### Move to category

Source: `altitude/views/htmx/move_location_dialog.scala.html`, `altitude/views/includes/location_category_select.scala.html`; the title in `altitude/src/altitude/core/Const.scala` (`MOVE_LOCATION_DIALOG_TITLE`). Opens from "Move to category" in a Location's ⋯ menu in the explorer.

**Title:** Move to category

> Location **"{name}"** moves into the category chosen below.

**Fields:**

- A drop-down (screen readers: "Category"): "(none)" first, then every category by name.

**Errors:**

- Under the drop-down: the reason the move is refused, or that the category chosen is no longer there.

**Buttons:** Cancel · Move

### Purge recycle bin

Source: `altitude/views/htmx/trashbin_header.scala.html`. Opens from the "Purge recycle bin" button at the top of the Trash.

**Title:** Purge recycle bin

> This will PERMANENTLY delete all items in the recycle bin.

**Buttons:** Cancel · Delete everything permanently

## 2. Folders, albums, Locations, People and the Edit panel

### Add folder

Source: `altitude/views/htmx/add_folder_dialog.scala.html`, `altitude/src/altitude/core/routes/web/partial/FolderForm.scala`. Opens from "Add folder" over the folder tree, or "Add folder" in a folder's ⋯ menu. A popover dialog, which hides Cancel: its ×, Escape and a click outside close it.

#### One folder (as it opens)

**Title:** Add folder

**Fields:**
- One name field (read aloud as "Folder name"), placeholder "New folder name"
- Link under it: Add multiple

**Buttons:** Cancel · Add folder

#### Several folders (after Add multiple)

**Title:** Add folders

**Fields:**
- Five name fields (read aloud as "Folder name", "Folder name 2" … "Folder name 5"), each with the placeholder "New folder name". An empty additional field is left out.
- The Add multiple link is gone.

**Buttons:** Cancel · Add folders

**Errors** (under the refused name; every refused name shows its own at once):
- This field is required
- Value is longer than 250 characters
- Remove the control characters
- Value is too long: some of its characters stand for several
- Folder name already exists at this level
- A Triaged folder already has this name at this level
- An External folder already has this name at this level
- This name is already in the list *(a name that an earlier field of the same add has)*

**Errors** (once, under the names, of the folder it is added in):
- The parent folder does not exist
- The parent folder is in the Trash
- An External folder shows a directory on the server as it is, so it cannot be changed here

### Rename folder

Source: `altitude/views/htmx/rename_folder_dialog.scala.html`. Opens from Rename in a folder's ⋯ menu. A popover dialog, which hides Cancel.

**Title:** Rename folder

**Fields:** One name field (read aloud as "Folder name"), placeholder "New folder name". It opens holding the folder's name, selected.

**Buttons:** Cancel · Rename

**Errors** (under the name):
- This field is required
- Value is longer than 250 characters
- Remove the control characters
- Value is too long: some of its characters stand for several
- Folder name already exists at this level
- A Triaged folder already has this name at this level
- An External folder already has this name at this level

### Delete folder

Source: `altitude/views/htmx/delete_folder_dialog.scala.html`. Opens from Delete in a folder's ⋯ menu. A popover dialog, which hides Cancel.

**Title:** Delete folder

#### No Watch folder sorts into it

> Folder **"{name}"** is deleted with the folders in it, and their assets go to the Trash.

#### 1 Watch folder sorts into it, or into a folder below it

> Folder **"{name}"** is deleted with the folders in it, and their assets go to the Trash.
>
> ⚠ The Watch folder **{watch folder}** sorts its files into this folder. It pauses until the folder is restored, or until an Admin gives it another destination.

#### Several Watch folders sort into it

> Folder **"{name}"** is deleted with the folders in it, and their assets go to the Trash.
>
> ⚠ The Watch folders **{a}**, **{b}**, **{c}** sort their files into this folder. They pause until the folder is restored, or until an Admin gives them another destination.

The Watch folders' names are joined by commas only, with no "and" before the last. The second paragraph is a warning notice.

**Buttons:** Cancel · Delete

### Add album

Source: `altitude/views/htmx/add_album_dialog.scala.html`. Opens from "Add album" in the Albums tab. A popover dialog, which hides Cancel.

**Title:** Add album

**Fields:** One name field (read aloud as "Album name"), placeholder "New album name".

**Buttons:** Cancel · Add

**Errors** (under the name):
- This field is required
- Value is longer than 250 characters
- Remove the control characters
- Value is too long: some of its characters stand for several
- Album name already exists

### Rename album

Source: `altitude/views/htmx/rename_album_dialog.scala.html`. Opens from Rename in an album's ⋯ menu. A popover dialog, which hides Cancel.

**Title:** Rename album

**Fields:** One name field (read aloud as "Album name"), placeholder "New album name". It opens holding the album's name, selected.

**Buttons:** Cancel · Rename

**Errors** (under the name): as Add album's.

### Delete album

Source: `altitude/views/htmx/delete_album_dialog.scala.html`. Opens from Delete in an album's ⋯ menu. A popover dialog, which hides Cancel.

**Title:** Delete album

> Album **"{name}"** is deleted. Its assets are not affected.

**Buttons:** Cancel · Delete

### Add location

Source: `altitude/views/htmx/add_location_dialog.scala.html`, `altitude/views/includes/location_category_select.scala.html`, `altitude/static/js/fragments/location-editor.js`. Opens from "Add location" in the Locations tab, or "Add your first location" where there are none. A general modal, with room for its map, so Cancel shows.

**Title:** Add location

**Fields:**
- Name (a labeled field, no placeholder)
- Category: a select whose first option is "(none)", then every category by name
- Search places *(only where the place search is turned on in Settings)*: a field with the placeholder "Place name", and a Search button. Under it the places found, each by its label, or "No places found".
- The map, where the pin is placed
- Under the map, where the pin is: "No pin yet", then "{latitude}, {longitude}" once it is placed

**Buttons:** Cancel · Add

**Errors:**
- Under the name: This field is required · Value is longer than 250 characters · Remove the control characters · Value is too long: some of its characters stand for several · Location name already exists · A Triaged Location already has this name · A Triaged Category already has this name
- Under the map: Place the pin on the map

### Add category

Source: `altitude/views/htmx/add_category_dialog.scala.html`. Opens from "Add category" in the Locations tab. A popover dialog, which hides Cancel.

**Title:** Add category

**Fields:** One name field (read aloud as "Category name"), placeholder "New category name".

**Buttons:** Cancel · Add

**Errors** (under the name):
- This field is required
- Value is longer than 250 characters
- Remove the control characters
- Value is too long: some of its characters stand for several
- Location name already exists *(the same words for a category)*
- A Triaged Location already has this name
- A Triaged Category already has this name

### Rename location and Rename category

Source: `altitude/views/htmx/rename_location_dialog.scala.html`. Opens from Rename in a Location's or a category's ⋯ menu. A popover dialog, which hides Cancel.

#### Location

**Title:** Rename location

**Fields:** One name field (read aloud as "Location name"), placeholder "New location name". It opens holding the name, selected.

**Buttons:** Cancel · Rename

#### Category

**Title:** Rename category

**Fields:** One name field (read aloud as "Category name"), placeholder "New category name". It opens holding the name, selected.

**Buttons:** Cancel · Rename

**Errors** (under the name, both): as Add category's.

### Delete location and Delete category

Source: `altitude/views/htmx/delete_location_dialog.scala.html`. Opens from Delete in a Location's or a category's ⋯ menu. A popover dialog, which hides Cancel.

#### Location

**Title:** Delete location

> Location **"{name}"** is deleted. Its assets are not affected.

**Buttons:** Cancel · Delete

#### Category

**Title:** Delete category

> Category **"{name}"** is deleted. Its Locations move to the top level, and their assets are not affected.

**Buttons:** Cancel · Delete

### Rename person

Source: `altitude/views/htmx/rename_person_dialog.scala.html`, `altitude/views/includes/person_name_taken.scala.html`. Opens from the pencil beside a person in the People tab. A popover dialog, which hides Cancel.

**Title:** Rename person

**Fields:** One name field (read aloud as "Person name"), placeholder "New person name". It opens holding the person's name, selected.

**Buttons:** Cancel · Rename

**Errors** (under the name):
- This field is required
- Value should be at least 2 characters long
- Value is longer than 80 characters
- Remove the control characters
- Value is too long: some of its characters stand for several
- Unknown N names are reserved
- Person by that name already exists *(the name is taken, but no live person holds it to merge into)*

#### The name is another person's

> {other} already exists. [Merge into {other}…]

#### The name is a hidden person's

> {other} already exists and is hidden. [Merge into {other}…]

The button "Merge into {other}…" is in the error row, only for an account that holds Organize. It opens Merge people, with the renamed person merged into {other}.

### Merge people

Source: `altitude/views/htmx/merge_people_modal.scala.html`. Opens when one person is dropped on another in the People tab (the person with fewer faces is merged into the other), or from "Merge into {other}…" in Rename person (the renamed person into {other}). A general modal.

**Title:** Merge people

No sentence: the two people side by side, an arrow from the first to the second.

> [face] {source name} ({n} instances) → [face] {destination name} ({n} instances)

A person with no cover face shows a silhouette in place of the face.

**Buttons:** Cancel · Merge

### Change cover image

Source: `altitude/views/htmx/choose_person_cover_face_modal.scala.html`. Opens from a click on a person's cover in the title over their results, for an account that holds Organize. A general modal.

**Title:** Change cover image

> Best faces for **{name}**

Under it, up to 24 of the person's faces, best first. A click on one makes it the cover.

**Buttons:** none

### Changes not saved (the Edit panel)

Source: `altitude/views/includes/edit_panel.scala.html`, `altitude/static/js/edit/edit-panel.js`, `altitude/static/js/edit/leave-dialog.js`. A native dialog over Asset detail, which opens when the Edit panel is closed or Asset detail is left with an Edit not saved. Escape is Keep editing; Save is focused first.

**Title:** Changes not saved

#### Changes held, not yet saved

> The changes to this photo are not saved yet.

#### A save still on its way after a second

> The last change to this photo is not saved yet.

**Buttons:** Keep editing · Discard · Save *(its own row, in this order, not the band of the other dialogs)*

## 3. Accounts, Libraries, Watch folders and View settings

### Add User

Source: `altitude/views/htmx/account_form.scala.html`, `altitude/views/includes/password_field.scala.html`; the title in `Const.UI`; the account types' descriptions in `AccountType`, the Permissions' labels in `Permission`. Opens from Add User on the Users page.

**Title:** Add User

#### Body

The form is in two parts: who the account is, then what it may reach.

**Fields:**

- Name
- Username
- Email
- Password, with two buttons beside it: Generate · Show (it reads Hide while the password is shown; Show and Hide act on both password fields)
- Confirm password
- **Account type**, one card for each type the creator may give, each with its name and description:
  - Admin: Every Permission in every Library, and the accounts and Settings
  - User: The Permissions chosen in each Library
  - Guest: Browses the Libraries shared with it

  An Admin is offered all three. Anybody else is offered User, Guest or both, depending on their Create Users and Create Guests Permissions.

Shown to an Admin only, while User or Guest is chosen:

- A switch: Create Libraries (User only)
- A switch: Access to every new Library, followed by a chip for each Permission (User only): Import · Curate own · Curate all · Organize · Edit metadata · Create Users · Create Guests · Recycle · Purge · Edit images

While Admin is chosen, in place of the Libraries:

> An Admin holds every Permission in every Library, with no grant.

While User or Guest is chosen, the Libraries table. Its header reads: Library · All · then a column for each Permission the creator may pass on (the labels above). Each column's header is a button, whose tooltip reads "Toggle {permission} in every Library chosen". Each row has a checkbox with the Library's name, an **All** button (screen-reader name "Every Permission in {library}"), and a checkbox for each Permission. For a Guest only the Library column shows. The rows listed are the Libraries where the creator may give that type access.

Where the creator may give no Library at all, in place of the table:

> There is no Library you may give access to.

Once the account has as many Libraries as it may hold:

> An account can be given access to at most 35 Libraries.

**Buttons:** Cancel · Add User

**Errors** (under the field they concern):

- Name: Value should be at least 2 characters long · Value is longer than 80 characters · Remove the control characters · Value is too long: some of its characters stand for several
- Username: This field is required · Use 3 to 32 letters, digits, dots, underscores or hyphens · Another account has this username
- Email: This field is required · Value is longer than 80 characters · Value should be at least 3 characters long · Enter a valid email address · Another account has this email address
- Password: Use 8 to 50 characters
- Confirm password: Passwords do not match
- Account type: Choose an account type
- Libraries: Choose at least one Library · An account can be given access to at most 35 Libraries

### Edit account

Source: `altitude/views/htmx/account_form.scala.html`, the same form as Add User. Opens from an account's Edit on the Users page.

**Title:** Edit {name}

`{name}` is the account's name as stored, not as typed into the form.

#### Body

The same as Add User, without the two password fields (Set password changes the password). The account's current values are filled in.

**Buttons:** Cancel · Save

**Errors:** those of Add User but the password's, and:

- Account type, where an Admin edits their own account: You cannot deactivate, delete or demote your own account
- Under the whole form, where the account changed after the form was opened: This account was changed since you opened it. Reopen it to see the change.

### Set password

Source: `altitude/views/htmx/set_password_dialog.scala.html`, `altitude/views/includes/password_field.scala.html`. An Admin opens it from an account's Set password on the Users page.

**Title:** Set the password of {name}

#### Body

There is no sentence, only the one field.

**Fields:**

- New password (no visible label, only a screen-reader label), with two buttons beside it: Generate · Show (it reads Hide while the password is shown)

**Buttons:** Cancel · Set password

**Errors:**

- New password: Use 8 to 50 characters

### Delete account

Source: `altitude/views/htmx/delete_account_dialog.scala.html`. An Admin opens it from an account's Delete on the Users page.

**Title:** Delete {name}

#### No assets

> {name} (@{username}) is deleted for good. They own no assets.

#### 1 asset

> {name} (@{username}) is deleted for good. Their 1 asset moves to you, in every Library.

#### Several assets

> {name} (@{username}) is deleted for good. Their {n} assets move to you, in every Library.

**Buttons:** Cancel · Delete

### Your account

Source: `altitude/views/htmx/account_info_dialog.scala.html`, `altitude/views/includes/account_libraries.scala.html`. Opens from the account button in the nav. It confirms nothing, so it has no Cancel.

**Title:** Your account

#### Body

At the top: {name}, then @{username} under it.

> **Email** {email}
>
> **Type** {type} {type's description}

**Access**

> **{this Library's name}** {what this account holds here}
>
> **Libraries** {the account's Libraries}

**Abilities**

> **Create Libraries** Yes / No

**Account**

> **Member since** {date}
>
> **Last login** {date and time}
>
> **Session expires** {date and time}

**Buttons:** Change password… · Log out

#### How each value changes

- **Type:** Admin, User or Guest, with its description:
  - Admin: Every Permission in every Library, and the accounts and Settings
  - User: The Permissions chosen in each Library
  - Guest: Browses the Libraries shared with it
- **What this account holds in this Library:**
  - An Admin: Every Permission
  - An account holding no Permission here: Access only
  - Otherwise: one chip for each Permission held, such as Import · Organize · Recycle
- **Libraries:**
  - An Admin: All Libraries
  - An account with no Library: None
  - Otherwise, a summary that expands:
    - A User: "{n} Libraries · {x} Permissions", or "1 Library · 1 Permission"
    - A Guest: "{n} Libraries", or "1 Library"
  - Expanded, one line per Library: its name, then "this Library" beside the one open now. A User's line then lists its Permissions, separated by commas, or Access only where there are none.
- **Create Libraries:** Yes for an Admin, or for an account given the flag; otherwise No.
- **Member since**, **Last login** and **Session expires:** Never where there is no time to show.

### Change password

Source: `altitude/views/htmx/own_password_dialog.scala.html`. Opens from Change password… in Your account, for any account.

**Title:** Change password

#### Body

There is no sentence, only the fields.

**Fields:**

- Current password
- New password
- New password again

**Buttons:** Cancel · Change password

**Errors:**

- Current password: This is not your current password
- New password: Use 8 to 50 characters
- New password again: Passwords do not match

### New library

Source: `altitude/views/htmx/new_library_dialog.scala.html`. Opens from "New library…", the last entry of the nav's Library menu, for an Admin or an account with Create Libraries.

**Title:** New library

#### Body

There is no sentence, only the one field.

**Fields:**

- A field with the placeholder "Library name" and no visible label

**Buttons:** Cancel · Create

**Errors:**

- Enter a name for the library
- Remove the control characters
- Use at least 2 characters
- Use at most 80 characters
- Value is too long: some of its characters stand for several
- A library named “{name}” already exists

### Add Watch folder

Source: `altitude/views/htmx/watch_folder_form.scala.html`, `altitude/views/includes/watch_folder_deletion_notice.scala.html`, `altitude/static/js/alpine/components/watch-folder-form.js`; the path errors in `Const.Msg.Err`. An Admin opens it from Add Watch folder on the Import page.

**Title:** Add Watch folder

#### Body, with both switches off

**Source**

- Name
- Path on the server, with help text under it:

> Scanned with its subfolders every {interval}, and at startup for anything that arrived meanwhile.

`{interval}` reads as "5 min", "1 h" or "1 h 30 min".

**Destination**

- A switch: Keep folder structure

> Files land in Triage.

**After import**

- A switch: Delete imported files

> Imports as you: the assets it imports belong to your account.

**Buttons:** Cancel · Save

#### With "Keep folder structure" on

"Files land in Triage." is replaced by a folder field:

- **into**, with the placeholder "choose a folder"

> The folders under the path are mirrored under this folder.

#### With "Delete imported files" on

A red notice shows under the switch. It counts the files in the path now, and is read again whenever the path changes. Its first sentence is one of these, and its ending is always the same.

No files:

> **No files are in this folder now.** A file that arrives is deleted from the server once it is imported, and so is one whose content the Library already has. Unsupported and failed files stay, and so does a file that an External folder may have.

1 file:

> **1 file is in this folder now.** It is deleted from the server once it is imported, and so is one whose content the Library already has. Unsupported and failed files stay, and so does a file that an External folder may have.

Several files:

> **{n} files are in this folder now.** Each is deleted from the server once it is imported, and so is one whose content the Library already has. Unsupported and failed files stay, and so does a file that an External folder may have.

A path that cannot be a Watch folder's as it stands (its error shows under the path once the form is saved):

> **The files in this folder are deleted.** Each is deleted from the server once it is imported, and so is one whose content the Library already has. Unsupported and failed files stay, and so does a file that an External folder may have.

**Buttons:** Cancel · Save and delete imported files

**Errors:**

- Name: This field is required · Value is longer than 80 characters · Remove the control characters · Value is too long: some of its characters stand for several
- Path on the server, as it is typed:
  - This field is required
  - Remove the control characters
  - Enter an absolute path, one that starts at the root of the file system
  - This path is longer than 2600 bytes
  - This is not a path
- Path on the server, as the server finds it:
  - There is no such directory on the server
  - This is not a directory
  - The server cannot read this directory
  - The server cannot write to this directory, so it cannot delete imported files (only with "Delete imported files" on)
  - This path overlaps a directory where the app keeps its own files
- Path on the server, where it overlaps a directory already in use:
  - This path is the Watch folder "{name}"
  - This path is inside the Watch folder "{name}" ({path})
  - The Watch folder "{name}" ({path}) is inside this path
  - This path is the External folder "{name}"
  - This path is inside the External folder "{name}" ({path})
  - The External folder "{name}" ({path}) is inside this path
- Path on the server, where it overlaps a deleted External folder:
  - One of these:
    - This path is the deleted External folder "{name}"
    - This path is inside the deleted External folder "{name}" ({path})
    - The deleted External folder "{name}" ({path}) is inside this path
  - Then one of these, joined straight on:
    - While it can be restored: . It can be restored until {date}: purge it now in the External folder history to use this path sooner
    - Once it was purged now, or its window has ended: . It is being purged: try again in a while
  - For example: This path is the deleted External folder "Old drive". It can be restored until Jan 16: purge it now in the External folder history to use this path sooner
- Where the other Watch folder or External folder belongs to another Library, ` of the Library "{library}"` follows its name, or its path where the path is shown. For example: This path is inside the Watch folder "Phone" (/mnt/phone) of the Library "Family"
- Destination:
  - With "Keep folder structure" on and no folder chosen: Choose the folder to sort into
  - A folder that is in the Trash: The destination folder is in the Trash
  - A folder of an External folder: An External folder shows a directory on the server as it is, so it cannot be changed here

### Edit Watch folder

Source: `altitude/views/htmx/watch_folder_form.scala.html`, the same form as Add Watch folder. An Admin opens it from a Watch folder's Edit on the Import page.

**Title:** Edit {name}

`{name}` is the Watch folder's name as stored.

#### Body

The same as Add Watch folder in every permutation, with the Watch folder's values filled in. The deletion notice shows as it opens when "Delete imported files" is on.

**Buttons:** Cancel · Save, or Cancel · Save and delete imported files while "Delete imported files" is on

**Errors:** those of Add Watch folder.

### Remove Watch folder

Source: `altitude/views/htmx/remove_watch_folder_dialog.scala.html`. An Admin opens it from a Watch folder's Remove on the Import page.

**Title:** Remove {name}

#### Body

> {path} is no longer scanned. Its files stay on the server, and what it imported stays in the Library and in the Import history.

**Buttons:** Cancel · Remove

### View settings

Source: `altitude/views/htmx/view_settings_dialog.scala.html`. Opens from the ⚙ View button over the results. It is a panel, not a modal dialog: it has no title and no buttons, and each switch applies at once.

**Title:** none

#### Body

Switches in the left column, which show or hide details on the grid's cells:

- Triage To-dos (in Triage only)
- File Name
- Folder Path
- Date/Time Created
- Date/Time Imported
- Media Dimensions
- Duration
- File Size

In the right column, for anybody but a Guest, where the view offers it:

- Show triaged items

**Buttons:** none

## 4. External folders

### Add External folder and Edit External folder

Source: `altitude/views/htmx/external_folder_form.scala.html`; titles in `altitude/src/altitude/core/Const.scala`; errors in `Const.Msg.Err`, `altitude/src/altitude/core/service/scan/PathRules.scala` and `ExternalFolderService`. An Admin opens Add from the explorer's Add External folder button, and Edit from an External folder's ⋯ menu or the Edit… button in the band of its dialog.

**Title:** Add External folder · Edit External folder

#### Add External folder

**Fields:**
- **Path on the server**. Under it: "The directory is shown with its subfolders as it is, as a folder of this Library. Its files are only read: nothing in the directory is ever changed, moved or deleted."
- **Name**. Until something is typed in it, it is filled in from the last part of the path.

> Scanned every {interval}, and at startup. The assets that its scans add belong to your account, {account}.

**Buttons:** Cancel · Save

#### Edit External folder

**Fields:**
- **Path on the server**. Under it: "If the directory was moved, enter where it is now. The assets stay, and are matched with the files there. Its files are only read: nothing in the directory is ever changed, moved or deleted."
- **Name**. It is not filled in from the path.

> Scanned every {interval}, and at startup. The assets that its scans add from now on belong to your account, {account}.

**Buttons:** Cancel · Save

`{interval}` is the scan interval, written as "10 min", "2 h" or "1 h 30 min". `{account}` is the Admin's name.

**Errors, under Path on the server:**
- This field is required
- Remove the control characters
- This is not a path
- Enter an absolute path, one that starts at the root of the file system
- This path is longer than 2600 bytes
- There is no such directory on the server
- This is not a directory
- The server cannot read this directory
- This path overlaps a directory where the app keeps its own files
- This path is the External folder "{name}"
- This path is inside the External folder "{name}" ({path})
- The External folder "{name}" ({path}) is inside this path
- This path is the Watch folder "{name}"
- This path is inside the Watch folder "{name}" ({path})
- The Watch folder "{name}" ({path}) is inside this path
- This path is the deleted External folder "{name}", then one of the endings below
- This path is inside the deleted External folder "{name}" ({path}), then one of the endings below
- The deleted External folder "{name}" ({path}) is inside this path, then one of the endings below

Where the other External folder or Watch folder belongs to another Library, ` of the Library "{library}"` follows its name (or its path, in the "inside" forms).

The endings after a deleted External folder:
- While it can be restored: `. It can be restored until {date}: purge it now in the External folder history to use this path sooner`
- Once it was purged now, or its window has ended: `. It is being purged: try again in a while`

This form prints `{date}` as the server wrote it, a full instant such as 2027-01-16T10:00:00Z. Only the Watch folder form turns it into a day.

**Errors, under Name:**
- This field is required
- Remove the control characters
- Value is longer than 250 characters
- Value is too long: some of its characters stand for several
- Folder name already exists at this level
- A Triaged folder already has this name at this level
- An External folder already has this name at this level

**Snackbar after Save:** "External folder {name} added: its files show as they are read" (Add) · "External folder {name} saved" (Edit)

### External folder

Source: `altitude/views/htmx/external_folder_dialog.scala.html`; status labels in `ExternalFolderStatus` (`altitude/src/altitude/core/models/ExternalFolder.scala`); reasons and notes in `altitude/src/altitude/core/Const.scala` (`ScannedDirectory`, `Const.ExternalFolder`). An Admin opens it from an External folder's ⋯ menu.

**Title:** External folder

Under the title is the External folder's name, with a status chip: **Available**, **Scanning now**, **Paused**, **Unavailable** or **On hold**.

#### Available

No sentence over the details.

> **Path:** {path}
> **Scanned:** {time}, then every {interval}
> **Files:**
> - **{n}** indexed
> - **{n}** found, not read yet
> - **{n}** rewritten, not refreshed yet
> - **{n}** already in the Library
> - **{n}** unsupported, or cannot be decoded
> - **{n}** failed
> - **{n}** gone: the next scans decide what becomes of them. Assets they remove can come back for {days} days.
>
> **Owner:** New assets belong to {owner}.

**Buttons:** Scan now · Pause · Read again · History · Edit…

#### Scanning now

> New files show in the explorer as they are read.

Then the details as in Available. Scan now is disabled.

#### Paused

With the reason it is paused for its owner:

> Its owner was deactivated. No scan runs until it is resumed, and its assets stay as they are. If you resume it, it is yours, and so are the assets its scans add.

The other reason is "Its owner is no longer an Admin."

Paused by an Admin, with no reason stored:

> No scan runs until it is resumed, and its assets stay as they are.

Then the details. **Scanned:** shows {time} alone, with no "then every …". Scan now is disabled, and Pause becomes Resume.

**Buttons:** Scan now (disabled) · Resume · Read again · History · Edit…

#### Unavailable

> **The path does not exist.** Its assets stay, with their Previews, and everything made of them. Each scan looks for the directory again.

The bold reason is one of these:
- The path does not exist.
- The path is not a directory.
- The path is not readable.
- The path overlaps a directory where the app keeps its own files.
- The path holds a directory of the app's own data: {path}.
- The path overlaps a Watch folder.
- The path overlaps another External folder.
- The directory is empty, though it held files: its volume may not be mounted.

Then the details, and the band as in Available.

#### The path was edited, and no Removal hold is on

Shown after any status sentence:

> The path was edited. Until a scan has found every file of its assets there, nothing is removed or replaced without asking you.

#### On a Removal hold, files gone and files with another picture

The hold section is a warning notice. It comes after any status sentence and before the details. It is shown here at its fullest:

> **The files of {n} assets are gone** from the directory. {x} more files that are no asset's are gone too. **{c} files have another picture** than their assets were made from. Nothing is removed or replaced until you decide.
>
> That is many at once: the scans ask before they remove or replace {limit} files or more, counted with {r} files that they removed within the last day.
>
> If the files are only away, put them back: mount the drive again, or edit the path to where they are now. The hold then ends by itself with the next scan. Assets that you remove can come back until **{date}**, if their files do.
>
> **Gone**
> - {path}
> - …
> - and {x} more
>
> **Another picture**
> - {path}
> - …
> - and {x} more

**Hold buttons** (under the lists): Remove {n} assets… · Accept {c} changed files…

**Band buttons:** Scan now · Pause · Read again · History · Edit…

#### How the hold notice changes

**First paragraph:** each sentence that applies, in this order:
- 1 asset's file gone: "**The file of 1 asset is gone** from the directory."
- Several: "**The files of {n} assets are gone** from the directory."
- Files that are no asset's, with assets' files gone too: "1 more file that is no asset's is gone too." or "{x} more files that are no asset's are gone too."
- Files that are no asset's, alone: "1 file that is no asset's is gone." or "{x} files that are no asset's are gone."
- 1 file changed: "**1 file has another picture** than its asset was made from."
- Several: "**{c} files have another picture** than their assets were made from."
- Always: "Nothing is removed or replaced until you decide."

**Why paragraphs:** one paragraph for each reason the hold has. `{so}` is "remove", "replace" or "remove or replace", as files are gone, have changed, or both. `{counted}` is ", counted with {r} files that they removed within the last day" ("{r} assets" in the third), or nothing when the scans removed none.
- That is many at once: the scans ask before they {so} {limit} files or more{counted}.
- That is more than half of the files there were, and the scans ask before they {so} so much{counted}.
- Of the files that assets were made from, that is more than half, and the scans ask before they {so} so much{counted}.
- The path was edited, and the directory it leads to does not have all that was there before: it may be the wrong one.
- What was in {directory} was on another drive, which was mounted there and may be away.
- Another drive is mounted at {directory} now. What was there before may still be there, hidden below it.
- About 1 file: "It cannot be told whether it was deleted: a file that is there may be the same one, or it may be in a directory that cannot be read."
- About several: "It cannot be told whether they were deleted: a file that is there may be one of them, or they may be in a directory that cannot be read."
- 1 file not decided yet: "1 more file has changed or is gone, and the scans do not know yet what became of it. With it that may be so much at once that they ask before they {so} any."
- Several: "{x} more files have changed or are gone, and the scans do not know yet what became of them. With them that may be so much at once that they ask before they {so} any."
- No longer above the limits, 1 file: "The scans would not ask about this one file any more, but what is on hold waits for you."
- Several: "The scans would not ask about so few files any more, but what is on hold waits for you."
- No reason known, 1 file: "It waits for your decision."
- Several: "They wait for your decision."

**What to do instead:**
- 1 file gone (an asset's or not): "If the file is only away, put it back: mount the drive again, or edit the path to where it is now."
- Several gone: "If the files are only away, put them back: mount the drive again, or edit the path to where they are now."
- Only changed files, 1: "To keep the asset as it is, put the old file back, or edit the path if this is the wrong directory."
- Only changed files, several: "To keep the assets as they are, put the old files back, or edit the path if this is the wrong directory."
- Then always: "The hold then ends by itself with the next scan."
- Then, where 1 asset's file is gone: "An asset that you remove can come back until **{date}**, if its file does."
- Several: "Assets that you remove can come back until **{date}**, if their files do."

**File lists:** "Gone" is shown when files are gone, and "Another picture" when files have changed. Each lists the first 20 paths, then "and {x} more".

**While paused or unavailable**, a line under the lists, with the hold buttons disabled:
- "You can decide once it is resumed."
- "You can decide once its directory can be read again."

**Hold buttons:**
- Assets' files gone: "Remove 1 asset…" or "Remove {n} assets…"
- Only files that are no asset's: "Forget 1 file…" or "Forget {n} files…"
- Changed files: "Accept 1 changed file…" or "Accept {c} changed files…"

**Files, on a hold:** the "gone" count reads "**{n}** gone, on hold".

#### After a removal that left files on hold

It opens again with a warning over everything else, then the hold as it is now:

> **{n} assets were removed.** They can come back until **{date}**, if their files do. {x} files stay on hold, as it cannot be told that they are gone:
>
> - {path}
>   It cannot be told whether it is there: it, or a directory above it, cannot be read, or is a link or an empty file now
> - {path}
>   A file that may be it was not read yet: {other path}
> - {path}
>   Its content is in the directory, and its asset cannot go there: {other path}
> - {path}
>   It may have been moved into a directory that cannot be read: {other path}
> - and {x} more

How the first line changes:
- "**Nothing was removed.**", with no "can come back" sentence
- "**1 asset was removed.** It can come back until **{date}**, if its file does."
- "1 file stays on hold, as it cannot be told that it is gone:"

The snackbar says "{n} assets removed from {name}: {x} files stay on hold", or "Nothing removed from {name}: 1 file stays on hold".

#### Notices it opens with in place of a confirmation

Each is a warning at the top of the dialog, which otherwise shows the External folder as it is now:
- The hold ended meanwhile: "The hold is over: nothing is left to decide on."
- Only the other kind of files is still on hold: "This part of the hold is over. What is left to decide on is below."
- What is on hold changed after the confirmation was opened: "The files changed since you were shown them, so nothing was done. This is how it is now: look again, then decide."

#### How the details change

- **Scanned:** "{time}, then every {interval}", or "{time}" alone while paused, or "Not scanned yet".
- **Changes:** shown only when the directory cannot be watched for changes. `{interval}` as in the form:
  - Noticed by the scan every {interval} only, as the system lets the server watch no more directories.
  - Noticed by the scan every {interval} only for now, as it takes long to have all the directories watched.
  - Noticed by the scan every {interval} only, as the directory cannot be watched.
  - Noticed by the scan every {interval} only in some of its directories, as the system lets the server watch no more of them.
  - Noticed by the scan every {interval} only in some of its directories, as those cannot be watched.
- **Files:** "indexed" is always listed. Every other count is listed only when it is above 0. The gone count off a hold reads, for 1: "**1** gone: the next scans decide what becomes of it. An asset they remove can come back for {days} days."
- **Note:** what the last scan noted, as a sentence. Several notes are joined by "; ":
  - A directory could not be read, the rest is scanned: {path}
  - {n} directories could not be read, the rest is scanned; the first: {path}
  - A file's path is longer than 2600 bytes and is skipped, the rest is scanned: {path}
  - {n} files' paths are longer than 2600 bytes and are skipped, the rest is scanned; the first: {path}
  - A file's name reads as another file's and is skipped, the rest is scanned: {path}
  - {n} files' names read as other files' and are skipped, the rest is scanned; the first: {path}
  - The file of an asset has changed and cannot be read as an image or a video: {path}
  - The files of {n} assets have changed and cannot be read as images or videos, the first: {path}
  - The file of an asset is a copy of another asset's now, so the asset stays as it was: {path}
  - The files of {n} assets are copies of other assets' now, so these assets stay as they were, the first: {path}
  - The file of an asset is empty, or behind a symbolic link, and is not read: {path}
  - The files of {n} assets are empty, or behind a symbolic link, and are not read, the first: {path}
- **Not read:** shown when more than one directory could not be read: the first 20 directories, then "and {x} more".
- **Band:** "Read again" is shown only when files have failed or are unsupported. The dialog has no Cancel.

### Delete External folder

Source: `altitude/views/htmx/delete_external_folder_dialog.scala.html`, with `altitude/views/includes/asset_work.scala.html`. An Admin opens it from an External folder's ⋯ menu.

**Title:** Delete {name}

#### Several assets

> Its **{n} assets** leave the Library now. Of them, {a} are in albums, {b} are at Locations, {c} are edited and {x} named people are on them: all of that goes with them.
>
> Until **{date}** you can restore it from the External folder history, and its assets come back with it. After that they are purged.
>
> Until then, no Watch folder deletes imported files while its drive is away. Purge it now in the External folder history to end that sooner.
>
> The files in {path} are not touched. If you add the directory again instead, they are new assets, without any of that.

**Buttons:** Cancel · Delete

#### 1 asset

> Its **1 asset** leaves the Library now. It is in an album, it is at a Location, it is edited and {x} named people are on it: all of that goes with it.
>
> Until **{date}** you can restore it from the External folder history, and its asset comes back with it. After that the asset is purged.
>
> Until then, no Watch folder deletes imported files while its drive is away. Purge it now in the External folder history to end that sooner.
>
> The files in {path} are not touched. If you add the directory again instead, they are new assets, without any of that.

**Buttons:** Cancel · Delete

#### No assets

> It has no assets, so nothing leaves the Library. Until **{date}** you can restore it from the External folder history.
>
> Until then, no Watch folder deletes imported files while its drive is away. Purge it now in the External folder history to end that sooner.
>
> The files in {path} are not touched.

**Buttons:** Cancel · Delete

#### How the sentence about albums, Locations, Edits and people changes

The same sentence is in Remove the assets on a Removal hold and in both Purge now dialogs.
- Only the kinds that apply are named, in this order, the last after "and". For example: "Of them, 2 are in albums and 1 is edited: all of that goes with them." or "It is edited: all of that goes with it."
- With several assets, a kind that applies to 1 of them reads "1 is in an album", "1 is at a Location" or "1 is edited".
- The people: "1 named person is on it", "1 named person is on them", "{x} named people are on it", "{x} named people are on them".
- None of the kinds, 1 asset: "It is in no album and at no Location, it is not edited, and no named person is on it." The last sentence of the dialog then drops ", without any of that".
- None of the kinds, several: "None of them is in an album, at a Location or edited, and no named person is on them." The same drop applies.
- With 1 asset the last sentence still says "they are new assets".

**Snackbar:** "{name} deleted" · "{name} deleted, with its 1 asset" · "{name} deleted, with its {n} assets"

### Remove the assets on a Removal hold

Source: `altitude/views/htmx/external_folder_removal_dialog.scala.html`, with `includes/asset_work.scala.html`; the snackbar and the notices that take its place in `ExternalFolderController`. An Admin opens it with Remove … or Forget … in the External folder dialog.

**Title:** Remove {n} assets · Remove 1 asset · Forget {n} files · Forget 1 file

#### Several assets, and more files that are no asset's

> Remove **{n} assets** from the Library. Their files are gone from {path}. Of them, {a} are in albums, {b} are at Locations, {c} are edited and {x} named people are on them: all of that goes with them.
>
> They can come back as they were until **{date}**, if their files do. {x} more files are gone, which are no asset's: they are forgotten.

**Buttons:** Cancel · Remove {n} assets

#### 1 asset

> Remove **1 asset** from the Library. Its file is gone from {path}. It is in an album, it is at a Location, it is edited and {x} named people are on it: all of that goes with it.
>
> It can come back as it was until **{date}**, if its file does.

**Buttons:** Cancel · Remove 1 asset

#### Only files that are no asset's

> Forget **{n} files** that are gone and are no asset's. Nothing leaves the Library.

> Forget **1 file** that is gone and is no asset's. Nothing leaves the Library.

**Buttons:** Cancel · Forget {n} files (or Forget 1 file)

#### How it changes

- The sentence about albums, Locations, Edits and people changes as in Delete External folder.
- The sentence about files that are no asset's: "1 more file is gone, which is no asset's: it is forgotten." / "{x} more files are gone, which are no asset's: they are forgotten." / left out when there are none.

**Snackbar:** "1 asset removed from {name}" · "{n} assets removed from {name}" · "The files of {name} that are gone are forgotten". Where files stay on hold, the External folder dialog opens instead (see **After a removal that left files on hold**).

**Refused, in the snackbar:** "The External folder is paused" · "The External folder is being scanned: try again when the scan is over" · "The External folder is unavailable, so nothing was done: {reason}"

### Accept the changed files on a Removal hold

Source: `altitude/views/htmx/external_folder_acceptance_dialog.scala.html`; the snackbar in `ExternalFolderController`. An Admin opens it with Accept … changed files… in the External folder dialog.

**Title:** Accept {n} changed files · Accept 1 changed file

#### Several assets, with named people, copies and gone files

> Make **{n} assets** anew from their files, which have other pictures now. What they show today is not kept. They stay in their albums, at their Locations and with their Edits.
>
> Their Faces are found anew. {x} named people are on them now, and what you corrected of the Faces is lost.
>
> {c} files are copies of other assets' now, so their assets stay as they were.
>
> The files that are gone stay on hold.

**Buttons:** Cancel · Accept {n} changed files

#### 1 asset

> Make **1 asset** anew from its file, which has another picture now. What it shows today is not kept. It stays in its albums, at its Locations and with its Edit.
>
> Its Faces are found anew. 1 named person is on it now, and what you corrected of the Faces is lost.

**Buttons:** Cancel · Accept 1 changed file

#### Every changed file is a copy

> 1 file is a copy of another asset's now, so its asset stays as it was.

> {c} files are copies of other assets' now, so their assets stay as they were.

#### How it changes

- `{n}` in the body is the number of changed files minus the copies. The title and button count all the changed files.
- The people sentence: "1 named person is on it now…", "1 named person is on them now…", "{x} named people are on it now…", "{x} named people are on them now, and what you corrected of the Faces is lost." It is left out when no named person is on them.
- "The files that are gone stay on hold." is shown only when files are also gone.

**Snackbar:** "1 changed file of {name} accepted" · "{n} changed files of {name} accepted". Its refusals are those of Remove the assets on a Removal hold.

### Purge now

Source: `altitude/views/htmx/purge_now_dialog.scala.html`, with `includes/asset_work.scala.html`; refusals in `altitude/src/altitude/core/Const.scala` and `ExternalFolderController`. An Admin opens it from an entry of the External folder history: "Purge now…" for all of an entry's assets that can still come back, or for one file's. It opens in place of the History dialog.

**Title:** Purge now

#### Several assets, their windows still running

> Purge **{n} assets** now. They can come back until **{date}** at the latest, if their files do. Of them, {a} are in albums, {b} are at Locations, {c} are edited and {x} named people are on them: all of that goes with them.
>
> After this, nothing brings them back: their files in {path} are new assets if they come back.

**Buttons:** Cancel · Purge {n} assets now

#### 1 asset, its window still running

> Purge **1 asset** now. It can come back until **{date}**, if its file does. It is in an album, it is at a Location, it is edited and {x} named people are on it: all of that goes with it.
>
> After this, nothing brings it back: its file in {path} is a new asset if it comes back.

**Buttons:** Cancel · Purge 1 asset now

#### Their windows have ended

The second sentence changes:
- 1 asset: "Its Recovery window ended on **{date}**, but its file could still bring it back."
- Several: "Their Recovery windows ended by **{date}**, but their files could still bring them back."

With several assets, `{date}` is the last of their windows to end. The sentence about albums, Locations, Edits and people changes as in Delete External folder.

**Snackbar:** "1 asset of {name} purged now" · "{n} assets of {name} purged now"

**Refused, in the snackbar as it opens:**
- These assets came back or were purged meanwhile, so there is nothing to purge
- The External folder was purged already, so there is nothing left to purge or restore

**Refused after Purge, over the entry in the History dialog that comes back:**
- The assets came back or were purged meanwhile, so nothing was purged: their entry shows what became of each
- The assets changed since they were counted, so nothing was purged: look at them again, then purge them now
- The External folder was purged already, so there is nothing left to purge or restore

### Purge now of a deleted External folder

Source: `altitude/views/htmx/purge_now_dialog.scala.html`. An Admin opens it with "Purge now…" on the entry of the deletion in the External folder history, under "All", while the folder can still be restored.

**Title:** Purge now

#### Several Recoverable assets

> Purge **{name}** now, deleted on **{date}**, with its **{n} Recoverable assets**. Of them, {a} are in albums, {b} are at Locations, {c} are edited and {x} named people are on them: all of that goes with them.
>
> After this it can no longer be restored, and nothing brings its assets back. Once the purge is done, it holds up no Watch folder any more.

**Buttons:** Cancel · Purge {name} now

#### 1 Recoverable asset

> Purge **{name}** now, deleted on **{date}**, with its **1 Recoverable asset**. It is in an album, it is at a Location, it is edited and {x} named people are on it: all of that goes with it.
>
> After this it can no longer be restored, and nothing brings its asset back. Once the purge is done, it holds up no Watch folder any more.

**Buttons:** Cancel · Purge {name} now

#### No Recoverable asset

> Purge **{name}** now, deleted on **{date}**. It has no Recoverable asset.
>
> After this it can no longer be restored. Once the purge is done, it holds up no Watch folder any more.

**Buttons:** Cancel · Purge {name} now

**Snackbar:** "{name} purged now, with 0 assets" · "{name} purged now, with 1 asset" · "{name} purged now, with {n} assets"

**Refused, over the History dialog that comes back, or in the snackbar as it opens:**
- The External folder was restored after this deletion, so nothing was purged
- The External folder was purged already, so there is nothing left to purge or restore

### Restore External folder

Source: `altitude/views/htmx/restore_external_folder_dialog.scala.html`; refusals in `altitude/src/altitude/core/Const.scala` and `ExternalFolderController`. An Admin opens it with "Restore…" on the entry of the deletion in the External folder history, under "All". It opens in place of the History dialog.

**Title:** Restore {name}

#### Several assets, not paused

> Restore **{name}**, deleted on **{date}**, with its **{n} assets** and their albums, Locations, Edits and Faces. A scan follows, which catches up with what changed in {path} meanwhile.
>
> It can be restored until **{until}**.

**Buttons:** Cancel · Restore

#### 1 asset, not paused

> Restore **{name}**, deleted on **{date}**, with its **1 asset** and its albums, Locations, Edit and Faces. A scan follows, which catches up with what changed in {path} meanwhile.
>
> It can be restored until **{until}**.

#### No assets, not paused

> Restore **{name}**, deleted on **{date}**. It has no assets to bring back. A scan follows, which catches up with what changed in {path} meanwhile.
>
> It can be restored until **{until}**.

#### Paused by an Admin

The second sentence is instead:

> It comes back paused, as it was: no scan runs until it is resumed.

#### Refused, under Restore

The dialog comes back with the reason in red at the end of its body, over Restore. Each sentence ends with a period:
- Another External folder or Watch folder holds the path: "{path error}. Edit or delete the other one first, then restore this one." `{path error}` is one of the path errors of the Add External folder form that say what the path overlaps, such as: This path is the External folder "{other}".
- Another holds the name: "{name error}. Rename or delete the other one first, then restore this one." `{name error}` is, for example, "An External folder already has this name at this level" or "Folder name already exists at this level".
- Both: "{path error}. {name error}. Edit or delete the other one first, then restore this one."
- The External folder's Recovery window has ended, so it can no longer be restored.
- The External folder was purged already, so there is nothing left to purge or restore.
- The External folder was restored already, so there is nothing to restore.
- An asset with the content of one of its assets was imported meanwhile, so nothing was restored: try again.

**Refused, in the snackbar as it opens:** the same last three sentences, without the period.

**Refused after Restore, once its purge is done:** the History dialog comes back with "The External folder was purged already, so there is nothing left to purge or restore" over the entry.

#### What the History dialog says after a Restore

The History dialog comes back with this notice at the top of its list. The entry of the deletion is open:

> **{name}** is restored, with **{n} assets**. A scan catches up with what changed in its directory meanwhile.
>
> {x} more stay Recoverable assets, as other assets have their contents now. Each comes back once no other asset has its content, within its Recovery window:
>
> - {path}
>   It stayed a Recoverable asset, as another asset has its content.
> - …
> - and {x} more, in the entry of the Restore

How it changes:
- "with **no assets**", "with **1 asset**"
- Paused: "It is paused, as it was: no scan runs until it is resumed."
- 1 stays: "1 more stays a Recoverable asset, as another asset has its content now. It comes back once no other asset has its content, within its Recovery window:"
- When none stay, the second paragraph and the list are left out. The list shows the first 20 files. "another asset" links to that asset in a new tab.

**Snackbar:** "{name} restored, with no assets" · "… with 1 asset" · "… with {n} assets". When assets stay Recoverable, it adds ": 1 more stays a Recoverable asset" or ": {x} more stay Recoverable assets".

### External folder history

Source: `altitude/views/htmx/external_history_dialog.scala.html`, `altitude/views/htmx/external_history.scala.html`, `altitude/views/htmx/external_history_files.scala.html`, `altitude/views/includes/external_history_reason.scala.html`, `altitude/views/includes/external_history_confirm.scala.html`, `altitude/views/includes/date_range_field.scala.html`; chips in `ExternalHistoryGroup` (`altitude/src/altitude/core/models/ExternalHistory.scala`). An Admin opens it from an External folder's ⋯ menu or with History in the band of its dialog, on that External folder's side. "External folder history" in the root folder's ⋯ menu opens it for the whole Library, with no toggle.

**Title:** External folder history

#### Its top

- **Toggle** (only when opened from an External folder): **All** · **{name} only**
- **Changes** (chips, all on as it opens; the last one on cannot be turned off): Removals · Removal holds · Path edits · Pauses · Availability · Deletions · Returns · Purges
- **Dates**: a range field with the placeholder "any time" and a "Clear Dates" button

The list follows. With nothing to show:

> No entries match.

**Buttons:** Show more (under the list, when more entries follow). The dialog has no band and no Cancel.

#### An entry

> {folder name} {folder path} *(under "All" only)*
>
> **What changed**, as below
>
> {time} · by {who}
>
> Why, as below *(when there is a reason)*
>
> {n} files *(or "Its files" when the count is not known yet: opens the list of files)*

`{who}` is the Admin's name as the account was then, "a scan", or "the daily purge".

#### What an entry says changed

- Removals:
  - **Removed the asset of 1 file** that was gone. / **Removed the assets of {n} files** that were gone.
  - **Removed the asset of 1 file** on hold. / **Removed the assets of {n} files** on hold. Either can be followed by: "1 file stayed on hold." or "{x} files stayed on hold."
  - **Removed nothing** on hold. {x} files stayed on hold.
- Removal holds:
  - **Put on a Removal hold.**
  - **The Removal hold ended**, as nothing on it was gone any more.
  - **Accepted 1 changed file**, as it is now. / **Accepted {n} changed files**, as they are now.
- Path edits:
  - **Path edited**, to {path}.
  - **The edited path proved right**: a scan found every original there.
- Pauses: **Paused.** / **Resumed.**
- Availability: **Unavailable.** / **Available again.**
- Deletions:
  - **Deleted**, with its 1 asset. / **Deleted**, with its {n} assets. / **Deleted**, with no assets.
  - **Restored**, with no assets. / **Restored**, with 1 asset. / **Restored**, with {n} assets. Either can be followed by: "1 more stayed a Recoverable asset, as another asset had its content." or "{x} more stayed Recoverable assets, as other assets had their contents."
- Returns:
  - **1 file came back**, and its asset with it. / **{n} files came back**, and their assets with them. Either can be followed by: "1 more file brought no asset back." or "{x} more files brought no asset back."
  - **1 file brought no asset back.** / **{n} files brought no asset back.**
- Purges:
  - **Purged 1 asset now.** / **Purged {n} assets now.**
  - **Purged 1 asset** at the end of its Recovery window. / **Purged {n} assets** at the end of their Recovery windows.

#### The entry of a deletion

While it can be restored:

> It can be restored until **{date}**.

**Buttons:** Restore… · Purge now…

Once its window has ended but its purge is not done yet:

> Its Recovery window ended on {date}, so it can no longer be restored.

Once it was purged now, nothing more is said.

#### Why, on an entry

Each reason is a sentence. An entry can have several.
- Why a Removal hold began. `{counted}` is ", counted with {r} files that the scans had removed within the day before" ("{r} assets" in the third), or nothing:
  - As many files were lost at once as the removal limit, or more{counted}.
  - More than half of all the files were lost at once{counted}.
  - More than half of the files that assets were made from were lost at once{counted}.
  - The path was edited, and the directory it leads to did not have all that was there before: it may have been the wrong one.
  - What was in {directory} was on another drive, which may have been away.
  - Another drive was mounted at {directory}: what was there before may have been there still, hidden below it.
  - It could not be told whether they were deleted: a file there may have been one of them, or they may have been in a directory that could not be read.
  - 1 more file had changed or was gone, and the scans did not know yet what became of it: with it, that may have been too many at once.
  - {x} more files had changed or were gone, and the scans did not know yet what became of them: with them, that may have been too many at once.
  - No rule held any more, but what was on hold stayed so until an Admin decided.
- Other causes:
  - The scans missed it from {time} on.
  - It was at {path} before.
  - {Status reason}. For example: "The path does not exist."
  - Its owner, {name}, was deactivated.
  - Its owner, {name}, was no longer an Admin.
  - It ended the Removal hold, and proved the edited path right. / It ended the Removal hold. / It proved the edited path right.
- Of Purge now:
  - The deleted External folder was purged with them, so it can no longer be restored.
  - Those of an earlier entry that could still come back.
- A reason the app no longer knows is shown as stored: its code, then each parameter as "(name: value, …)".

#### An entry's files

Opened by its "{n} files" disclosure. The first page of an entry that may still have Recoverable assets starts with:

> All of its assets that can still come back: **Purge now…**

With no files:

> No files

Each file:

> {path} · {what became of it} · **Purge now…** *(only while it can come back)*
> Why, as below

What became of it:
- No asset
- In the Library
- Came back {time}
- Removed {time}
- Removed again {time}
- Purged now {time}
- Purged {time}, as its Recovery window ended
- Purged
- Can come back until {date}
- Can still come back. Under it: "Its Recovery window ended on {date}, {why}.", where `{why}` is one of:
  - but its External folder is paused: a scan after it is resumed decides
  - but its directory cannot be read: its drive may be away
  - but its External folder is on a Removal hold, until you decide on it
  - but the edited path is not proven yet
  - but no scan has looked since: the next one decides
  - but the drive that had its file is away
  - but a directory that may have its file cannot be read
  - but a file there that may be it is to be read again
  - but a new file there that may be it is not read yet
  - and nothing holds it any more: the next daily purge takes it

Why, on a file:
- Stayed on hold, as it cannot be told whether it is there: it, or a directory above it, cannot be read, or is a link or an empty file now.
- Stayed on hold, as a file that may be it was not read yet: {path}.
- Stayed on hold, as its content is in the directory, and its asset cannot go there: {path}.
- Stayed on hold, as it may have been moved into a directory that cannot be read: {path}.
- Its asset came back with it, by its content.
- Its asset came back with it, by its name and its picture.
- No asset came back with it: {n} Recoverable assets have its content, or its name and its picture, and nothing tells which it is.
- It stayed a Recoverable asset, as another asset has its content. *(on a Restore)*
- Its asset did not come back: another asset has the content it was made from.
- Its asset did not come back: another asset has the content that the file has now.
- Its asset did not come back: an import of its content came first, the asset it made. *(or "…came first." when that asset is not known)*
- Its asset did not come back: by then it had come back with another file, or was purged.

"another asset" and "the asset it made" link to that asset in a new tab.

**Buttons:** Show more (under the files, when more follow)

#### What a screen reader is told

- Purge now… and Restore… carry what they act on: "{name}", "all of its assets that can still come back", or "the asset of {path}".
- After a filter changes: "No entries match", "1 entry" or "{n} entries".
- After Show more: "1 more entry shown" / "{n} more entries shown", and for files "1 more file shown" / "{n} more files shown".

**Snackbar, when a read fails:** "Error for request to {path}. HTTP {status}" · "Error for request to {path}. No answer from the server"
