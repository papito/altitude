# Dialogs

The full text of every dialog in the app, as it reads today, with each permutation spelled out. A change to a dialog's words
changes this file too.

- `{…}` is filled in at runtime: `{name}`, `{n}`, `{x}` and `{y}` for names and counts, `{path}` for a path on the server,
  `{date}` for a day in the viewer's date format, `{interval}` for a scan interval such as "5 min", "1 h" or "1 h 30 min".
- **Bold** in a message is bold in the app. A `>` quote is the body text, one paragraph for each quoted paragraph.
- Buttons are listed in the order they appear: Cancel first and the main action last. A button names its action, never how
  many assets it takes. They are listed once for a dialog, and again under a case only where they differ. Cancel is listed
  even where a popover hides it.
- A dialog with nothing to act on has no buttons at all: the × and Escape close it.
- A dialog that confirms an action asks it as a question; what follows from it is said in the future tense.

## Shared errors

Dialogs below name these sets in bold.

- **Name errors:** This field is required · Value is longer than 250 characters · Remove any control characters · Value is too long
- **Folder name errors:** the Name errors, then Folder already exists at this level · A Triaged folder already has this name at this level · An External folder already has this name at this level
- **Location name errors:** the Name errors, then Location name already exists · A Triaged Location already has this name · A Triaged Category already has this name
- **Parent folder errors:** The parent folder does not exist · The parent folder is in the Trash · An External folder is read-only and cannot be altered or moved into a managed folder.
- **Path errors**, under Path on the server in the Watch folder and External folder forms:
  - As it is typed: This field is required · Remove any control characters · Enter an absolute path, one that starts at the root of the file system · This path is longer than 2600 bytes · This is not a path
  - As the server finds it: There is no such directory on the server · This is not a directory · The server cannot read this directory · This path overlaps a directory where the app keeps its own files
  - Where it overlaps a directory already in use:
    - This path is the Watch folder "{name}"
    - This path is inside the Watch folder "{name}" ({path})
    - The Watch folder "{name}" ({path}) is inside this path
    - This path is the External folder "{name}"
    - This path is inside the External folder "{name}" ({path})
    - The External folder "{name}" ({path}) is inside this path
  - Where it overlaps a deleted External folder, one of these:
    - This path is the deleted External folder "{name}"
    - This path is inside the deleted External folder "{name}" ({path})
    - The deleted External folder "{name}" ({path}) is inside this path

    then one of these, joined straight on:
    - While it can be restored: `. It can be restored until {date}: purge it now in the External folder history to use this path sooner`
    - Once it was purged now, or its window has ended: `. It is being purged: try again in a while`

    For example: This path is the deleted External folder "Old drive". It can be restored until Jan 16: purge it now in the External folder history to use this path sooner
  - Where the other Watch folder or External folder belongs to another Library, ` of the Library "{library}"` follows its name, or its path where the path is shown. For example: This path is inside the Watch folder "Phone" (/mnt/phone) of the Library "Family"
- **Any dialog**, in the snackbar: "The request did not complete. Please try again." where no answer came, and "The request was rejected" where a refusal comes after its dialog closed.

## 1. Batch ops and the dialogs that choose a target

### Batch op confirmation: what every op shares

It opens after Select all, for an op on everything the search matches. Purge and Restore also open it for picked assets, and Move out of Triage opens it with nothing selected.

The body is a single paragraph: the op's question for 1 or several assets, then, for Move and Move to Trash only, what they leave
beside it, where they leave any. No other op mentions the Exclusions.

- **Ignored** (Move and Move to Trash): "**Ignored**: {x} excluded and {y} in External folders.", each part only where it applies:
  "**Ignored**: {x} excluded.", "**Ignored**: {y} in External folders."; 1 reads "1 excluded" and "1 in an External folder".
- Restore and Purge count only the picked assets still in the Trash, and say nothing of those that left it.

**Snackbars**, for picked assets as after Select all. `{assets}` is "Asset", "Assets", "{n} assets" or "No assets":

- Move: "{assets} moved to folder "{name}"" · "{assets} moved to the root folder"
- Move to Trash: "{assets} moved to Trash"
- Restore: "{assets} restored"
- Purge: "{assets} permanently deleted"
- Remove from album: "{assets} removed from album "{name}""
- Remove from location: "{assets} removed from Location "{name}""
- Move out of Triage: "Moved 1 asset out of Triage" · "Moved {n} assets out of Triage" · "No assets moved out of Triage"

What an op left follows after "; ", or stands alone where it did nothing:

- "{n} not moved: an asset with the same content exists" · "{n} not restored: an asset with the same content exists"
- "one asset is in an External folder and cannot be moved" · "{n} assets are in External folders and cannot be moved", and "moved to Trash" for Move to Trash
- With External assets alone, the "There is nothing to move." and "There is nothing to move to Trash." sentences of the dialogs.

**Errors, in the snackbar:** "Error moving assets: {error}" · "Error moving assets to Trash: {error}" · "Error moving assets out of Triage: {error}" · "Error removing assets from album: {error}" · "Error removing assets from a Location: {error}"

**Refused, in the snackbar:**

- There is nothing to move: an asset of an External folder stays where its file is *(External assets alone, to a new folder)*
- The destination folder is in the Trash
- The results of a description are not acted on as a whole: pick the assets instead
- Only a search of Triage is moved out of Triage as a whole
- The assets changed since they were counted, so nothing was deleted: search again, then purge
- An asset with the same content was imported meanwhile, so nothing was taken out of the Trash: try again

### Move to folder (a drop on a folder)

Opens when assets are dropped on a folder in the explorer after Select all.

**Title:** Move to folder

**Buttons:** Cancel · Move

#### 1 asset

> Move **1 asset** to **"{name}"**?

#### Several assets

> Move **{n} assets** to **"{name}"**?

