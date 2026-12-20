# User-facing messages

The full text of every dialog in the app, and of every message outside one (snackbars, notices, inline errors, status
lines, empty states), as it reads today, with each permutation spelled out. Parts 1 to 4 are the dialogs; part 5 on, the
rest. A change to the words of any of them changes this file too, and other docs refer here rather than repeat them.

- A message only a caller of the API can get, never the app's own pages, is left out. So are labels, placeholders and
  button names, except where they report a state.
- A message whose text is internal (an ID in brackets, a class name) is listed as it reads.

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

- **Name errors:** This field is required · Use no more than 250 characters · Remove any control characters · Shorten this value
- **Folder name errors:** the Name errors, then A folder with this name already exists here · A Triaged folder with this name already exists here · An External folder with this name already exists here
- **Location name errors:** the Name errors, then A Location or Category with this name already exists · A Triaged Location already has this name · A Triaged Category already has this name
- **Parent folder errors:** The parent folder does not exist · The parent folder is in the Trash · An External folder is read-only and cannot be altered or moved into a managed folder.
- **Path errors**, under Path on the server in the Watch folder and External folder forms:
  - As it is typed: This field is required · Remove any control characters · Enter an absolute path starting at the root of the file system · This path is longer than 2600 bytes · Enter a valid path
  - As the server finds it: This directory does not exist on the server · This is not a directory · The server cannot read this directory · This path overlaps a directory used by Altitude
  - Where it overlaps a directory already in use:
    - This path is the Watch folder "{name}"
    - This path is inside the Watch folder "{name}" ({path})
    - The Watch folder "{name}" ({path}) is inside this path
    - This path is the External folder "{name}"
    - This path is inside the External folder "{name}" ({path})
    - The External folder "{name}" ({path}) is inside this path
  - Where it overlaps a deleted External folder, one of these:
    - This path is reserved for the deleted External folder "{name}"
    - This path is inside the deleted External folder "{name}" ({path})
    - The deleted External folder "{name}" ({path}) is inside this path

    then one of these, joined straight on:
    - While it can be restored: `. You can restore the folder until {date}. To use this path sooner, select Purge now in the External folder history.`
    - Once it was purged now, or its window has ended: `. The folder is being purged. Try again shortly.`

     For example: This path is reserved for the deleted External folder "Old drive". You can restore the folder until Jan 16. To use this path sooner, select Purge now in the External folder history.
  - Where the other Watch folder or External folder belongs to another Library, ` of the Library "{library}"` follows its name, or its path where the path is shown. For example: This path is inside the Watch folder "Phone" (/mnt/phone) of the Library "Family"
- **Any dialog**, in the snackbar: "The server did not respond. Please try again." where no answer came, and "The request was rejected" where a refusal comes after its dialog closed.
- **Request failures**, in the snackbar, for any request of the app with no message of its own: "Error for request to {path}. HTTP {status}" · "Error for request to {path}. No answer from the server". Where the server words the refusal in plain text, its words show instead: as a warning for a 409, as an error for a 403 or a 503.
- **`{error}`**, in a message that ends with it: the server's reason, or "HTTP {status}", or the browser's own words, such as "Network Error".
- **Permission refusals**, where a page was open before the account lost what it needs, or a URL was typed. In the snackbar, or as the whole page for a page opened by its URL. Inside an `{error}` the "Forbidden: " is left out.
  - Forbidden: needs the {permission} Permission, where `{permission}` is Import · Organize · Edit metadata · Edit images · Purge · Curate own or Curate all · Curate own, Curate all or Trash
  - Forbidden: Admin only
  - Forbidden: not for a Guest
  - Forbidden: needs the Create Users or Create Guests Permission in a Library
  - Forbidden: creating a Library needs the Create Libraries flag
  - Forbidden: the account is deactivated
  - Forbidden: an account can be given only the Libraries and Permissions its creator may pass on
  - Forbidden: You do not hold the Permission to {move to Trash / restore / curate} {n} of these assets
- **Gone meanwhile**, where something picked was deleted for good since it was shown, under the field or inside an `{error}`: "Cannot find record in '{table}' with ID [{id}]", where `{table}` is album, location or folder; for assets, "Cannot find {n} of the assets in the repository, [{id}] among them".

## 1. Batch ops and the dialogs that choose a target

### Batch op confirmation: what every op shares

It opens after Select all, for an op on everything the search matches. Purge and Restore also open it for picked assets, and Move out of Triage opens it with nothing selected.

The body is a single paragraph: the op's question for 1 or several assets, then, for Move and Move to Trash only, what they leave
beside it, where they leave any. No other op mentions the Exclusions.

- **Skipped assets** (Move and Move to Trash): "Altitude will skip {x} excluded assets and {y} assets in External folders."
  For a single reason, use "Altitude will skip {x} excluded assets." or "Altitude will skip {y} assets in External folders." For one, use "1 excluded asset" or "1 asset in an External folder".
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

- Move and Restore: "{n} skipped because identical assets already exist"
- "one asset is in an External folder and cannot be moved" · "{n} assets are in External folders and cannot be moved", and "moved to Trash" for Move to Trash
- With External assets alone, use the corresponding message from Move to folder or Move to Trash.

**Errors, in the snackbar:** "Error moving assets: {error}" · "Error moving assets to Trash: {error}" · "Error moving assets out of Triage: {error}" · "Error removing assets from album: {error}" · "Error removing assets from a Location: {error}"

**Refused, in the snackbar:**

- Assets in External folders cannot be moved. *(External assets alone, to a new folder)*
- The destination folder is in the Trash
- Select individual assets to perform this action on Describe search results.
- To move all matching assets out of Triage, run your search in Triage.
- The results have changed. Nothing was deleted. Search again before purging.
- An identical asset was imported during the operation. Nothing was restored. Please try again.

### Move to folder (a drop on a folder)

Opens when assets are dropped on a folder in the explorer after Select all.

**Title:** Move to folder

**Buttons:** Cancel · Move

#### 1 asset

> Move **1 asset** to **"{name}"**?

#### Several assets

> Move **{n} assets** to **"{name}"**?

#### Several assets, some excluded, some in External folders (the fullest case)

> Move **{n} assets** to **"{name}"**? Altitude will skip {x} excluded assets and {y} assets in External folders.

#### To the root folder

> Move **1 asset** to the root folder?

> Move **{n} assets** to the root folder?

#### Nothing to move

> There is nothing to move.

With External assets alone:

> This asset cannot be moved because it belongs to an External folder.

> These {x} assets cannot be moved because they belong to External folders.

### Move to Trash

Opens from Move to Trash after Select all.

**Title:** Move to Trash

**Buttons:** Cancel · Move to Trash

#### 1 asset

> Move **1 asset** to Trash?

#### Several assets

> Move **{n} assets** to Trash?

#### Several assets, some excluded, some in External folders (the fullest case)

> Move **{n} assets** to Trash? Altitude will skip {x} excluded assets and {y} assets in External folders.

#### Nothing to move to Trash

> There is nothing to move to Trash.