#### Several assets, some excluded, some in External folders (the fullest case)

> Move **{n} assets** to **"{name}"**? **Ignored**: {x} excluded and {y} in External folders.

#### To the root folder

> Move **1 asset** to the root folder?

> Move **{n} assets** to the root folder?

#### Nothing to move

> There is nothing to move.

With External assets alone:

> There is nothing to move. One asset is in an External folder and cannot be moved.

> There is nothing to move. {x} assets are in External folders and cannot be moved.

### Move to Trash

Opens from Move to Trash after Select all.

**Title:** Move to Trash

**Buttons:** Cancel · Move to Trash

#### 1 asset

> Move **1 asset** to Trash?

#### Several assets

> Move **{n} assets** to Trash?

#### Several assets, some excluded, some in External folders (the fullest case)

> Move **{n} assets** to Trash? **Ignored**: {x} excluded and {y} in External folders.

#### Nothing to move to Trash

> There is nothing to move to Trash.

With External assets alone:

> There is nothing to move to Trash. One asset is in an External folder and cannot be moved to Trash.

> There is nothing to move to Trash. {x} assets are in External folders and cannot be moved to Trash.

### Restore assets

Opens in the Trash from Restore, after Select all or for picked assets.

**Title:** Restore assets

**Buttons:** Cancel · Restore

#### 1 asset

> Restore **1 asset**?

#### Several assets

> Restore **{n} assets**?

#### Nothing to restore, after Select all

> There is nothing to restore.

#### Nothing to restore, the only picked asset has left the Trash

> The asset is not in the Trash anymore.

#### Nothing to restore, all the picked assets have left the Trash

> None of the assets is in the Trash anymore.

### Purge assets

Opens in the Trash from Purge, after Select all or for picked assets.

**Title:** Purge assets

**Buttons:** Cancel · Delete

#### 1 asset

> Delete **1 asset** permanently?

#### Several assets

> Delete **{n} assets** permanently?

#### Nothing to delete, after Select all

> There is nothing to delete.

#### Nothing to delete, the only picked asset has left the Trash

> The asset is not in the Trash anymore.

#### Nothing to delete, all the picked assets have left the Trash

> None of the assets is in the Trash anymore.

### Remove from album

Opens from Remove from album, while an album is viewed, after Select all.

**Title:** Remove from album

**Buttons:** Cancel · Remove

#### 1 asset

> Remove **1 asset reference** from album **"{name}"**?

#### Several assets

> Remove **{n} asset references** from album **"{name}"**?

#### Nothing to remove

> There is nothing to remove.

### Remove from location

Opens from Remove from location, while one Location is viewed, after Select all.

**Title:** Remove from location

**Buttons:** Cancel · Remove

#### 1 asset

> Remove **1 asset reference** from Location **"{name}"**?

#### Several assets

> Remove **{n} asset references** from Location **"{name}"**?

#### Nothing to remove

> There is nothing to remove.

### Move out of Triage

Opens in Triage after Select all, or with nothing selected.

**Title:** Move out of Triage

**Buttons:** Cancel · Move out of Triage

#### 1 asset

> Move **1 asset** out of Triage into the main Library?

#### Several assets

> Move **{n} assets** out of Triage into the main Library?

#### Nothing to move out of Triage

> There is nothing to move out of Triage.

### Move to folder (the Move to menu)

Opens from Move to… › Folder in the toolbar of the selection.

**Title:** Move to folder

**Buttons:** Cancel · Move

#### Picked assets

No sentence, only the folder chooser (see **Fields**).

#### After Select all, 1 asset

> Move **1 asset**?

#### After Select all, several assets

> Move all **{n} assets**?

#### After Select all, several assets, some excluded, some in External folders (the fullest case)

> Move **{n} assets**?

"all" is dropped only where some are in External folders.

#### After Select all, nothing to move

> There is nothing to move.

With External assets alone:

> There is nothing to move. One asset is in an External folder and cannot be moved.

> There is nothing to move. {x} assets are in External folders and cannot be moved.

No folder chooser.

**Fields:**

- "Recent", over a list read aloud as "Recent destinations"
- A filter box, placeholder and label "Filter folders", with a New folder button beside it. With no match: "No folders match"
- The folder tree, read aloud as "Folders": the root folder's row is "/", tooltip "The root folder"; a Triaged folder is read aloud as "{name}, Triaged folder"; a branch's button as "Subfolders of {name}"
- A new folder's row: a radio read aloud as "New folder", a field with placeholder and label "New folder name", and a × with the tooltip "Take the new folder away"
- Destination: "Choose a folder", "Name the new folder", or "{folder above} › **{name}**"

**Errors:**

- Under the new folder's name: **Folder name errors**
- Under the Destination (the folder it was to go in): **Parent folder errors**

### Add to album

Opens from Move to… › Album in the toolbar of the selection.

**Title:** Add to album

**Buttons:** Cancel · Add

#### Picked assets

No sentence, only the album field.

#### After Select all, 1 asset

> Add 1 asset to the album?

#### After Select all, several assets

> Add all {n} assets to the album?

#### After Select all, nothing to add

> There is nothing to add.

No field.

**Fields:**

- A drop-down of every album by name (screen readers: "Album"), its last option "New album…".
- With "New album…" chosen, or where there is no album yet: a text field, placeholder "New album name".

**Errors:**

- Under the new album's name: **Name errors** · Album already exists
- Under the album field: the reason an album chosen is no longer there.
- Over the form, for picked assets the page sent none of: "This field is required".

**Snackbar:** "{assets} added to album "{name}"" · "Already in album "{name}"" · "Error adding assets to album: {error}"

### Add to location

Opens from Move to… › Location in the toolbar of the selection.

**Title:** Add to location

**Buttons:** Cancel · Add

#### Picked assets

No sentence, only the Location field.

#### After Select all, 1 asset

> Add 1 asset to the Location?

#### After Select all, several assets

> Add all {n} assets to the Location?

#### After Select all, nothing to add

> There is nothing to add.

No field.

**Fields:**

- A drop-down of the Locations (screen readers: "Location"), each "{category} › {name}", or "{name}" for one in no category. Where there is no Location the drop-down is empty and Add is disabled.

**Errors:**

- Under the Location field: the reason a Location chosen cannot take the assets, or is no longer there.
- Over the form, for picked assets the page sent none of: "This field is required".

**Snackbar:** "{assets} added to Location "{name}"" · "Already in Location "{name}"" · "Error adding assets to a Location: {error}"

### Move to category

Opens from "Move to category" in a Location's ⋯ menu in the explorer.

**Title:** Move to category

> Move Location **"{name}"** into the category?

**Fields:**

- A drop-down (screen readers: "Category"): "(none)" first, then every category by name.

**Errors:**

- Under the drop-down: the reason the move is refused, or that the category chosen is no longer there.

**Buttons:** Cancel · Move

### Empty Trash

Opens from the "Empty Trash" button at the top of the Trash.

**Title:** Empty Trash

> Delete everything in the Trash permanently?

**Buttons:** Cancel · Delete everything permanently

After it, the Trash reads "Items have been purged".

## 2. Folders, albums, Locations, People and the Edit panel

### Add folder

Opens from "Add folder" over the folder tree, or in a folder's ⋯ menu.

**Buttons:** Cancel · Add

#### One folder (as it opens)

**Title:** Add folder

**Fields:**
- One name field (read aloud as "Folder name"), placeholder "New folder name"
- Link under it: Add multiple

#### Several folders (after Add multiple)

**Title:** Add folders

**Fields:**
- Five name fields (read aloud as "Folder name", "Folder name 2" … "Folder name 5"), each with the placeholder "New folder name".
- No Add multiple link.

**Errors:**
- Under each refused name: **Folder name errors** · This name is already in the list *(a name that an earlier field of the same add has)*
- Once, under the names, of the folder it is added in: **Parent folder errors**

**Snackbar**, where a name was a Triaged folder's: "Triaged folder "{name}" already existed and is now in Browse" · "Triaged folders "{a}", "{b}" and "{c}" already existed and are now in Browse" (no comma before "and")

### Rename folder

Opens from Rename in a folder's ⋯ menu.

**Title:** Rename folder

**Fields:** One name field (read aloud as "Folder name"), placeholder "New folder name".

**Buttons:** Cancel · Rename

**Errors** (under the name): **Folder name errors**

### Delete folder

Opens from Delete in a folder's ⋯ menu.

**Title:** Delete folder

**Buttons:** Cancel · Delete

#### No Watch folder sorts into it

> Delete folder **"{name}"** and the folders in it? Their assets will go to the Trash.

#### 1 Watch folder sorts into it, or into a folder below it

> Delete folder **"{name}"** and the folders in it? Their assets will go to the Trash.
>
> ⚠ The Watch folder **{watch folder}** sorts its files into this folder. It will pause until the folder is restored, or until an Admin gives it another destination.

#### Several Watch folders sort into it

> Delete folder **"{name}"** and the folders in it? Their assets will go to the Trash.
>
> ⚠ The Watch folders **{a}**, **{b}**, **{c}** sort their files into this folder. They will pause until the folder is restored, or until an Admin gives them another destination.

The Watch folders' names are joined by commas only, with no "and" before the last.

**Snackbar:** "Folder "{name}" deleted"

### Add album

Opens from "Add album" in the Albums tab.

**Title:** Add album

**Fields:** One name field (read aloud as "Album name"), placeholder "New album name".

**Buttons:** Cancel · Add

**Errors** (under the name): **Name errors** · Album already exists

### Rename album

Opens from Rename in an album's ⋯ menu.

**Title:** Rename album

**Fields:** One name field (read aloud as "Album name"), placeholder "New album name".

**Buttons:** Cancel · Rename

**Errors** (under the name): as Add album's.

### Delete album

Opens from Delete in an album's ⋯ menu.

**Title:** Delete album

> Delete album **"{name}"**?

**Buttons:** Cancel · Delete

**Snackbar:** "Album "{name}" deleted"

### Add location

Opens from "Add location" in the Locations tab, or "Add your first location" where there are none.

**Title:** Add location

**Fields:**
- Name (a labeled field, no placeholder)
- Category: a select whose first option is "(none)", then every category by name
- Search places *(only where the place search is turned on in Settings)*: a field with the placeholder "Place name", and a Search button. Under it the places found, each by its label, or "No places found".
- The map, where the pin is placed
- Under the map, where the pin is: "No pin yet", then "{latitude}, {longitude}" once it is placed

**Buttons:** Cancel · Add

**Errors:**
- Under the name: **Location name errors**
- Under Category: the reason the category is refused, or that it is no longer there.
- Under the map: Place the pin on the map

**Snackbar:** "Place search failed: {error}". Where the name was a Triaged Location's: "Triaged Location "{name}" already existed and is now in Browse. It kept its pin and Category." or "… It kept its pin and stays at the top level."

### Add category

Opens from "Add category" in the Locations tab.

**Title:** Add category

**Fields:** One name field (read aloud as "Category name"), placeholder "New category name".

**Buttons:** Cancel · Add

**Errors** (under the name): **Location name errors** *("Location name already exists" for a category too)*

**Snackbar**, where the name was a Triaged Category's: "Triaged Category "{name}" already existed and is now in Browse"

### Rename location and Rename category

Opens from Rename in a Location's or a category's ⋯ menu.

**Buttons:** Cancel · Rename

**Errors** (under the name, both): as Add category's.

#### Location

**Title:** Rename location

**Fields:** One name field (read aloud as "Location name"), placeholder "New location name".