With External assets alone:

> This asset cannot be moved to Trash because it belongs to an External folder.

> These {x} assets cannot be moved to Trash because they belong to External folders.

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

> This asset is no longer in the Trash.

#### Nothing to restore, all the picked assets have left the Trash

> None of the selected assets are still in the Trash.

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

> This asset is no longer in the Trash.

#### Nothing to delete, all the picked assets have left the Trash

> None of the selected assets are still in the Trash.

### Remove from album

Opens from Remove from album, while an album is viewed, after Select all.

**Title:** Remove from album

**Buttons:** Cancel · Remove

#### 1 asset

> Remove **1 asset** from the album **"{name}"**? The asset will remain in the Library.

#### Several assets

> Remove **{n} assets** from the album **"{name}"**? The assets will remain in the Library.

#### Nothing to remove

> There is nothing to remove.

### Remove from location

Opens from Remove from location, while one Location is viewed, after Select all.

**Title:** Remove from location

**Buttons:** Cancel · Remove

#### 1 asset

> Remove **1 asset** from Location **"{name}"**? The asset will remain in the Library.

#### Several assets

> Remove **{n} assets** from Location **"{name}"**? The assets will remain in the Library.

#### Nothing to remove

> There is nothing to remove.

### Move out of Triage

Opens in Triage after Select all, or with nothing selected.

**Title:** Move out of Triage

**Buttons:** Cancel · Move out of Triage

#### 1 asset

> Move **1 asset** from Triage to the main Library?

#### Several assets

> Move **{n} assets** from Triage to the main Library?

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

> This asset cannot be moved because it belongs to an External folder.

> These {x} assets cannot be moved because they belong to External folders.

No folder chooser.

**Fields:**

- "Recent", over a list read aloud as "Recent destinations"
- A filter box, placeholder and label "Filter folders", with a New folder button beside it. With no match: "No folders match"
- The folder tree, read aloud as "Folders": the root folder's row is "/", tooltip "The root folder"; a Triaged folder is read aloud as "{name}, Triaged folder"; a branch's button as "Subfolders of {name}"
- A new folder's row: a radio read aloud as "New folder", a field with placeholder and label "New folder name", and a × with the tooltip "Cancel folder creation"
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

> Choose a category for **"{name}"**.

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

After it, the Trash reads "Trash emptied".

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

**Snackbar**, for existing Triaged folders: "“{name}” already existed in Triage and is now available in Browse." · "“{a}”, “{b}” and “{c}” already existed in Triage and are now available in Browse."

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

> Delete **"{name}"** and all its subfolders? Their assets will be moved to the Trash.

#### 1 Watch folder sorts into it, or into a folder below it

> Delete **"{name}"** and all its subfolders? Their assets will be moved to the Trash.
>
> ⚠ The Watch folder **{watch folder}** imports files into this folder or its subfolders. Scanning will pause until the folder is restored or an Admin selects a new destination.

#### Several Watch folders sort into it

> Delete **"{name}"** and all its subfolders? Their assets will be moved to the Trash.
>
> ⚠ The Watch folders **{a}**, **{b}** and **{c}** import files into this folder or its subfolders. Scanning will pause until the folder is restored or an Admin selects a new destination.

Join the last two Watch folder names with "and".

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
- Under the map, where the pin is: "No pin placed", then "{latitude}, {longitude}" once it is placed

**Buttons:** Cancel · Add

**Errors:**
- Under the name: **Location name errors**
- Under Category: the reason the category is refused, or that it is no longer there.
- Under the map: Place the pin on the map

**Snackbar:** "Place search failed: {error}". Where the name was a Triaged Location's: "“{name}” already existed in Triage and is now available in Browse. Its original pin and Category have been preserved." or "… Its original pin has been preserved. The Location remains at the top level."

### Add category

Opens from "Add category" in the Locations tab.

**Title:** Add category

**Fields:** One name field (read aloud as "Category name"), placeholder "New category name".

**Buttons:** Cancel · Add

**Errors** (under the name): **Location name errors** *("A Location or Category with this name already exists" for a category too)*

**Snackbar**, where the name was a Triaged Category's: "“{name}” already existed in Triage and is now available in Browse."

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

Opens from the pencil beside a person in the People tab, or from the person's name in the title over their results.

**Title:** Rename person

**Fields:** One name field (read aloud as "Person name"), placeholder "New person name".

**Buttons:** Cancel · Rename

**Errors** (under the name):
- This field is required
- Use at least 2 characters
- Use no more than 80 characters
- Remove any control characters
- Shorten this value
- Names such as "Unknown 42" are reserved.
- A person with this name already exists

#### The name is another person's

> {other} already exists. [Merge into {other}…]

#### The name is a hidden person's

> A hidden person named {other} already exists. [Merge into {other}…]

The button "Merge into {other}…" shows only to an account that holds Organize.

### Merge people

Opens when one person is dropped on another in the People tab, or from "Merge into {other}…" in Rename person.

**Title:** Merge people

> [face] {source name} ({n} faces) → [face] {destination name} ({n} faces)

The faces are read aloud as "Merge {name}" and "Into {name}".

When both are named and the modal was opened by a drop, a choice follows, the destination's name checked, then an info
notice:

> KEEP THE NAME · ( ) {source name} · (•) {destination name}
>
> Both people have a name. Choose the one to keep.

When only the source is named, a warning notice follows the people:

> The merged person will be named {source name}.

**Buttons:** Cancel · Merge

**Snackbar:** "People merged"

**Where one of the two people is gone, in the snackbar as it opens or on Merge:** "One of the two people was merged or
removed meanwhile", a warning. The People tab reloads and the dialog closes.

**Errors, in the snackbar:** "Could not merge the people"

### Change cover image

Opens from a click on a person's cover in the title over their results, for an account that holds Organize.

**Title:** Change cover image

> Best faces for **{name}**

Under it, up to 24 of the person's faces, none on an asset in the Trash, each read aloud as "Face option for {name}".

**Buttons:** none

**Refused, in the snackbar:** The face is not this person's · The face is on an asset in the Trash *(put there while the dialog was open)*

### Unsaved changes (the Edit panel)

Opens when the Edit panel is closed or Asset detail is left with an Edit not saved.

**Title:** Unsaved changes

**Buttons:** Keep editing · Discard · Save

#### Changes held, not yet saved

> Save your changes to this photo?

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
  - Admin: Full access to all Libraries, accounts and Settings
  - User: Access based on the Permissions assigned in each Library
  - Guest: Read-only access to shared Libraries

Shown to an Admin only, while User or Guest is chosen:

- A switch: Create Libraries (User only)
- A switch: Access to every new Library, followed by a chip for each Permission (User only): Import · Curate own · Curate all · Organize · Edit metadata · Create Users · Create Guests · Trash · Purge · Edit images

While Admin is chosen, in place of the Libraries:

> Admins automatically have all Permissions in every Library.