#### Category

**Title:** Rename category

**Fields:** One name field (read aloud as "Category name"), placeholder "New category name".

### Delete location and Delete category

Opens from Delete in a Location's or a category's ⋯ menu.

**Buttons:** Cancel · Delete

#### Location

**Title:** Delete location

> Delete Location **"{name}"**?

#### Category

**Title:** Delete category

> Delete category **"{name}"**? Its Locations will move to the top level, and their assets will not be affected.

**Snackbar** (both): ""{name}" deleted"

### Rename person

Opens from the pencil beside a person in the People tab.

**Title:** Rename person

**Fields:** One name field (read aloud as "Person name"), placeholder "New person name".

**Buttons:** Cancel · Rename

**Errors** (under the name):
- This field is required
- Value should be at least 2 characters long
- Value is longer than 80 characters
- Remove any control characters
- Value is too long
- Unknown N names are reserved
- Person by that name already exists

#### The name is another person's

> {other} already exists. [Merge into {other}…]

#### The name is a hidden person's

> {other} already exists and is hidden. [Merge into {other}…]

The button "Merge into {other}…" shows only to an account that holds Organize.

### Merge people

Opens when one person is dropped on another in the People tab, or from "Merge into {other}…" in Rename person.

**Title:** Merge people

> [face] {source name} ({n} instances) → [face] {destination name} ({n} instances)

The faces are read aloud as "Source person face for {name}" and "Destination person face for {name}".

**Buttons:** Cancel · Merge

**Snackbar:** "Person merged successfully"

### Change cover image

Opens from a click on a person's cover in the title over their results, for an account that holds Organize.

**Title:** Change cover image

> Best faces for **{name}**

Under it, up to 24 of the person's faces, each read aloud as "Face option for {name}".

**Buttons:** none

### Changes not saved (the Edit panel)

Opens when the Edit panel is closed or Asset detail is left with an Edit not saved.

**Title:** Changes not saved

**Buttons:** Keep editing · Discard · Save

#### Changes held, not yet saved

> Save the changes to this photo?

#### A save still on its way after a second

> Save the last change to this photo?

## 3. Accounts, Libraries, Watch folders and View settings

### Add User

Opens from Add User on the Users page.

**Title:** Add User

**Fields:**

- Name
- Username
- Email
- Password, with two buttons beside it: Generate · Show (it reads Hide while the password is shown)
- Confirm password
- **Account type**, one card for each type the creator may give, each with its name and description:
  - Admin: Every Permission in every Library, and the accounts and Settings
  - User: The Permissions chosen in each Library
  - Guest: Browses the Libraries shared with it

Shown to an Admin only, while User or Guest is chosen:

- A switch: Create Libraries (User only)
- A switch: Access to every new Library, followed by a chip for each Permission (User only): Import · Curate own · Curate all · Organize · Edit metadata · Create Users · Create Guests · Trash · Purge · Edit images

While Admin is chosen, in place of the Libraries:

> An Admin will hold every Permission in every Library, with no grant.

While User or Guest is chosen, the Libraries table. Its header reads: Library · All · then a column for each Permission the creator may pass on (the labels above). Each column header's tooltip reads "Toggle {permission} in every Library chosen". Each row has a checkbox with the Library's name, an **All** button (screen-reader name "Every Permission in {library}"), and a checkbox for each Permission (screen-reader name "{permission} in {library}"). For a Guest only the Library column shows.

Where the creator may give no Library at all, in place of the table:

> There is no Library you may give access to.

Once the account has as many Libraries as it may hold:

> An account can be given access to at most 35 Libraries.

**Buttons:** Cancel · Add User

**Errors** (under the field they concern):

- Name: Value should be at least 2 characters long · Value is longer than 80 characters · Remove any control characters · Value is too long
- Username: This field is required · Use 3 to 32 letters, digits, dots, underscores or hyphens · Another account has this username
- Email: This field is required · Value is longer than 80 characters · Value should be at least 3 characters long · Enter a valid email address · Another account has this email address
- Password: Use 8 to 50 characters
- Confirm password: Passwords do not match
- Account type: Choose an account type
- Libraries: Choose at least one Library · An account can be given access to at most 35 Libraries

**Snackbar:** "{name} added"

### Edit account

Opens from an account's Edit on the Users page.

**Title:** Edit {name}

The same as Add User, without the two password fields, with the account's current values filled in.

**Buttons:** Cancel · Save

**Errors:** those of Add User but the password's, and:

- Account type, where an Admin edits their own account: You cannot deactivate, delete or demote your own account
- Under the whole form, where the account changed after the form was opened: This account was changed since you opened it. Reopen it to see the change.

**Snackbar:** "{name} saved"

### Set password

An Admin opens it from an account's Set password on the Users page.

**Title:** Set the password of {name}

**Fields:**

- New password (screen-reader label only), with two buttons beside it: Generate · Show (it reads Hide while the password is shown)

**Buttons:** Cancel · Set password

**Errors:**

- New password: Use 8 to 50 characters

**Snackbar:** "The password of {name} is set"

### Delete account

An Admin opens it from an account's Delete on the Users page.

**Title:** Delete {name}

**Buttons:** Cancel · Delete

#### No assets

> Delete {name} (@{username}) for good? They own no assets.

#### 1 asset

> Delete {name} (@{username}) for good? Their 1 asset will move to you, in every Library.

#### Several assets

> Delete {name} (@{username}) for good? Their {n} assets will move to you, in every Library.

**Snackbar:** "{name} deleted"

### Your account

Opens from the account button in the nav.

**Title:** Your account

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

- **Type:** Admin, User or Guest, with its description as in Add User.
- **What this account holds in this Library:**
  - An Admin: Every Permission
  - An account holding no Permission here: Access only
  - Otherwise: one chip for each Permission held, such as Import · Organize · Trash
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