While User or Guest is chosen, the Libraries table. Its header reads: Library · All · then a column for each Permission the creator may pass on (the labels above). Each column header's tooltip reads "Toggle {permission} for all selected Libraries". Each row has a checkbox with the Library's name, an **All** button (screen-reader name "Every Permission in {library}"), and a checkbox for each Permission (screen-reader name "{permission} in {library}"). For a Guest only the Library column shows.

Where the creator may give no Library at all, in place of the table:

> You cannot grant access to any Libraries.

Once the account has as many Libraries as it may hold:

> Each account can access up to 35 Libraries.

**Buttons:** Cancel · Add User

**Errors** (under the field they concern):

- Name: Use at least 2 characters · Use no more than 80 characters · Remove any control characters · Shorten this value
- Username: This field is required · Use 3 to 32 letters, digits, dots, underscores or hyphens · Another account has this username
- Email: This field is required · Use no more than 80 characters · Use at least 3 characters · Enter a valid email address · Another account has this email address
- Password: Use 8 to 50 characters
- Confirm password: Passwords do not match
- Account type: Choose an account type
- Libraries: Choose at least one Library · Each account can access up to 35 Libraries

**Snackbar:** "{name} added"

### Edit account

Opens from an account's Edit on the Users page.

**Title:** Edit {name}

The same as Add User, without the two password fields, with the account's current values filled in.

**Buttons:** Cancel · Save

**Errors:** those of Add User but the password's, and:

- Account type, where an Admin edits their own account: You cannot deactivate, delete or demote your own account
- Under the whole form, where the account changed after the form was opened: This account has changed since you opened it. Reopen it to see the latest changes.

**Snackbar:** "{name} saved"

### Set password

An Admin opens it from an account's Set password on the Users page.

**Title:** Set password for {name}

**Fields:**

- New password (screen-reader label only), with two buttons beside it: Generate · Show (it reads Hide while the password is shown)

**Buttons:** Cancel · Set password

**Errors:**

- New password: Use 8 to 50 characters

**Snackbar:** "Password set for {name}"

### Delete account

An Admin opens it from an account's Delete on the Users page.

**Title:** Delete {name}

**Buttons:** Cancel · Delete

#### No assets

> Permanently delete the account for {name} (@{username})? This account owns no assets.

#### 1 asset

> Permanently delete the account for {name} (@{username})? You will become the owner of their asset.

#### Several assets

> Permanently delete the account for {name} (@{username})? You will become the owner of their {n} assets across all Libraries.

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
- Confirm new password

**Buttons:** Cancel · Change password

**Errors:**

- Current password: The current password is incorrect
- New password: Use 8 to 50 characters
- Confirm new password: Passwords do not match

**Snackbar:** "Your password has been changed."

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
- Shorten this value
- A library named “{name}” already exists

### Add Watch folder

An Admin opens it from Add Watch folder on the Import page.

**Title:** Add Watch folder

#### Both switches off

**Source**

- Name
- Path on the server, with help text under it:

> Altitude will scan this folder and its subfolders at startup and every {interval} thereafter.

**Destination**

- A switch: Keep folder structure

> Imported assets will appear in Triage.

**After import**

- A switch: Delete imported files

> You will own all assets imported from this folder.

**Buttons:** Cancel · Save

#### With "Keep folder structure" on

"Imported assets will appear in Triage." is replaced by a folder field:

- **Destination folder**, with the placeholder "Choose a folder"

> Altitude will preserve the original subfolder structure in the destination folder.

#### With "Delete imported files" on

A red notice shows under the switch. The first paragraph gives the file count when available.

When counted, the notice starts with one of these lines.

- **This folder is currently empty.**
- **This folder contains 1 file.**
- **This folder contains {n} files.**

The rest of the notice is the same for each count.

> Altitude will delete files from the server after importing them. It will also delete duplicates of files already in the Library.
>
> Altitude will keep unsupported files, files that fail to import, and files that may belong to an External folder.

A path that cannot be a Watch folder's shows this instead.

> **Altitude will delete files from this folder after importing them.**
>
> It will also delete duplicates of files already in the Library.
>
> Altitude will keep unsupported files, files that fail to import, and files that may belong to an External folder.

**Buttons:** Cancel · Save and delete imported files

Where the files cannot be counted, in the snackbar: "Could not count the files in this folder. {error}"

**Errors:**

- Name: This field is required · Remove any control characters · Use no more than 80 characters · Shorten this value
- Path on the server: **Path errors**, and The server cannot write to this directory, so it cannot delete imported files
- Destination:
  - With "Keep folder structure" on and no folder chosen: Choose a destination folder
  - A folder that is in the Trash: The destination folder is in the Trash
  - A folder of an External folder: External folders are read-only and cannot be used as import destinations.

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

> Altitude will mirror this directory and its subfolders in read-only mode. Scans will run at startup and every {interval}.

#### Edit External folder

An info notice opens the form:

> If you moved the directory, enter its new path. Asset metadata will be preserved.

**Errors:**
- Under Path on the server: **Path errors**
- Under Name: **Folder name errors**

**Snackbar after Save:** "External folder {name} added" (Add) · "External folder {name} saved" (Edit)

### External folder

An Admin opens it from an External folder's ⋯ menu.

**Title:** External folder

Under the title is the External folder's name, with a status chip: **Available**, **Scanning now**, **Paused**, **Unavailable** or **On hold**.

**Buttons:** Scan now · Pause · Retry reading · History · Edit… *(Retry reading only where files failed or are unsupported)*

**Snackbars of the band:** "Scanning {name}" · "{name} paused" · "{name} resumed" · "Retrying 1 file in {name}" · "Retrying {n} files in {name}". While paused: "Altitude will retry 1 file in {name} when scanning resumes." · "Altitude will retry {n} files in {name} when scanning resumes."

It can open with a warning notice in place of what was asked for:

- The hold has ended. No further action is needed.
- Some changes have been resolved. Review the remaining changes below.
- The files have changed since your last visit. No changes were applied. Review the updated list.

#### Available

The details:

> Path {path}
>
> Last scanned {time} · Scans every {interval} *(or "Not scanned yet")*
>
> Changes {why} *(only where changes are not watched)*
>
> Files
> - **{n}** indexed
> - **{n}** awaiting processing
> - **{n}** modified, awaiting refresh
> - **{n}** already in the Library
> - **{n}** unsupported or unreadable
> - **{n}** failed
> - **{n}** missing, recoverable for another {days} days
>
> Note {note} *(only where the last scan left one)*
>
> Unreadable directories *(a list read aloud as "Directories that could not be read", ending in "and {x} more")*

Each count but indexed shows only where it is not 0. "1 day" where it is one. On a hold, the gone files read "**{n}** missing, on hold".

Changes, where a change waits for the scan:
- The system’s directory monitoring limit has been reached. Altitude will check for changes every {interval}.
- Altitude is still setting up directory monitoring. Until then, it will check for changes every {interval}.
- This directory cannot be monitored continuously. Altitude will check for changes every {interval}.
- The system’s directory monitoring limit has been reached. Altitude will check the remaining directories for changes every {interval}.
- Some directories cannot be monitored continuously. Altitude will check them for changes every {interval}.