Opens from Change password… in Your account.

**Title:** Change password

**Fields:**

- Current password
- New password
- New password again

**Buttons:** Cancel · Change password

**Errors:**

- Current password: This is not your current password
- New password: Use 8 to 50 characters
- New password again: Passwords do not match

**Snackbar:** "Your password is changed"

### New library

Opens from "New library…", the last entry of the nav's Library menu.

**Title:** New library

**Fields:**

- A field with the placeholder "Library name" and no visible label

**Buttons:** Cancel · Create

**Errors:**

- Enter a name for the library
- Remove any control characters
- Use at least 2 characters
- Use at most 80 characters
- Value is too long
- A library named “{name}” already exists

### Add Watch folder

An Admin opens it from Add Watch folder on the Import page.

**Title:** Add Watch folder

#### Both switches off

**Source**

- Name
- Path on the server, with help text under it:

> It will be scanned with its subfolders every {interval}, and at startup for anything that arrived meanwhile.

**Destination**

- A switch: Keep folder structure

> Files will land in Triage.

**After import**

- A switch: Delete imported files

> It will import as you: the assets it imports will belong to your account.

**Buttons:** Cancel · Save

#### With "Keep folder structure" on

"Files will land in Triage." is replaced by a folder field:

- **into**, with the placeholder "choose a folder"

> The folders under the path will be mirrored under this folder.

#### With "Delete imported files" on

A red notice shows under the switch. Its first two sentences are one of these; its last two are always the same.

No files:

> **No files are in this folder now.** Once a file arrives and is imported, it will be deleted. A file whose content the Library already has will be deleted too. Unsupported and failed files will stay, and so will a file that an External folder may have.

1 file:

> **1 file is in this folder now.** Once the file is imported, it will be deleted. A file whose content the Library already has will be deleted too. Unsupported and failed files will stay, and so will a file that an External folder may have.

Several files:

> **{n} files are in this folder now.** Once the files are imported, they will be deleted. A file whose content the Library already has will be deleted too. Unsupported and failed files will stay, and so will a file that an External folder may have.

A path that cannot be a Watch folder's:

> **The files in this folder will be deleted.** Each will be deleted from the server once it is imported. A file whose content the Library already has will be deleted too. Unsupported and failed files will stay, and so will a file that an External folder may have.

**Buttons:** Cancel · Save and delete imported files

Where the files cannot be counted, in the snackbar: "Could not count the files of the folder: {error}"

**Errors:**

- Name: This field is required · Remove any control characters · Value is longer than 80 characters · Value is too long
- Path on the server: **Path errors**, and The server cannot write to this directory, so it cannot delete imported files
- Destination:
  - With "Keep folder structure" on and no folder chosen: Choose the folder to sort into
  - A folder that is in the Trash: The destination folder is in the Trash
  - A folder of an External folder: An External folder is read-only and cannot be altered or moved into a managed folder.

**Snackbar:** "Watch folder {name} added"

### Edit Watch folder

An Admin opens it from a Watch folder's Edit on the Import page.

**Title:** Edit {name}

The same as Add Watch folder in every permutation, with the Watch folder's values filled in.

**Buttons:** Cancel · Save, or Cancel · Save and delete imported files while "Delete imported files" is on

**Errors:** those of Add Watch folder.

**Snackbar:** "Watch folder {name} saved"

### Remove Watch folder

An Admin opens it from a Watch folder's Remove on the Import page.

**Title:** Remove {name}

> Stop scanning {path}?

**Buttons:** Cancel · Remove

**Snackbar:** "Watch folder {name} removed"

### View settings

Opens from the ⚙ View button over the results. A panel with no title and no buttons.

Switches in the left column:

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

## 4. External folders

### Add External folder and Edit External folder

An Admin opens Add from the explorer's Add External folder button, and Edit from an External folder's ⋯ menu or the Edit… button in its dialog.

**Title:** Add External folder · Edit External folder

**Fields:**
- **Path on the server**
- **Name**

**Buttons:** Cancel · Save

#### Add External folder

An info notice opens the form:

> The directory and its subfolders will be mirrored in read-only mode. It will be scanned every {interval}, and at startup.

#### Edit External folder

An info notice opens the form:

> If the directory was moved, enter where it is now. The asset metadata will stay. It will be scanned every {interval}, and at startup.

**Errors:**
- Under Path on the server: **Path errors**
- Under Name: **Folder name errors**

**Snackbar after Save:** "External folder {name} added: its files show as they are read" (Add) · "External folder {name} saved" (Edit)

### External folder

An Admin opens it from an External folder's ⋯ menu.

**Title:** External folder

Under the title is the External folder's name, with a status chip: **Available**, **Scanning now**, **Paused**, **Unavailable** or **On hold**.

**Buttons:** Scan now · Pause · Read again · History · Edit… *(Read again only where files failed or are unsupported)*

**Snackbars of the band:** "Scanning {name}" · "{name} paused" · "{name} resumed" · "1 file of {name} is read again" · "{n} files of {name} are read again", followed by " once it is resumed" while it is paused

It can open with a warning notice in place of what was asked for:

- The hold is over: nothing is left to decide on.
- This part of the hold is over. What is left to decide on is below.
- The files changed since you were shown them, so nothing was done. This is how it is now: look again, then decide.

#### Available

The details:

> Path {path}
>
> Scanned {time}, then every {interval} *(or "Not scanned yet")*
>
> Changes {why} *(only where changes are not watched)*
>
> Files
> - **{n}** indexed
> - **{n}** found, not read yet
> - **{n}** rewritten, not refreshed yet
> - **{n}** already in the Library
> - **{n}** unsupported, or cannot be decoded
> - **{n}** failed
> - **{n}** gone but recoverable for the next {days} days.
>
> Note {note} *(only where the last scan left one)*
>
> Not read *(a list read aloud as "Directories that could not be read", ending in "and {x} more")*