Note, as the last scan left it:
- Altitude could not read {path}. The rest of the scan continued.
- Altitude skipped {n} unreadable directories. The first was {path}.
- Altitude skipped {path} because its path exceeds {limit} bytes.
- Altitude skipped {n} files with paths longer than {limit} bytes. The first affected file was {path}.
- Altitude skipped {path} because its name conflicts with another file’s name.
- Altitude skipped {n} files because their names conflict with other file names. The first affected file was {path}.
- The file at {path} has changed and can no longer be read as an image or video.
- Altitude could no longer read {n} changed files as images or videos. The first affected file was {path}.
- The file at {path} now duplicates another asset. The existing asset remains unchanged.
- {n} changed files now duplicate other assets. The existing assets remain unchanged. The first affected file was {path}.
- Altitude skipped {path} because the file is empty or accessed through a symbolic link.
- Altitude skipped {n} files because they were empty or accessed through symbolic links. The first affected file was {path}.

#### Scanning now

> Refresh the Library to see newly indexed files.

Then the details. Scan now is disabled.

#### Paused

With the reason it is paused for its owner:

> The owner's account was deactivated. Resuming scanning will transfer ownership of the files to you.

The other reason is "The owner is no longer an Admin."

Paused by an Admin, with no reason stored:

> Scanning is paused.

Then the details. Scanned shows {time} alone, with no "then every …".

**Buttons:** Scan now (disabled) · Resume · Retry reading · History · Edit…

#### Unavailable

> **The path does not exist.**

The bold reason is one of these:
- The path does not exist.
- The path is not a directory.
- The path is not readable.
- The path overlaps a directory where the app keeps its own files.
- This path contains a directory used by Altitude ({path}).
- The path overlaps a Watch folder.
- The path overlaps another External folder.
- This directory used to contain files but is now empty. Check that the drive is mounted.

Then the details.

#### The path was edited, and no Removal hold is on

Shown after any status sentence:

> The path has changed. Until a scan locates all indexed files at the new path, Altitude will ask before removing or replacing anything.

#### On a Removal hold, files gone and files with another picture

A warning notice, after any status sentence and before the details, here at its fullest:

> **Original files are missing for {n} assets.** **{c} files now contain different images** from the originals.
>
> {why}
>
> Restore the original files, reconnect the drive, or update the folder path. The Removal hold will end automatically when a scan finds all the original files.
>
> If you remove the affected assets now, they can still be recovered if their files become available by **{date}**.
>
> **Missing files**
> - {path}
> - …
> - and {x} more
>
> **Changed images**
> - {path}
> - …
> - and {x} more

The first paragraph names only what applies:
- "**1 original file is missing** from the directory."
- With no missing assets: "1 file that was never added to the Library is missing." · "{x} files that were never added to the Library are missing."
- "**1 file now contains a different image** from the original."

`{why}` is one paragraph for each reason. `{so}` is "remove", "replace" or "remove or replace", by what is on hold. `{counted}` is ", including {r} files removed in the previous 24 hours" ("{r} assets" in the third), or nothing:
- Altitude requires confirmation before it can {so} {limit} or more files at once{counted}.
- More than half of the files are affected{counted}. Altitude requires your confirmation before proceeding.
- More than half of the original asset files are affected{counted}. Altitude requires your confirmation before proceeding.
- The new path is missing some indexed files. Check that the path is correct.
- The files in {directory} were on a different drive that may be disconnected.
- Another drive is now mounted at {directory}.
- This file may have been renamed or moved to a folder that Altitude cannot read. / These files may have been renamed or moved to folders that Altitude cannot read.
- 1 additional file has changed or is missing. Its status is still unknown. Including this file may bring the total to the limit that requires your confirmation. / {x} additional files have changed or are missing. Their status is still unknown. Including these files may bring the total to the limit that requires your confirmation.
- This file no longer meets the threshold for confirmation, but it remains on hold until you decide. / These files no longer meet the threshold for confirmation, but they remain on hold until you decide.
- Your confirmation is required.

Show the recovery deadline only for assets that can be removed. The third paragraph changes:
- Only files with another picture: "To keep the asset as it is, put the old file back, or edit the path if this is the wrong directory." · "To keep the assets as they are, put the old files back, or edit the path if this is the wrong directory."

Under the lists, while paused or unavailable: "Resume scanning to decide how to handle these changes." · "You can decide how to handle these changes once the directory is accessible again."

**Hold buttons** (under the lists): Remove assets… where assets are gone, or Forget files… where only files that are no asset's are gone · Accept changed files… where files have another picture

#### After a removal that left files on hold

A warning over everything else, then the hold as it is now:

> **{n} assets were removed.** They can be recovered if their original files become available by **{date}**.
>
> **{x} files remain on hold.** Altitude could not confirm whether these files are missing.
>
> - {path}
>   Altitude could not verify this file. The file or a parent directory may be unreadable or a symbolic link, or the file may be empty.
> - {path}
>   Altitude has not yet read a possible match at {other path}.
> - {path}
>   Altitude found matching content at {other path} but could not associate it with this asset.
> - {path}
>   This file may have moved to an unreadable directory at {other path}.
> - and {x} more

The list is read aloud as "Files that stay on hold".

For other counts:
- "**Nothing was removed.**" Omit the recovery deadline.
- "**1 asset was removed.** It can be recovered if its original file becomes available by **{date}**."
- "**1 file remains on hold.** Altitude could not confirm whether this file is missing."

The snackbar says "{n} assets removed from {name}: {x} files stay on hold", or "Nothing removed from {name}: 1 file stays on hold".

### Delete External folder

An Admin opens it from an External folder's ⋯ menu.

**Title:** Delete {name}

**Buttons:** Cancel · Delete

#### Several assets

> Delete **{name}**? You can restore this folder and its assets from the External folder history until **{date}**. After that, the assets will be permanently deleted.
>
> If the drive is disconnected, Watch folders will keep imported files on the server while this folder remains recoverable. To end this restriction sooner, select **Purge now** in the External folder history.
>
> **The original files at {path} will remain untouched.** Adding the directory again instead of restoring it will create new assets.

#### 1 asset

> Delete **{name}**? You can restore this folder and its asset from the External folder history until **{date}**. After that, the asset will be permanently deleted.
>
> If the drive is disconnected, Watch folders will keep imported files on the server while this folder remains recoverable. To end this restriction sooner, select **Purge now** in the External folder history.
>
> **The original files at {path} will remain untouched.** Adding the directory again instead of restoring it will create new assets.

#### No assets

> Delete **{name}**? You can restore it from the External folder history until **{date}**.
>
> If the drive is disconnected, Watch folders will keep imported files on the server while this folder remains recoverable. To end this restriction sooner, select **Purge now** in the External folder history.
>
> **The original files at {path} will remain untouched.**

**Snackbar:** "{name} deleted" · "{name} deleted, with its 1 asset" · "{name} deleted, with its {n} assets"

### Remove the assets on a Removal hold

An Admin opens it with Remove … or Forget … in the External folder dialog.