Each count but indexed shows only where it is not 0. "1 day" where it is one. On a hold, the gone files read "**{n}** gone, on hold".

Changes, where a change waits for the scan:
- Noticed by the scan every {interval} only, as the system lets the server watch no more directories.
- Noticed by the scan every {interval} only for now, as it takes long to have all the directories watched.
- Noticed by the scan every {interval} only, as the directory cannot be watched.
- Noticed by the scan every {interval} only in some of its directories, as the system lets the server watch no more of them.
- Noticed by the scan every {interval} only in some of its directories, as those cannot be watched.

Note, as the last scan left it:
- A directory could not be read, the rest is scanned: {path}.
- {n} directories could not be read, the rest is scanned; the first: {path}.
- A file's path is longer than {limit} bytes and is skipped, the rest is scanned: {path}.
- {n} files' paths are longer than {limit} bytes and are skipped, the rest is scanned; the first: {path}.
- A file's name reads as another file's and is skipped, the rest is scanned: {path}.
- {n} files' names read as other files' and are skipped, the rest is scanned; the first: {path}.
- The file of an asset has changed and cannot be read as an image or a video: {path}.
- The files of {n} assets have changed and cannot be read as images or videos, the first: {path}.
- The file of an asset is a copy of another asset's now, so the asset stays as it was: {path}.
- The files of {n} assets are copies of other assets' now, so these assets stay as they were, the first: {path}.
- The file of an asset is empty, or behind a symbolic link, and is not read: {path}.
- The files of {n} assets are empty, or behind a symbolic link, and are not read, the first: {path}.

#### Scanning now

> Refresh the Library to see newly indexed files.

Then the details. Scan now is disabled.

#### Paused

With the reason it is paused for its owner:

> The owner was deactivated. Scans will continue once you resume it, under your ownership.

The other reason is "The owner is no longer an Admin."

Paused by an Admin, with no reason stored:

> No scan will run until it is resumed, and its assets will stay as they are.

Then the details. Scanned shows {time} alone, with no "then every …".

**Buttons:** Scan now (disabled) · Resume · Read again · History · Edit…

#### Unavailable

> **The path does not exist.** Its assets will stay, with their Previews, and everything made of them. Each scan will look for the directory again.

The bold reason is one of these:
- The path does not exist.
- The path is not a directory.
- The path is not readable.
- The path overlaps a directory where the app keeps its own files.
- The path holds a directory of the app's own data: {path}.
- The path overlaps a Watch folder.
- The path overlaps another External folder.
- The directory is empty, though it held files: its volume may not be mounted.

Then the details.

#### The path was edited, and no Removal hold is on

Shown after any status sentence:

> The path was edited. Until a scan has found every file of its assets there, nothing will be removed or replaced without asking you.

#### On a Removal hold, files gone and files with another picture

A warning notice, after any status sentence and before the details, here at its fullest:

> **The files of {n} assets are gone** from the directory. {x} more files that are no asset's are gone too. **{c} files have another picture** than their assets were made from. Nothing will be removed or replaced until you decide.
>
> {why}
>
> If the files are only away, put them back: mount the drive again, or edit the path to where they are now. The hold will then end by itself with the next scan. Assets that you remove can come back until **{date}**, if their files do.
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

The first paragraph names only what applies:
- "**The file of 1 asset is gone** from the directory."
- "1 more file that is no asset's is gone too."; with no asset gone: "1 file that is no asset's is gone." · "{x} files that are no asset's are gone."
- "**1 file has another picture** than its asset was made from."

`{why}` is one paragraph for each reason. `{so}` is "remove", "replace" or "remove or replace", by what is on hold. `{counted}` is ", counted with {r} files that they removed within the last day" ("{r} assets" in the third), or nothing:
- That is many at once: the scans ask before they {so} {limit} files or more{counted}.
- That is more than half of the files there were, and the scans ask before they {so} so much{counted}.
- Of the files that assets were made from, that is more than half, and the scans ask before they {so} so much{counted}.
- The path was edited, and the directory it leads to does not have all that was there before: it may be the wrong one.
- What was in {directory} was on another drive, which was mounted there and may be away.
- Another drive is mounted at {directory} now. What was there before may still be there, hidden below it.
- It cannot be told whether it was deleted: a file that is there may be the same one, or it may be in a directory that cannot be read. / It cannot be told whether they were deleted: a file that is there may be one of them, or they may be in a directory that cannot be read.
- 1 more file has changed or is gone, and the scans do not know yet what became of it. With it that may be so much at once that they ask before they {so} any. / {x} more files have changed or are gone, and the scans do not know yet what became of them. With them that may be so much at once that they ask before they {so} any.
- The scans would not ask about this one file any more, but what is on hold waits for you. / The scans would not ask about so few files any more, but what is on hold waits for you.
- It waits for your decision. / They wait for your decision.

The third paragraph changes:
- 1 file gone: "If the file is only away, put it back: mount the drive again, or edit the path to where it is now."
- Only files with another picture: "To keep the asset as it is, put the old file back, or edit the path if this is the wrong directory." · "To keep the assets as they are, put the old files back, or edit the path if this is the wrong directory."
- 1 asset: "An asset that you remove can come back until **{date}**, if its file does."; with no asset, no such sentence.

While it is paused or its directory cannot be read, under the lists: "You can decide once it is resumed." · "You can decide once its directory can be read again."

**Hold buttons** (under the lists): Remove assets… where assets are gone, or Forget files… where only files that are no asset's are gone · Accept changed files… where files have another picture

#### After a removal that left files on hold

A warning over everything else, then the hold as it is now:

> **{n} assets were removed.** They can come back until **{date}**, if their files do. {x} files will stay on hold, as it is not certain that they are gone:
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