**Title:** Remove {n} assets · Remove 1 asset · Forget {n} files · Forget 1 file

**Buttons:** Cancel · Remove assets, or Cancel · Forget files where only files that are no asset's are gone

#### Several assets, and more files that are no asset's

> Remove **{n} assets** from the Library?
>
> These assets can be restored if their original files become available by **{date}**.

#### 1 asset

> Remove **1 asset** from the Library?
>
> This asset can be restored if its original file becomes available by **{date}**.

#### Only files that are no asset's

> Forget **{n} files**? No assets will be removed from the Library.

> Forget **1 file**? No assets will be removed from the Library.

**Snackbar:** "1 asset removed from {name}" · "{n} assets removed from {name}" · "Missing files removed from the index for {name}". Where files stay on hold, the External folder dialog opens instead (see **After a removal that left files on hold**).

**Refused, in the snackbar:** "The External folder is paused" · "The External folder is being scanned: try again when the scan is over" · "The External folder is unavailable, so nothing was done: {reason}"

### Accept the changed files on a Removal hold

An Admin opens it with Accept … changed files… in the External folder dialog.

**Title:** Accept {n} changed files · Accept 1 changed file

**Buttons:** Cancel · Accept changed files

#### Several assets, with named people, copies and gone files

> Replace the images in **{n} assets** with the new images from their files? The previous images will be lost. Albums, Locations and Edits will be preserved.
>
> Altitude will detect Faces again. These assets currently have {x} named people tagged. All manual corrections to Faces will be lost.
>
> {c} files are duplicates. Their assets will remain unchanged.
>
> Missing files will remain on hold.

#### 1 asset

> Replace the image in **1 asset** with the new image from its file? The previous image will be lost. The asset will keep its albums, Locations and Edit.
>
> Altitude will detect Faces again. 1 named person is currently tagged in this asset. All manual corrections to Faces will be lost.

#### Every changed file is a copy

> 1 file is a duplicate. Its asset will remain unchanged.

> {c} files are duplicates. Their assets will remain unchanged.

**Snackbar:** "Accepted 1 changed file in {name}" · "Accepted {n} changed files in {name}".

### Purge now

An Admin opens it from an entry of the External folder history: "Purge now…" for all of an entry's assets that can still come back, or for one file's. It opens in place of the History dialog.

**Title:** Purge now

**Buttons:** Cancel · Purge now

#### Several assets, their windows still running

> Permanently delete **{n} assets** now?
>
> Each asset can still be recovered if its original file becomes available within its Recovery window.
> The last Recovery window ends on **{date}**.

#### 1 asset, its window still running

> Permanently delete **1 asset** now? This asset can still be recovered if its original file becomes available by **{date}**.

#### Their windows have ended

The explanation after the question changes:
- 1 asset: "Its Recovery window ended on **{date}**."
- Several: "Their Recovery windows ended by **{date}**."

With several assets, `{date}` is the last of their windows to end. Where no window end is known, omit the explanation after the question.

**Snackbar:** "Permanently deleted 1 asset from {name}" · "Permanently deleted {n} assets from {name}".

**Refused, in the snackbar as it opens:**
- These assets have already been recovered or permanently deleted.
- This External folder has already been permanently deleted.

**Refused after Purge, over the entry in the History dialog that comes back:**
- These assets have already been recovered or permanently deleted.
- The assets have changed since they were counted. Nothing was purged.
- This External folder has already been permanently deleted.

### Purge now of a deleted External folder

An Admin opens it with "Purge now…" on the entry of the deletion in the External folder history, under "All", while the folder can still be restored.

**Title:** Purge now

**Buttons:** Cancel · Purge {name} now

#### Several Recoverable assets

> Purge **{name}** (deleted on **{date}**) and its **{n} Recoverable assets** now?

#### 1 Recoverable asset

> Purge **{name}** (deleted on **{date}**) and its **1 Recoverable asset** now?

#### No Recoverable asset

> Purge **{name}** (deleted on **{date}**) now? It has no Recoverable assets.

**Snackbar:** "{name} purged now, with 0 assets" · "{name} purged now, with 1 asset" · "{name} purged now, with {n} assets"

**Refused, over the History dialog that comes back, or in the snackbar as it opens:**
- The External folder was restored after this deletion, so nothing was purged
- This External folder has already been permanently deleted.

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

> This folder will be restored in its previous paused state. Scanning will resume when you enable it.

#### Refused, under Restore

The reason, in red at the end of the body. Each sentence ends with a period:
- Another External folder or Watch folder holds the path: "{path error}. Edit or delete the other one first, then restore this one." `{path error}` is one of the **Path errors** that say what the path overlaps, such as: This path is the External folder "{other}".
- Another holds the name: "{name error}. Rename or delete the other one first, then restore this one." `{name error}` is, for example, "An External folder with this name already exists here" or "A folder with this name already exists here".
- Both: "{path error}. {name error}. Edit or delete the other one first, then restore this one."
- The External folder's Recovery window has ended, so it can no longer be restored.
- This External folder has already been permanently deleted.
- This External folder has already been restored.
- An identical asset was imported during restoration. Nothing was restored. Please try again.

**Refused, in the snackbar as it opens:** the last three messages, without the final period.

**Refused after Restore, once its purge is done:** the History dialog comes back with "This External folder has already been permanently deleted" over the entry.

#### What the History dialog says after a Restore

The History dialog comes back with this notice at the top of its list. The entry of the deletion is open:

> **{name}** and its **{n} assets** have been restored. A scan will check for changes made to the directory since it was deleted.
>
> {x} additional assets could not be restored because other assets in the Library have identical content. Each will be restored automatically if the duplicate is removed before its Recovery window expires.
>
> - {path}
>   This asset remains recoverable because another asset has identical content.
> - …
> - View {x} more in the restoration history entry.

With **no assets**, the first sentence is "**{name}** has been restored."; with **1 asset**, adjust the count. While paused, the second sentence is "Scanning remains paused. Resume scanning to check for changes." For one duplicate: "1 additional asset could not be restored because another asset in the Library has identical content. It will be restored automatically if the duplicate is removed before its Recovery window expires." Omit the second paragraph and list when there are no duplicates.

**Snackbar:** "{name} restored, with no assets" · "… with 1 asset" · "… with {n} assets". When assets stay Recoverable, it adds ": 1 additional asset remains recoverable" or ": {x} additional assets remain recoverable".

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
  - **Removed 1 asset** because its original file was missing. / **Removed {n} assets** because their original files were missing.
  - **Removed 1 asset that was on hold.** / **Removed {n} assets that were on hold.** Either can be followed by "1 file stayed on hold." or "{x} files stayed on hold."
  - **No assets were removed.** {x} files stayed on hold.
- Removal holds:
  - **Removal hold started.**
  - **The Removal hold ended because all missing files were found.**
  - **Accepted changes to 1 file.** / **Accepted changes to {n} files.**
- Path edits:
  - **Path changed to {path}.**
  - **A scan confirmed that the new path contains all original files.**