The list is read aloud as "Files that stay on hold".

How the first line changes:
- "**Nothing was removed.**", with no "can come back" sentence
- "**1 asset was removed.** It can come back until **{date}**, if its file does."
- "1 file will stay on hold, as it is not certain that it is gone:"

The snackbar says "{n} assets removed from {name}: {x} files stay on hold", or "Nothing removed from {name}: 1 file stays on hold".

### Delete External folder

An Admin opens it from an External folder's ⋯ menu.

**Title:** Delete {name}

**Buttons:** Cancel · Delete

#### Several assets

> Delete **{name}**? Its **{n} assets** will leave the Library. Of them, {a} are in albums, {b} are at Locations, {c} are edited and {x} named people are tagged in them.
>
> You can restore it from the External folder history until **{date}**. After that, they will be purged.
>
> Until then, no Watch folder will delete imported files while its drive is away. Purge it now in the External folder history to end that sooner.
>
> The files in {path} will not be touched. If you add the directory again instead, its files will be added as new assets.

#### 1 asset

> Delete **{name}**? Its **1 asset** will leave the Library. It is in an album, it is at a Location, it is edited and {x} named people are tagged in it.
>
> You can restore it from the External folder history until **{date}**. After that, the asset will be purged.
>
> Until then, no Watch folder will delete imported files while its drive is away. Purge it now in the External folder history to end that sooner.
>
> The files in {path} will not be touched. If you add the directory again instead, its files will be added as new assets.

#### No assets

> Delete **{name}**? It has no assets. You can restore it from the External folder history until **{date}**.
>
> Until then, no Watch folder will delete imported files while its drive is away. Purge it now in the External folder history to end that sooner.
>
> The files in {path} will not be touched.

The sentence about albums, Locations, Edits and people names only the kinds that apply, the last after "and": "Of them, 2 are in albums and 1 is edited.", "It is edited."; "1 named person is tagged in it/them". With none of them: "None of them is in an album, at a Location or edited, and no named person is tagged in them." (1 asset: "It is in no album and at no Location, it is not edited, and no named person is tagged in it.")

**Snackbar:** "{name} deleted" · "{name} deleted, with its 1 asset" · "{name} deleted, with its {n} assets"

### Remove the assets on a Removal hold

An Admin opens it with Remove … or Forget … in the External folder dialog.

**Title:** Remove {n} assets · Remove 1 asset · Forget {n} files · Forget 1 file

**Buttons:** Cancel · Remove assets, or Cancel · Forget files where only files that are no asset's are gone

#### Several assets, and more files that are no asset's

> Remove **{n} assets** from the Library?
>
> They can come back until **{date}**, if their files do.

#### 1 asset

> Remove **1 asset** from the Library?
>
> It can come back until **{date}**, if its file does.

#### Only files that are no asset's

> Forget **{n} files**? Nothing will leave the Library.

> Forget **1 file**? Nothing will leave the Library.

**Snackbar:** "1 asset removed from {name}" · "{n} assets removed from {name}" · "The files of {name} that are gone are forgotten". Where files stay on hold, the External folder dialog opens instead (see **After a removal that left files on hold**).

**Refused, in the snackbar:** "The External folder is paused" · "The External folder is being scanned: try again when the scan is over" · "The External folder is unavailable, so nothing was done: {reason}"

### Accept the changed files on a Removal hold

An Admin opens it with Accept … changed files… in the External folder dialog.

**Title:** Accept {n} changed files · Accept 1 changed file

**Buttons:** Cancel · Accept changed files

#### Several assets, with named people, copies and gone files

> Make **{n} assets** anew from their files, which have other pictures now? What they show today will not be kept. They will stay in their albums, at their Locations and with their Edits.
>
> Their Faces will be found anew. {x} named people are on them now, and what you corrected of the Faces will be lost.
>
> {c} files are copies of existing ones, so their assets will stay as they were.
>
> The files that are gone will stay on hold.

#### 1 asset

> Make **1 asset** anew from its file, which has another picture now? What it shows today will not be kept. It will stay in its albums, at its Locations and with its Edit.
>
> Its Faces will be found anew. 1 named person is on it now, and what you corrected of the Faces will be lost.

#### Every changed file is a copy

> 1 file is a copy of an existing one, so its asset will stay as it was.

> {c} files are copies of existing ones, so their assets will stay as they were.

**Snackbar:** "1 changed file of {name} accepted" · "{n} changed files of {name} accepted".

### Purge now

An Admin opens it from an entry of the External folder history: "Purge now…" for all of an entry's assets that can still come back, or for one file's. It opens in place of the History dialog.

**Title:** Purge now

**Buttons:** Cancel · Purge now

#### Several assets, their windows still running

> Purge **{n} assets** now? They can be restored until **{date}** at the latest, if their original files come back.

#### 1 asset, its window still running

> Purge **1 asset** now? It can be restored until **{date}**, if its original file comes back.

#### Their windows have ended

The second sentence changes:
- 1 asset: "Its Recovery window ended on **{date}**."
- Several: "Their Recovery windows ended by **{date}**."

With several assets, `{date}` is the last of their windows to end. Where no window end is known, there is no second sentence.

**Snackbar:** "1 asset of {name} purged now" · "{n} assets of {name} purged now"

**Refused, in the snackbar as it opens:**
- These assets came back or were purged meanwhile, so there is nothing to purge
- The External folder was purged already, so there is nothing left to purge or restore

**Refused after Purge, over the entry in the History dialog that comes back:**
- The assets came back or were purged meanwhile, so nothing was purged
- The assets changed since they were counted, so nothing was purged
- The External folder was purged already, so there is nothing left to purge or restore

### Purge now of a deleted External folder

An Admin opens it with "Purge now…" on the entry of the deletion in the External folder history, under "All", while the folder can still be restored.