- Pauses: **Paused.** / **Resumed.**
- Availability: **Unavailable.** / **Available again.**
- Deletions:
  - **Deleted the folder and removed 1 asset from the Library.** / **Deleted the folder and removed {n} assets from the Library.** / **Deleted the folder.** It had no assets.
  - **Restored the folder and 1 asset.** / **Restored the folder and {n} assets.** / **Restored the folder with no assets.** Any of these can be followed by "1 additional asset remained recoverable because another asset had identical content." or "{x} additional assets remained recoverable because other assets had identical content."
- Returns:
  - **Found 1 missing file and recovered its asset.** / **Found {n} missing files and recovered their assets.** Either can be followed by "1 additional file was found, but its asset could not be recovered." or "{x} additional files were found, but their assets could not be recovered."
  - **Found 1 missing file. No asset was recovered.** / **Found {n} missing files. No assets were recovered.**
- Purges:
  - **Manually purged 1 asset.** / **Manually purged {n} assets.**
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
- Why a Removal hold began. `{counted}` is ", including {r} files removed in the previous 24 hours" ("{r} assets" in the third), or nothing:
  - The number of missing files reached or exceeded the removal limit{counted}.
  - More than half of the files went missing{counted}.
  - More than half of the original asset files went missing{counted}.
  - The new directory was missing previously indexed files. The path may have been incorrect.
  - The files in {directory} were stored on another drive that may have been disconnected.
  - Another drive was mounted at {directory}, possibly hiding the original files.
  - These files may still have been there, under other names or in folders that could not be read.
  - 1 additional file had changed or was missing. Its status was unknown, and including it could have triggered the confirmation requirement.
  - {x} additional files had changed or were missing. Their status was unknown, and including them could have triggered the confirmation requirement.
  - Confirmation was no longer required under the rules, but the changes remained on hold until an Admin decided.
- Other causes:
  - Scans could no longer find this file from {time} onward.
  - Previously at {path}.
  - {Status reason}. For example: "The path does not exist."
  - The owner’s account ({name}) was deactivated.
  - Its owner, {name}, was no longer an Admin.
  - This ended the Removal hold and confirmed the new path. / This ended the Removal hold. / This confirmed the new path.
- Of Purge now:
  - The deleted External folder was purged with them, so it can no longer be restored.
  - Remaining recoverable assets from an earlier entry.
- A reason the app no longer knows is shown as stored: its code, then each parameter as "(name: value, …)".

#### An entry's files

Opened by its "{n} files" disclosure. The first page of an entry that may still have Recoverable assets starts with:

> All remaining Recoverable assets: **Purge now…**

With no files:

> No files

Each file:

> {path} · {what became of it} · **Purge now…** *(only while it can come back)*
> Why, as below

What became of it:
- No asset
- In the Library
- Recovered {time}
- Removed {time}
- Removed again {time}
- Manually purged {time}
- Automatically purged {time}
- Purged
- Recoverable until {date}
- Still recoverable. Under it: "The Recovery window ended on {date}. {why}" where `{why}` is one of these reasons:
  - Scanning is paused. Altitude will check again when scanning resumes.
  - The directory is inaccessible. Its drive may be disconnected.
  - The External folder is on a Removal hold awaiting your decision.
  - Altitude has not yet verified the new path.
  - The next scan will check whether the asset can still be recovered.
  - The drive containing the original file is disconnected.
  - Altitude cannot read a directory that may contain the original file.
  - Altitude will retry reading a possible matching file.
  - Altitude has not yet read a new file that may match this asset.
  - The asset will be permanently deleted during the next daily purge.

Why, on a file:
- The file stayed on hold because Altitude could not verify it. The file or a parent directory may have been unreadable or a symbolic link, or the file may have been empty.
- The file stayed on hold because Altitude had not yet read a possible match at {path}.
- The file stayed on hold because Altitude found matching content at {path} but could not associate it with this asset.
- The file stayed on hold because it may have moved to an unreadable directory at {path}.
- Altitude recovered the asset by matching the file’s content.
- Altitude recovered the asset by matching the file’s name and image.
- This file matches {n} Recoverable assets by content or by filename and image. Altitude could not determine which asset to recover.
- The asset remains recoverable because another asset has identical content.
- Another asset already had the original file’s content, so Altitude could not recover this asset.
- Another asset already matched the file’s current content, so Altitude could not recover this asset.
- The file’s content had already been imported as another asset. *(Or "The file’s content had already been imported." when the asset is unknown.)*
- The asset had already been recovered from another file or permanently deleted.

"another asset" links to that asset when known. Its accessible name ends with " (opens in a new tab)".

**Buttons:** Show more (under the files, when more follow)

#### What a screen reader is told

- Purge now… and Restore… carry what they act on: "{name}", "all its recoverable assets", or "the asset for {path}".
- After a filter changes: "No entries match", "1 entry" or "{n} entries".
- After Show more: "1 more entry shown" / "{n} more entries shown", and for files "1 more file shown" / "{n} more files shown".

**Snackbar, when a read fails:** the **Request failures**

## 5. Results, search and the explorer

### Results

**Empty results**, over the grid:
- Browse: "No assets here"
- Triage: "No triaged assets here"
- The Trash: "Trash is empty", or "No assets in the Trash here" where the results are narrowed

Under it, where the same search finds something with the triaged items in, a link: "Show triaged items" in Browse, "Show
all results (in new tab)" in Triage.

**Describe search with no results**, under the results title:
- Where another filter has a chip: "Nothing within these filters looks like that."
- In Triage: "Nothing in Triage looks like that."
- Otherwise: "Nothing in this Library looks like that."

**Triage, results narrowed**, a warning notice under the toolbar: "Only showing Triage results. Show all results (in new
tab)"

**Triage summary**, a notice over the whole of Triage:
- With no items: "There are no items in triage."
- Otherwise "There is 1 item in triage." or "There are {n} items in triage.", then one sentence per to-do:
  - No folder: "All are in a folder." · "1 has no folder." · "{n} have no folder."
  - No Location: "All have a Location." · "1 has no Location." · "{n} have no Locations."
  - Unknown people: "None have unknown people." · "1 has unknown people." · "{n} have unknown people."
  - No Date Taken: "All have a Date Taken." · "1 has no Date Taken." · "{n} have no Date Taken."

  Each count is a link, read aloud as "Show the {1 item / n items} in triage with no folder" (with no Location, with
  unknown people, with no Date Taken).

**A person's results**, beside the name in the title, for an account that holds Organize: "Discarded" where the person is
a bad match.

**Snackbars:**
- "This folder is no longer in the Library", a warning, where the folder searched was deleted for good. The search runs
  again without it.
- "The search took too long", where a read of the results or the map passes the time limit.
- "Reading the TODO rows took too long", where Triage's TODO rows pass it.
- "The results changed, so the dialog closed", a warning, where what an open dialog was for changed under it.

**Screen readers** are told, after Select all: "All {total} selected" or "All {total} but {x} selected", `{total}` being
"{n}+" where the count is capped.

### Advanced search panel