**Title:** Purge now

**Buttons:** Cancel · Purge {name} now

#### Several Recoverable assets

> Purge **{name}** (deleted on **{date}**) and its **{n} Recoverable assets** now?

#### 1 Recoverable asset

> Purge **{name}** (deleted on **{date}**) and its **1 Recoverable asset** now?

#### No Recoverable asset

> Purge **{name}** (deleted on **{date}**) now? It has no Recoverable asset.

**Snackbar:** "{name} purged now, with 0 assets" · "{name} purged now, with 1 asset" · "{name} purged now, with {n} assets"

**Refused, over the History dialog that comes back, or in the snackbar as it opens:**
- The External folder was restored after this deletion, so nothing was purged
- The External folder was purged already, so there is nothing left to purge or restore

### Restore External folder

An Admin opens it with "Restore…" on the entry of the deletion in the External folder history, under "All". It opens in place of the History dialog.

**Title:** Restore {name}

**Buttons:** Cancel · Restore

#### Several assets, not paused

> Restore **{name}**, deleted on **{date}**, with its **{n} assets** and their albums, Locations, Edits and Faces?

#### 1 asset, not paused

> Restore **{name}**, deleted on **{date}**, with its **1 asset** and its albums, Locations, Edit and Faces?

#### No assets, not paused

> Restore **{name}**, deleted on **{date}**?

#### Paused by an Admin

It adds:

> It will come back paused, as it was: no scan will run until it is resumed.

#### Refused, under Restore

The reason, in red at the end of the body. Each sentence ends with a period:
- Another External folder or Watch folder holds the path: "{path error}. Edit or delete the other one first, then restore this one." `{path error}` is one of the **Path errors** that say what the path overlaps, such as: This path is the External folder "{other}".
- Another holds the name: "{name error}. Rename or delete the other one first, then restore this one." `{name error}` is, for example, "An External folder already has this name at this level" or "Folder already exists at this level".
- Both: "{path error}. {name error}. Edit or delete the other one first, then restore this one."
- The External folder's Recovery window has ended, so it can no longer be restored.
- The External folder was purged already, so there is nothing left to purge or restore.
- The External folder was restored already, so there is nothing to restore.
- An asset with the content of one of its assets was imported meanwhile, so nothing was restored: try again.

**Refused, in the snackbar as it opens:** the same last three sentences, without the period.

**Refused after Restore, once its purge is done:** the History dialog comes back with "The External folder was purged already, so there is nothing left to purge or restore" over the entry.

#### What the History dialog says after a Restore

The History dialog comes back with this notice at the top of its list. The entry of the deletion is open:

> **{name}** has been restored, with **{n} assets**. A scan will catch up with what changed in its directory meanwhile.
>
> {x} more will stay Recoverable assets, as other assets have their contents now. Each will come back once no other asset has its content, within its Recovery window:
>
> - {path}
>   It stayed a Recoverable asset, as another asset has its content.
> - …
> - and {x} more, in the entry of the Restore

With **no assets** or **1 asset** the count reads so. Paused, the second sentence is "It is paused, as it was: no scan will run until it is resumed." 1 that stays: "1 more will stay a Recoverable asset, as another asset has its content now. It will come back once no other asset has its content, within its Recovery window:". Where none stays, the second paragraph and the list are left out.

**Snackbar:** "{name} restored, with no assets" · "… with 1 asset" · "… with {n} assets". When assets stay Recoverable, it adds ": 1 more stays a Recoverable asset" or ": {x} more stay Recoverable assets".

### External folder history

An Admin opens it from an External folder's ⋯ menu or with History in its dialog, on that External folder's side. "External folder history" in the root folder's ⋯ menu opens it for the whole Library, with no toggle.

**Title:** External folder history

**Buttons:** Show more (under the list, when more entries follow)

#### Its top

- **Toggle** (only when opened from an External folder), read aloud as "External folders": **All** · **{name} only**
- **Changes** (chips): Removals · Removal holds · Path edits · Pauses · Availability · Deletions · Returns · Purges
- **Dates**: a range field with the placeholder "any time", and a × read aloud as "Clear Dates"

The list follows, read aloud as "Entries". With nothing to show:

> No entries match.

#### An entry

Under "All":

> {folder name} {folder path} DELETED {time} · by {who} *(DELETED only if the External folder is deleted now; the time and who at the line's end)*
>
> **What changed**, as below

Of one External folder:

> **What changed**, as below
>
> {time} · by {who}

Then, in either:

> Why, as below *(when there is a reason)*
>
> {n} files *(or "Its files" when the count is not known yet: opens the list of files)*

`{who}` is the Admin's name as the account was then, "a scan", or "the daily purge". What changed follows an icon of its kind, which a screen reader does not hear.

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
  - but its External folder is paused: a scan after it is resumed will decide
  - but its directory cannot be read: its drive may be away
  - but its External folder is on a Removal hold, until you decide on it
  - but the edited path is not proven yet
  - but no scan has looked since: the next one will decide
  - but the drive that had its file is away
  - but a directory that may have its file cannot be read
  - but a file there that may be it is to be read again
  - but a new file there that may be it is not read yet
  - and nothing holds it any more: the next daily purge will take it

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

"another asset" and "the asset it made" are links to that asset, read aloud with " (opens in a new tab)".

**Buttons:** Show more (under the files, when more follow)

#### What a screen reader is told

- Purge now… and Restore… carry what they act on: "{name}", "all of its assets that can still come back", or "the asset of {path}".
- After a filter changes: "No entries match", "1 entry" or "{n} entries".
- After Show more: "1 more entry shown" / "{n} more entries shown", and for files "1 more file shown" / "{n} more files shown".

**Snackbar, when a read fails:** "Error for request to {path}. HTTP {status}" · "Error for request to {path}. No answer from the server"