**In a People or Locations field:** "No matches" where nothing matches what was typed, "Nothing to choose" where there is
nothing to pick, and, once the field holds 10 chips, "At most 10 people in one search" or "At most 10 Locations in one
search". Screen readers are told "1 option" or "{n} options" as the list changes, and "{label} added" or "{label} removed"
for a chip.

**Snackbars:** "Could not load the search panel" · "Could not load the calendar" · "Could not load the options"

### Explorer: folders, albums and Locations

**A tab, for an account without Organize**, a warning notice at its top: "You cannot create {folders / albums / Locations}
as you do not have the Permission to organize this Library"

**A folder dropped on another folder:**
- "Folder "{name}" moved into "{parent}""
- Refused, a warning: "Cannot move a folder into its own descendant" · "Cannot move a folder into a folder in the Trash" ·
  "Cannot move a folder in the Trash"
- Errors: "Error moving folder "{name}". Status: {status}" · "Error moving folder "{name}": {error}"

**Rename folder, on a folder deleted while the dialog was open**, a warning: "Cannot rename a folder in the Trash"

**Snackbars, when a read fails:** "Failed to load folder tree" · "Failed to refresh folder counts" · "Failed to load
albums" · "Failed to refresh album counts" · "Failed to load locations" · "Failed to refresh location counts". A count
refresh the app starts on its own fails without one.

**Screen readers** are told, on an External folder's row: ", External folder", then ", scanning now", ", paused", ",
unavailable" or ", on hold" where it is.

### People tab

**Empty pane:**
- "Everyone here is only in triaged items. Turn on Show triaged items to see them."
- "No one in the buckets switched on"

### Map

**Count, in the map panel:** "{n} item here" or "{n} items here", `{n}` being "{n}+" where the count is capped.

**Snackbar:** "Could not load the map: {error}"

## 6. Asset detail

### Asset detail

**An External asset whose original is away**, a warning notice on the stage: "The original is unavailable. This is the
Library's own copy, which can be smaller."

**An asset's page opened by its URL** for an asset that is gone, or one in Triage or the Trash for a Guest: the whole page
reads "Asset not found".

**Snackbars:** "Could not load the asset" · "Could not load the image" · "Could not load the video" · "Could not play the
video"

### Detail panel

**People:** "No one in this image" or "No one in this video" where nobody was found.

**Details:** "No date" under Date Taken where the asset has none.

**Snackbar:** "Could not load the asset's details"

### Face corrections

Changes made from a face's row in the Detail panel's People section.

**The Change list:**
- "No one matches" where nobody matches what was typed.
- For a nameless person, each option says what a pick does: "· merge {name} ({n} assets)" or "· this face". "1 asset"
  where it is one.
- The new name option: "Name {name} '{new name}' ({n} assets)" where the pick names the whole person, "Create '{new
  name}'" where it moves this face alone.
- A merge's first pick turns its option into the question, which screen readers are told too: "Merge {name} into
  {other}? Pick again"

**Remove:** "Remove (click twice)", then "Remove (last click)".

**Snackbar, on success:**
- "Moved to {name}"
- "Removed {name}"
- "{old name} is now {new name}"
- "{name} merged into {other}"

Where the face was its person's last, ". {name} had no other faces and was removed" follows.

**Refused, in the snackbar; nothing changes:**
- The face is already this person's
- A person with this name already exists
- The **Name errors** of Rename person, for a typed name: Use at least 2 characters · Use no more than 80 characters ·
  Remove any control characters · Shorten this value · Names such as "Unknown 42" are reserved.
- The **Permission refusals**, without "Forbidden: "

**Stale, in the snackbar; the section reloads:**
- This face was moved or removed meanwhile
- This person was merged or removed meanwhile
- The person to merge into was merged or removed meanwhile
- This person has a name now
- The faces of an asset in the trash cannot be changed
- Person [{id}] is not live *(where the person picked was merged away or discarded since the list loaded)*

**Errors, in the snackbar:** "Could not change the face" · "Could not load the people"

### Edit panel

**Why an asset cannot be edited**, in the panel, in the Edit toggle's tooltip, and as a warning on E:
- Only a still image can be edited
- An asset in the trash cannot be edited
- The original of this asset is unavailable
- This browser cannot draw an Edit: it has no WebGL2
- The browser could not decode this image
- This browser turns this photo otherwise than the server, so it cannot draw its Edit

**Status:**
- While changes are held: "Not saved · Enter or Done saves, Esc cancels", and on the stage "1 edit pending" or "{n} edits
  pending"
- The save: "Saving…" · "Saved · the original is untouched" · "Could not save" · "Changed elsewhere · showing its latest
  Edit"

**Snackbars:**
- "This photo was changed elsewhere; showing its latest Edit", a warning, where another save came first.
- "No straight lines to level the image by", a warning.
- "Auto-straighten is busy with other photos; try again in a moment", a warning.
- Errors: "Could not save the Edit" · "Could not read the Edit" · "Could not level the image" · "The original file of this
  asset is missing" · "The original file of this photo cannot be read"

## 7. Curation

**Opening it on a selection too large**, a warning snackbar: "Curation compares at most {n} images at a time"

**Header and end screen:** "No sequences left" · "1 sequence left" · "{n} sequences left"

**A set:**
- "Fewer than two images are left to compare"
- "Showing the first {n} of {total} frames. The Sequence stays in the queue with the rest."
- "Too close to call"
- "Press 1 or 2 to keep a frame", while no frame is kept
- On a frame: "Not measured" · "The only frame with no problem"
- A warning where every frame is in one Bundle: "Every frame is {Bundle}: {readings}", or "Every frame is {Bundle} by one
  of: {readings}" where no one reading holds for all. `{Bundle}` is Poor faces · Blurry · Too dark · Too bright.
  `{readings}`, joined by "; ": "at least {v} crushed shadows, the limit {l}" · "at least {v} blown highlights, the limit
  {l}" · "luminance at most {v}, under {l}" · "luminance at least {v}, over {l}".
- A frame's reasons, the Bundle showing the first, then ", and {n} more":
  - Face quality {v} against {b}, that person's best
  - No face of a person found in {x} of {n} frames
  - Face sharpness {v} against {b}, that person's sharpest
  - Sharpness {v} against {b}, the Sequence's sharpest
  - {v} crushed shadows, the limit {l}
  - {v} blown highlights, the limit {l}
  - Luminance {v}, under {l}
  - Luminance {v}, over {l}
  - Luminance {v} against {b}, the Sequence's nearest the target

**Footer:** "1 frame to trash is in an album or Location" · "{n} frames to trash are in an album or Location"

**After a Resolve:** "Kept {1 frame / n frames}, trashed {1 frame / n frames}"

**Where a set cannot be read:** "This set could not be read", with Try again.

**At the end of the queue:** "All done"

**Errors, in the snackbar:** "Error in Curation: {error}" · "Error reading the sequences to curate: {error}". Among the
`{error}`s: "The library is busy: nothing was saved. Try again in a moment" · "This Undo is no longer valid" · "A Pick is
no live asset of the repository"

## 8. Import

### Uploads

The File upload and Folder upload sections of the Import page.

**Under the section:**
- "Choose a destination folder", an error, where Skip Triage or Keep folder structure is on and no folder is chosen.
- "Keep this page open until the upload ends.", while it runs.
- Progress: "Reading…" · "Cancelling…" · "{x} of {1 file / n files} · {sent} of {total} {unit}", then " · {f} failed"
  where files failed. `{unit}` is B, KB, MB, GB or TB.
- "Nothing to import there", a warning, where nothing picked can be imported.
- "The upload was cancelled.", a warning, where it was cancelled while the files were read.
- At the end: "Sent {1 file / n files}." or "Sent {x} of {1 file / n files}.", then any of " {f} failed.", " The upload
  was cancelled.", " The upload was stopped.". A warning where not every file was sent.

**Errors, in the snackbar:**
- "Could not start the upload: {error}". Among the `{error}`s: "The destination folder is in the Trash" · "An External
  folder is read-only and cannot be altered or moved into a managed folder." · "Use no more than 255 characters" · "The
  library is busy: nothing was saved. Try again in a moment"
- "The upload was stopped: {error}". Among the `{error}`s: "Import [{id}] is complete and takes no more files" · "The
  library is busy: nothing was saved. Try again in a moment"
- "The Import could not be closed: it stays in progress until the server restarts"

### Import history

**With no Imports:** "Nothing imported yet. Every upload appears here, and every scan of a Watch folder or an External
folder that finds files."

**An Import:**
- "{who} · {time} · into {destination}", `{who}` being "Watch folder", the account's name or "Deleted account", and
  `{destination}` a folder's path or "Triage". " · interrupted by a restart" follows where a restart cut it short.
- An upload of files with no name of its own is titled "1 file" or "{n} files".
- Its counts, each where it is not 0: "{n} imported" · "{n} already in the Library" · "{n} unsupported" · "{n} failed",
  and "{n} remaining" while it runs.
- Under its list: "Showing {n} of {total} Imports"

**Its files**, once expanded:
- "No files" where none fits the filter, and "Showing {n} of {total} files" where more follow.
- Each file's outcome: imported (opens in a new tab) · pending · already in the Library · unsupported · failed
- A file already in the Library says where: "Already in the Library: {where}", `{where}` being "Triage", "Top level" or
  the folder's path, or "The copy it matched is not in the Library".
- A failed or unsupported file says why:
  - Duplicate asset
  - Unsupported media type
  - Cannot decode image
  - Cannot decode video
  - Storage error
  - Import queue unavailable
  - Interrupted by a restart
  - Upload failed
  - Cannot read the file
  - Cannot read the file's name
  - The path holds a NUL character, which cannot be stored
  - The destination folder is in the Trash
  - A folder of the path cannot be created: {why}, `{why}` being "An External folder with this name already exists
    here", "its name is taken", "Use no more than 250 characters" or "Shorten this value"
  - The account that imported this file no longer exists
  - The account that imported this file is deactivated
  - The External folder is paused
  - The External folder was removed
  - The External folder's path was changed
  - The file changed or was removed while it was read
  - Unknown error
  - The name of the error's class, such as "SamePersonDetectedTwiceException", for any other cause

**Where the status feed gives up reconnecting**, a warning notice: "The import status stopped. Reload the page to
reconnect."

### Watch folders

The Watch folder cards of the Import page.

**With no Watch folders:** "No Watch folders. Add one to import everything that arrives in a folder on the server." to an
Admin, "No Watch folders. An Admin can add one." to others.

**A card:**
- "into {path}" or "into Triage", then "scanning now", "scanned {time}" or "not scanned yet".
- "{n} imported", then ", {n} failed" where files failed.
- " · deletes imported files" where it does, and " · keeps imported files while an External folder may have them" while
  it keeps them.
- The status: "Watching", "Paused" or "Unavailable", then why, as written here: lower case, with no full stop.
  - Paused: its owner was deactivated · its owner is no longer an Admin · destination folder is in the Trash · nothing,
    where an Admin paused it
  - Unavailable: the path does not exist · the path is not a directory · the path is not readable · the path overlaps a
    directory where the app keeps its own files · this path contains a directory used by Altitude ({path}) · the path is
    not writable, so imported files cannot be deleted · the path overlaps another Watch folder · the path overlaps an
    External folder
  - Unavailable after a scan that left a problem: the Notes of the **External folder** dialog, joined by "; ", with no
    full stop.

**Where a deleted External folder holds up the deletion of imported files**, under the card. To an Admin, one paragraph
per External folder:
- The deleted External folder "{name}" holds up their deletion until {date}, unless you purge it now in the External
  folder history.
- Where it is of another Library: The deleted External folder "{name}" of the Library "{library}" holds up their deletion
  until {date}, unless you purge it now in that Library's External folder history.
- Where it is being purged, the end reads: holds up their deletion until its purge is done.

To others:
- A deleted External folder holds up their deletion until {date}, unless an Admin purges it now.
- Deleted External folders hold up their deletion until {date}, unless an Admin purges them now.
- Where they are being purged: … until its purge is done. · … until their purges are done.

**Snackbars:** "Scanning {name}" · "{name} paused" · "{name} resumed" · "The failed files of {name} are read again by its
next scan". On Scan now from a card shown before a change, a warning: "The Watch folder is paused" · "The destination
folder is in the Trash".

## 9. Sign-in, accounts and settings

### Login

**Under the form, on a refused login:** "Wrong email, username or password"

### Opening a Library

The whole page reads, where a page is opened:
- With no Library the account sees: "There is no library to open"
- For a Library that does not exist or that the account cannot see: "Library not found"

### Users page

**A card:** "Status: Active" or "Status: Deactivated". Under New Libraries: "All" for an Admin, "Off" where the flag is
off, then "On" for a Guest, "On · Access only" for a User with no Permission, "On · {permissions}" for a User with some.

**An empty tab:** "No Admins" · "No Users" · "No Guests"

**Snackbars:** "{name} deactivated" · "{name} reactivated"

### Settings

**Snackbar:** "Settings saved"

**Under a setting:**
- Saved but not yet running: "Saved {saved}, running {running} until the server restarts"
- Import parallelism, what runs: "Running {n} threads: {why}" ("1 thread" where it is one), `{why}` being "the Setting",
  "capped by import.parallelism.max", or "automatic, half of {n} cores or {x} GB of {y} GB", then ", never fewer than 2"
  where the floor applies.
- Errors, after Save:
  - Must be a number · Must be a plain decimal, with no exponent · Must be a whole number
  - Must be at least {min} · Must be above {min} · Must be at most {max} · Must be below {max}
  - Must contain {z}, {x} and {y} · Must be an http or https URL
  - Must be at least the smallest face · Must be at least four times the match count · Must be at least the keep
    threshold · Must be at least the minimum cluster frames · Must be under the bright limit · Must be over the dark limit
    · Must be 0 or at least the recovery window · Must be at most the External folder history
