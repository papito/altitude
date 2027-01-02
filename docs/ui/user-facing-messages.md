# User-facing messages

Every dialog, and every message outside one (snackbars, notices, inline errors, status lines, empty states), with each
permutation. Parts 1 to 4 are the dialogs. A change to the words changes this file; other docs point here and do not
repeat them. How to word a dialog: [dialogs.md](dialogs.md).

- Left out: messages only an API caller can get, and labels, placeholders and button names except where they report a
  state.
- A message whose text is internal (an ID in brackets, a class name) is listed as it reads.
- `{…}` is filled in at runtime: `{name}`, `{n}`, `{x}` and `{y}` for names and counts, `{path}` for a path on the server,
  `{date}` for a day in the viewer's date format, `{interval}` for a scan interval ("5 min", "1 h", "1 h 30 min").
  `{assets}` is "1 asset" or "{n} assets", unless the section says otherwise.
- **Bold** is bold in the app. A `>` quote is a dialog's body, one paragraph for each quoted paragraph. A list of bodies
  gives a dialog's cases. "·" separates alternative messages.
- A dialog's title is its heading without the parenthesis, unless **Title** says otherwise.
- **Buttons** are in the app's order: Cancel first (listed even where a popover hides it), the main action last. In a
  column, the main action comes first and Cancel last. They are listed again under a case only where they differ. A dialog
  with nothing to act on has none: the × and Escape close it.

## Shared errors

Dialogs below name these sets in bold.

- **Name errors:** This field is required · Use no more than 250 characters · Remove tabs, line breaks, or other control characters. · Enter a shorter value.
- **Folder name errors:** the Name errors, then A folder with this name already exists here · A Triaged folder with this name already exists here · An External folder with this name already exists here
- **Location name errors:** the Name errors, then A Location or Category with this name already exists · A Triaged Location already has this name · A Triaged Category already has this name
- **Parent folder errors:** The parent folder does not exist · The parent folder is in the Trash · This External folder is read-only and can’t be changed or moved.
- **Path errors**, under Path on the server in the Watch folder and External folder forms:
  - As it is typed: This field is required · Remove tabs, line breaks, or other control characters. · Enter the folder’s full path on the server. · Path limit is 2,600 bytes. · Enter a valid path
  - As the server finds it: This directory does not exist on the server · This is not a directory · The server cannot read this directory · This path overlaps a directory used by Altitude
  - Where it overlaps a directory already in use:
    - “{name}” already watches this path.
    - This path is inside the Watch folder "{name}" ({path})
    - This path contains Watch folder “{name}” ({path}).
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
  - Where the other Watch folder or External folder belongs to another Library, ` of the Library "{library}"` follows its name or path. For a Watch folder that already uses the path, the suffix goes before "already watches this path." For example: This path is inside the Watch folder "Phone" (/mnt/phone) of the Library "Family"
- **Storage errors**, in the New library dialog and in Setup:
  - Choose where to keep the Library’s files
  - “{name}” is no longer available. Choose another. *(the Object store was taken out of the config file since the form was opened)*
  - Where the Object store fails its check, "Nothing was created: {cause}.", where {cause} is "the Object store does not answer, or is failing" · "the Object store rejects the server’s keys, their rights or the region" · "the bucket does not exist" · "the Object store is getting more requests than it accepts" · "the Object store could not carry out a request"
- **Any dialog**, in the snackbar: "The server did not respond. Please try again." where no answer came, and "Action couldn’t be completed." where a refusal comes after its dialog closed.
- **Request failures**, in the snackbar, for any request of the app with no message of its own: "The server could not complete the request. Please try again." · "The server did not respond. Please try again." where no answer came. The path and the status go to the browser's console. Where the server words the refusal in plain text, its words show instead: as a warning for a 409, as an error for a 403 or a 503.
- **`{error}`**, in a message that ends with it: the server's reason, or else "The server could not complete the request" · "The server took too long to answer" · "The server could not be reached" · "Something went wrong on this page", for a failure of the page's own script. The details go to the browser's console.
- **Permission refusals**, where a page was open before the account lost what it needs, or a URL was typed. In the snackbar, or as the whole page for a page opened by its URL. Inside an `{error}` the "Forbidden: " is left out.
  - "Forbidden: Requires {permission} in this Library." The Permission is Import · Organize · Edit metadata · Manage metadata · Edit images · Purge · Curate own or Curate all · Curate own, Curate all or Trash.
  - Forbidden: Admin only
  - Forbidden: Unavailable to Guests.
  - Forbidden: needs the Create Users or Create Guests Permission in a Library
  - Forbidden: Enable Create Libraries on this account.
  - Forbidden: the account is deactivated
  - Forbidden: Grant only the access you’re allowed to share.
  - "Forbidden: You can’t move {n} selected assets to Trash." · "Forbidden: You can’t restore {n} selected assets." · "Forbidden: You can’t curate {n} selected assets." For one asset, use "1 selected asset".
- **A Feature that is off**, where a page was open before it was turned off: "This Library has {Triage / Folders / Albums / Locations / People} turned off." It is a warning in the snackbar, or the `{error}` of a request whose message ends with one, such as a move or a sort of picked assets or an Undo: "Error undoing the change: This Library has Triage turned off."
- **Gone meanwhile**, where something picked was deleted for good since it was shown, under the field or inside an `{error}`: "Album no longer available." · "Location no longer available." · "Folder no longer available." For assets, "1 selected asset is unavailable." or "{n} selected assets are unavailable."
- **Not found**, where a request names something that is gone, or that the account may not see, and no message above fits: "{Name} no longer available.", where {Name} is Asset · Person · Face · Import · Album · Location · Folder · Watch folder · External folder · Custom field · Library · Account. Anything else: "Not found."
- **Files out of reach**, where a request needs a file of a Library whose Object store cannot be used, Scan now and Export too: "This Library’s files can’t be reached right now."

## 1. Batch ops and the dialogs that choose a target

### Batch op confirmation: what every op shares

It opens after Select all, for an op on everything the search matches. Purge and Restore also open it for picked assets,
and Move out of Triage with nothing selected. In this part "after Select all" includes after Strong matches only, and
"picked assets" are those picked by hand or with Visible.

The body is one paragraph, in this order: the op's question; the skipped assets (Move and Move to Trash only); the assets
hidden in stacks.

- **Skipped assets:** "Altitude will skip {x} excluded assets and {y} assets in External folders." With one reason:
  "Altitude will skip {x} excluded assets." or "Altitude will skip {y} assets in External folders." For one: "1 excluded
  asset", "1 asset in an External folder".
- **Assets hidden in stacks**, in every dialog of an op that states a number (Set date taken, Shift date taken, Edit
  fields and Export for picked assets too): "This includes {x} assets hidden in stacks." For one: "1 asset hidden in
  stacks". Nothing is hidden in the Trash.
- **External assets alone**, instead of the question:
  - Move: "This asset cannot be moved because it belongs to an External folder." · "These {n} assets cannot be moved
    because they belong to External folders."
  - Move to Trash: "This asset cannot be moved to Trash because it belongs to an External folder." · "These {n} assets
    cannot be moved to Trash because they belong to External folders."
- Restore and Purge count only the picked assets still in the Trash, and say nothing of those that left it.

**Snackbars**, for picked assets as after Select all. Here and in Add to album and Set location, `{assets}` is
"Asset", "{n} assets" or "No assets", with those hidden in the stacks taken:

- Move: "{assets} moved to folder "{name}"" · "{assets} moved to the root folder"
- Move to Trash: "{assets} moved to Trash"
- Restore: "{assets} restored"
- Purge: "{assets} permanently deleted"
- Remove from album: "{assets} removed from album "{name}""
- Remove from location: "{assets} removed from Location "{name}""
- Shift date taken: "{assets} shifted by {change}"
- Set date taken: "Date Taken set on 1 asset" · "Date Taken set on {n} assets" · "No assets changed. They already have this
  Date Taken.", a warning
- Edit fields: "Changed {field} on {n} assets" · "Changed {n} fields on {n} assets" · "No assets changed. They already match.", a warning. For one, use "1 asset"
- Move out of Triage: "Moved 1 asset out of Triage" · "Moved {n} assets out of Triage" · "No assets moved out of Triage"
- Stack: "{n} assets in the stack"
- Unstack: "1 asset no longer hidden in a stack" · "{n} assets no longer hidden in a stack" · "No assets are in a stack", a warning

What an op left follows after "; ", or stands alone where it did nothing:

- Move and Restore: "{n} skipped because identical assets already exist"
- "one asset is in an External folder and cannot be moved" · "{n} assets are in External folders and cannot be moved", and "moved to Trash" for Move to Trash
- With External assets alone: the **External assets alone** sentences.

**An Undo button** is on the messages of Move, Move to Trash, Remove from album, Remove from location, Set date
taken, Shift date taken, Edit fields, Move out of Triage, a drop of a Custom field's value, Add to album, Set location and Asset detail's
Remove from stack and Date Taken, also where some assets were left, but not where nothing changed. It is also on "No assets moved to folder "{name}"" (a Move that only
added its folder), "No assets added to album "{name}"" (an add that only created its album), "No assets set to Location
"{name}"" (a set that only created its Location, or took a Triaged one into Browse), and the snackbars of Delete album,
Delete location, Delete category, Delete folder (unless the folder was already in the Trash), a folder dropped on
another (if it moved) and the Duplicates page. Screen readers are told ". Undo is available" after the message. Library History and User History
have one on an opened entry too, while its change can still be undone.

**After Undo**, in the snackbar, for every kind of change. `{assets}` is "1 asset" or "{n} assets":

- "Undoing…", as information, once it takes longer than a second
- "Change undone for {assets}", or "Change undone" where the change involved no assets, such as a Move that only added its
  folder, or the delete of a category
- "Change undone for {assets}; {x} skipped because of later changes", or "Change undone; {x} skipped because of later
  changes" where no asset went back but something else was undone, a warning
- "Nothing undone because of later changes", a warning

**Errors, in the snackbar:** "Error moving assets: {error}" · "Error moving assets to Trash: {error}" · "Error moving assets out of Triage: {error}" · "Error removing assets from album: {error}" · "Error removing assets from a Location: {error}" · "Error stacking assets: {error}" · "Error unstacking assets: {error}" · "Error undoing the change: {error}", with an Undo button unless the {error} is "Undo is no longer available."

**Refused, as the `{error}` of a Stack or an Unstack:**

- Select at least two assets to stack.
- A stack holds up to 500 assets.
- Assets in different folders can’t be stacked. Move them to one folder first.
- Assets in different folders can’t be stacked, and this Library has Folders turned off. *(with Folders off)*
- Assets in Triage can’t be stacked with assets outside it.
- "You can’t stack {n} selected assets.", and "1 selected asset" for one

**Refused, in the snackbar:**

- Assets in External folders cannot be moved. *(External assets alone, to a new folder)*
- The destination folder is in the Trash
- Select individual Describe search results. *(Move out of Triage in a Describe search, with nothing selected)*
- Run this search in Triage to move all matches out.
- The shift would move a date outside the years 1 to 9999.
- The results have changed. Nothing was deleted. Search again before purging.
- An identical asset was imported during the operation. Nothing was restored. Please try again.

### Move to folder (a drop on a folder)

Assets dropped on a folder after Select all. **Buttons:** Cancel · Move.

- Move **{assets}** to **"{name}"**?
- Move **{assets}** to the root folder?
- Nothing to move: "There is nothing to move.", or **External assets alone**.

### Move to Trash

From the Trash button after Select all. **Buttons:** Cancel · Move to Trash.

- Move **{assets}** to Trash?
- Nothing to move: "There is nothing to move to Trash.", or **External assets alone**.

### Restore assets

From Restore in the Trash, after Select all or for picked assets. **Buttons:** Cancel · Restore.

- Restore **{assets}**?
- Nothing, after Select all: "There is nothing to restore."
- The only picked asset has left the Trash: "This asset is no longer in the Trash."
- All the picked assets have left it: "None of the selected assets are still in the Trash."

### Purge assets

From Purge in the Trash, after Select all or for picked assets. **Buttons:** Cancel · Delete.

- Delete **{assets}** permanently?
- Nothing, after Select all: "There is nothing to delete."
- Picked assets that left the Trash: the two sentences of **Restore assets**.

### Remove from album

While an album is viewed, after Select all. **Buttons:** Cancel · Remove.

- Remove **1 asset** from the album **"{name}"**? The asset will remain in the Library.
- Remove **{n} assets** from the album **"{name}"**? The assets will remain in the Library.
- There is nothing to remove.

### Remove from location

While one Location is viewed, after Select all. **Buttons:** Cancel · Remove.

- Remove **1 asset** from Location **"{name}"**? The asset will remain in the Library.
- Remove **{n} assets** from Location **"{name}"**? The assets will remain in the Library.
- There is nothing to remove.

### Move out of Triage

In Triage, after Select all or with nothing selected. **Buttons:** Cancel · Move out of Triage.

- Move **{assets}** out of Triage?
- There is nothing to move out of Triage.

### Edit fields

From Actions › Edit fields in the selection toolbar. A drop on a field without Presets in the Fields tab opens it with
that field alone, as does a drop of a value after Select all, the value chosen. **Buttons:** Cancel · Apply.

> Altitude will apply your changes to **{assets}**.

**Rows**, one for each Custom field, under the headings Field · Now · Change · To:

- Now: "None" · up to three values, each with "{x} of {n}", or "all" where every asset has it, then "+{x} more" · for a text field "Text on 1 asset" or "Text on {x} assets". With one asset the values have no number.
- Change: "As is" · "Set", or "Add" in a field of several values · "Remove", in a field of several values · "Clear". The last two only where an asset has a value.
- To: the values to pick from, and a text field. Its placeholder is "Find a value or type another" in a keyword field without Presets · "Or add a Preset", or "Add a Preset" where there is none yet, for a holder of Manage metadata · "Find a value or add a Preset" or "Find a value" where there are more Presets than the row lists · "Or type another" for Remove, where the assets have more values than the row lists · "https://" · "Replaces any text the assets have". For Clear, "Clears this field on 1 asset" or "Clears this field on {x} assets".
- No assets: "There is nothing to edit."
- The last Custom field was deleted meanwhile: "This Library has no Custom fields."

**Errors**, under the row's value: This field is required · Choose one of the options · Enter a date, such as 2024-06-01 · Enter a number in decimal notation, such as 0.001 · Use no more than 15 digits · Use an HTTP or HTTPS URL. · Use no more than {n} characters · Remove tabs, line breaks, or other control characters. · Remove control characters. · This Custom field takes only one value *(it was limited to one while the dialog was open)*

**Snackbar, where the search for values fails:** "Could not load the options"

### Set date taken

From Actions › Set date taken in the selection toolbar. **Buttons:** Cancel · Set.

- Set the Date Taken of **1 asset**? · Set the Date Taken of all **{n} assets**?
- No asset left: "There is nothing to set."

**Fields:** Date · Time, both blank, with "Leave the time blank if you don’t know it."

**Errors**, under the field: This field is required · Enter a date, such as 2024-06-01 · Enter a time, such as 03:00. The
browser says what is wrong with a missing or half-typed value first.

### Shift date taken

From Tools › Shift date taken in the selection toolbar. **Buttons:** Cancel · OK.

- 1 asset: no sentence, only the fields.
- Shifts all **{n} assets** by the same amount.
- Some with a date but no time, or with no date, added: "Altitude will skip {assets} without a recorded capture time and
  {assets} without a recorded capture date." With one reason: "Altitude will skip {assets} without a recorded capture
  time." or "Altitude will skip {assets} without a recorded capture date." With one asset to shift, this sentence alone.
- None with a date: "This asset has no recorded capture date." · "None of the selected assets have a recorded capture
  date."
- None with a time, but some with a date: "This asset has no recorded capture time." · "None of the selected assets have a
  recorded capture time."
- No asset left: "There is nothing to shift."

**Fields:** a date and time, "Date Taken" for one asset and "Earliest Date Taken" for several. "Shift": "Enter a date
and time", "No change", or the change, such as "+1 day, 4 hours" or "−2 hours, 30 minutes".

### Export

From Tools › Export in the selection toolbar, and from Export in a folder's ⋯ menu. **Buttons:** Cancel · Download.

> **{assets}**, {size}
>
> This includes {h} assets hidden in stacks.
>
> {y} assets can’t be read right now and will be left out.

The count and the size leave out the assets that cannot be read. For one: "1 asset can’t be
read right now and will be left out."

- Nothing to export: "There is nothing to export."
- No original can be read: "This asset can’t be read right now." · "None of these assets can be read right now."

**Fields:**

- "What to export" (hidden with Folders off): "Export files", with "All files together, without folders" · "Export tree",
  with "Files in their Library folders"
- "Download as": Separate files · Zip · Tar
- Under them, where separate files are not offered: "Export tree needs zip or tar." with Export tree chosen · "Separate
  files are limited to 25 assets." with Export files chosen
- For an archive: Saves as {archive name}. That is "{folder}.zip" for a folder, and "{library} {year-month-day}.zip" for a
  selection or the root folder, or the same with ".tar". A character that Windows does not allow in a file name becomes "_".

**Refused, in the snackbar**, or else the **Request failures**:

- When the dialog is asked for or Download is pressed while the Library’s files cannot be reached: the **Files out of
  reach** sentence, an error.
- When Download is pressed and nothing can be exported any more: the sentences of "Nothing to export", as a warning.
- When the archive itself is refused after that check has passed, whatever the reason: "The server could not complete the
  request. Please try again.", an error.

### Export: `NOT EXPORTED.txt`

The last file of an archive, at its top level, only where an asset was left out or is incomplete. After the
first line come the parts that apply, in this order, with one line per file.

> Exported from the Library "{library}" on {year-month-day}.

> NOT EXPORTED
> These files are not in this export:
>
> {folder path}/{name}: {reason}

The reasons:

- The original is missing or could not be read.
- For an asset in an External folder: The original could not be read. Its drive may have been disconnected.
- An error occurred while reading the original.
- The asset was removed from the Library during the export.

> INCOMPLETE
> These files are incomplete because their originals could not be read to the end. They may not open:
>
> {folder path}/{name}

In the last part, ` (in this export: {path})` follows a file whose path in the export differs from its path in the Library.

### Move to folder (the Actions menu)

From Actions › Move to folder in the selection toolbar. **Buttons:** Cancel · Move.

- Picked assets: no sentence, only the folder chooser.
- After Select all: "Move **1 asset**?" · "Move all **{n} assets**?", without "all" where some are in External folders. No
  sentence on skipped assets.
- Nothing to move: "There is nothing to move.", or **External assets alone**. No folder chooser.

**Fields:**

- "Recent", over a list read aloud as "Recent destinations"
- A filter box, placeholder and label "Filter folders", with a New folder button beside it. With no match: "No folders match"
- The folder tree, read aloud as "Folders": the root folder's row is "/", tooltip "The root folder"; a Triaged folder is read aloud as "{name}, Triaged folder"; a branch's button as "Subfolders of {name}"
- A new folder's row: a radio read aloud as "New folder", a field with placeholder and label "New folder name", and a × with the tooltip "Cancel folder creation"
- Destination: "Choose a folder", "Name the new folder", or "{folder above} › **{name}**"

**Errors:** under the new folder's name, **Folder name errors**; under the Destination (the folder it was to go in),
**Parent folder errors**.

### Add to album

From Actions › Move to album in the selection toolbar. **Buttons:** Cancel · Add.

- Picked assets: no sentence, only the album field.
- After Select all: "Add 1 asset to the album?" · "Add all {n} assets to the album?"
- Nothing to add: "There is nothing to add." No field.

**Fields:** a drop-down of every album by name (screen readers: "Album"), its last option "New album…". With it chosen, or
with no album yet: a text field, placeholder "New album name".

**Errors:** under the new album's name, **Name errors** · Album already exists. Under the album field, why the album chosen
is no longer there. Over the form, with no assets submitted: "Select at least one asset."

**Snackbar:** "{assets} added to album "{name}"" · "Already in album "{name}"" · "Error adding assets to album: {error}"

### Set location

From Actions › Set location in the selection toolbar. **Buttons:** Cancel · Set.

- Picked assets: no sentence, only the Location field.
- After Select all: "Set the Location of 1 asset?" · "Set the Location of all {n} assets?"
- Nothing to set: "There is nothing to set." No field.

**Fields:** a drop-down of the Locations (screen readers: "Location"), each "{category} › {name}", or "{name}" for one in no
category, then "None (clear existing)", and last "New location…". With the last one chosen, or with no Location to offer
(which leaves None out too): the fields of **Add location**.

**Errors:** under the drop-down, why the Location chosen cannot take the assets or is no longer there. At the fields of a new
Location, the errors of **Add location**. Over the form, with no assets submitted: "Select at least one asset."

**Snackbar:** "{assets} set to Location "{name}"", then ". {n} had another Location." if any had, or ". It had another
Location." for one asset · "Already in Location "{name}"" · "Error setting the Location of assets: {error}" · the "Place
search failed" of **Add location**. Where the name of a new Location was a Triaged Location's, the first one ends with:
"“{name}” keeps its own pin and Category.", or "“{name}” keeps its own pin." for one in no category.

**Snackbar, for None:** "Location cleared on 1 asset" · "Location cleared on {n} assets" · "No assets changed. None of them has
a Location.", a warning.

### Fields tab

No dialog of its own. A drop of assets on a value, or of a value on an asset, runs at once. A drop on a field whose values
are typed, or of a value after Select all, opens **Edit fields**.

- The heading "Tag & Discover", with "Click a value to search by it. To add a tag, drag/drop in either direction (one photo or many)." An account without Edit metadata has "Discover", with "Click a value to search by it."
- The heading "Tag", with "Drag photos onto a field, then type the value."
- A field that uses Presets and has none says "No Presets". A row under a drag says "Add" or "Set", or "Add…" or "Set…" where the dialog asks for the value.

**Snackbar:** "Added {value} to {assets}" · "Set {field} to {value} on {assets}", followed by ". {x} had another value."
where any had · "No assets changed. They already have {value}." and "No assets changed. {field} is already {value}.",
warnings · "At most 50 Field values in one search", a warning, where a click would pick one more · "Error changing
{field}: {error}" · "Failed to load fields" · "Failed to refresh field counts"

### Move to category

From "Move to category" in a Location's ⋯ menu in the explorer. **Buttons:** Cancel · Move.

> Choose a category for **"{name}"**.

A drop-down (screen readers: "Category"): "(none)" first, then every category by name. **Errors**, under it: why the move
is refused, or that the category chosen is no longer there.

### Empty Trash

From the "Empty Trash" button at the top of the Trash. **Buttons:** Cancel · Delete everything permanently.

> Delete everything in the Trash permanently?

After it, the Trash reads "Trash emptied".

### Clear selection

Before a search, sort, grouping, layout or map area that the user picks would clear the Selection. Leaving or reloading the
page has the browser ask instead, in its own words. **Buttons:** Cancel · Clear selection.

> Clear the selection and continue?

## 2. Folders, albums, Locations, People and the Edit panel

### Add folder

From "Add folder" over the folder tree, or in a folder's ⋯ menu. **Title:** Add folder, or Add folders after "Add
multiple". **Buttons:** Cancel · Add.

**Fields:** one name field (read aloud as "Folder name"), placeholder "New folder name", with a link "Add multiple" under
it. That link gives five fields (read aloud as "Folder name", "Folder name 2" … "Folder name 5"), same placeholder, and no
link.

**Errors:** under each refused name, **Folder name errors** · This name is already in the list *(an earlier field of the
same add has it)*. Once, under the names, for the folder added in: **Parent folder errors**.

**Snackbar**, for existing Triaged folders: "“{name}” is now available in Browse." · "“{a}”, “{b}” and “{c}” are now
available in Browse."

### Rename folder

One name field (read aloud as "Folder name"), placeholder "New folder name". **Buttons:** Cancel · Rename. **Errors**, under
the name: **Folder name errors**.

### Delete folder

No dialog where the folder and its subfolders hold no assets outside the Trash and no Watch folder sorts into them.
**Buttons:** Cancel · Delete.

> Delete **"{name}"** and all its subfolders? Their assets will be moved to the Trash.

Where Watch folders sort into it, or into a folder below it, one more paragraph (the last two names are joined with "and"):

- One: "⚠ The Watch folder **{watch folder}** imports files into this folder or its subfolders. Scanning will pause until
  the folder is restored or an Admin selects a new destination."
- Several: "⚠ The Watch folders **{a}**, **{b}** and **{c}** import files into this folder or its subfolders. Scanning will
  pause until the folder is restored or an Admin selects a new destination."

**Snackbar:** "Folder "{name}" deleted", with Undo

### Add album and Rename album

**Title:** Add album · Rename album. One name field (read aloud as "Album name"), placeholder "New album name".
**Buttons:** Cancel · Add, or Cancel · Rename. **Errors**, under the name: **Name errors** · Album already exists.

### Delete album

**Buttons:** Cancel · Delete.

> Delete album **"{name}"**?

**Snackbar:** "Album "{name}" deleted", with Undo

### Add location

From "Add location" in the Locations tab, or "Add your first location" where there are none. **Buttons:** Cancel · Add.

**Fields:**

- Name (a labeled field, no placeholder)
- Category: a select whose first option is "(none)", then every category by name
- Search places *(only where the place search is turned on in Settings)*: a field with the placeholder "Place name", and a Search button. Under it the places found, each by its label, or "No places found".
- The map, where the pin is placed
- Under the map, where the pin is: "No pin placed", then "{latitude}, {longitude}" once it is placed

**Errors:**
- Under the name: **Location name errors**
- Under Category: the reason the category is refused, or that it is no longer there.
- Under the map: Place the pin on the map

**Snackbar:** "Place search failed: {error}", where {error} is "The geocoder could not be reached", "The geocoder answered {status}" or "The geocoder did not answer with a list of places". Where the name was a Triaged Location's: "“{name}” is now in Browse with the same pin and Category." or "“{name}” is now in Browse at the top level, with the same pin."

### Add category

One name field (read aloud as "Category name"), placeholder "New category name". **Buttons:** Cancel · Add. **Errors**,
under the name: **Location name errors** *("A Location or Category with this name already exists" for a category too)*.
**Snackbar**, where the name was a Triaged Category's: "“{name}” is now available in Browse."

### Rename location and Rename category

**Title:** Rename location · Rename category. One name field, read aloud as "Location name" or "Category name", placeholder
"New location name" or "New category name". **Buttons:** Cancel · Rename. **Errors:** as Add category's.

### Delete location and Delete category

**Title:** Delete location · Delete category. **Buttons:** Cancel · Delete.

- Delete Location **"{name}"**?
- Delete category **"{name}"**? Its Locations will move to the top level, and their assets will not be affected.

**Snackbar** (both): ""{name}" deleted", with Undo

### Rename person

From the pencil beside a person in the People tab, or the person's name in the title over their results. One name field
(read aloud as "Person name"), placeholder "New person name". **Buttons:** Cancel · Rename.

**Errors**, under the name: This field is required · Use at least 2 characters · Use no more than 80 characters · Remove
tabs, line breaks, or other control characters. · Enter a shorter value. · Names such as "Unknown 42" are reserved. · A
person with this name already exists

In the dialog, with a button only an account that holds Organize gets:

- Another person's name: "{other} already exists. [Merge into {other}…]"
- A hidden person's name: "A hidden person named {other} already exists. [Merge into {other}…]"

### Merge people

One person dropped on another in the People tab, "Merge…" in a merge suggestion, or "Merge into {other}…" in Rename person.
**Buttons:** Cancel · Merge.

> [face] {source name} ({n} faces) → [face] {destination name} ({n} faces)

The faces are read aloud as "Merge {name}" and "Into {name}".

When both are named and the modal was opened by a drop, a choice follows, the destination's name checked, then an info
notice:

> KEEP THE NAME · ( ) {source name} · (•) {destination name}
>
> Choose the name to keep.

When only the source is named, a warning notice follows the people:

> The merged person will be named {source name}.

**Snackbar:** "People merged"

**Where one of the two people is gone**, as the dialog opens or on Merge: "One of these people is no longer available to
merge", a warning snackbar. The People tab reloads and the dialog closes.

**Errors, in the snackbar:** "The merge failed"

### Change cover image

From the person's cover in the title over their results, for an account that holds Organize. **Buttons:** none.

> Best faces for **{name}**

Under it, up to 24 of the person's faces, none on an asset in the Trash, each read aloud as "Face option for {name}".

**Refused, in the snackbar:** This face belongs to someone else. · The face is on an asset in the Trash *(put there while
the dialog was open)*

### Discard person

From Discard under the name in the title over a person's results, for an account that holds Organize, while the person is
on fewer than 3 assets. **Buttons:** Cancel · Discard.

> Discard **{name}**? This will remove them from People and exclude them from future face matching.

After it, the title reads "Discarded" in place of its buttons.

### Unsaved changes (Asset detail)

Asset detail is left, or one of its panels closed, with an Edit not saved or something typed in the Detail panel's Fields,
in a version's comment or in the Date Taken form and not saved. **Buttons:** Keep editing · Discard · Save.

- Changes held, not yet saved: "Save your changes to this photo?"
- Something typed, naming every such field, the form as “Date Taken”: "You have unsaved changes in “{field}”,
  “{field}”. Save or discard them?"

## 3. Accounts, Libraries, Watch folders and View settings

### Add User

From Add User on the Users page. **Buttons:** Cancel · Add User.

**Fields:**

- Name, Username, Email
- Password, with two buttons beside it: Generate · Show (it reads Hide while the password is shown)
- Confirm password
- **Account type**, one card for each type the creator may give, each with its name and description:
  - Admin: Full access to all Libraries, accounts and Settings
  - User: Access based on the Permissions assigned in each Library
  - Guest: Read-only access to shared Libraries

Shown to an Admin only, while User or Guest is chosen:

- A switch: Create Libraries (User only)
- A switch: Access to every new Library, followed by a chip for each Permission (User only): Import · Curate own · Curate
  all · Organize · Edit metadata · Manage metadata · Create Users · Create Guests · Trash · Purge · Edit images

While Admin is chosen, in place of the Libraries:

> Admins automatically have all Permissions in every Library.

While User or Guest is chosen, the Libraries table. Its header reads: Library · All · then a column for each Permission the
creator may pass on (the labels above), each with the tooltip "Toggle {permission} for all selected Libraries". Each row
has a checkbox with the Library's name, an **All** button (screen-reader name "Every Permission in {library}") and a
checkbox for each Permission (screen-reader name "{permission} in {library}"). For a Guest only the Library column shows.
Where the creator may give no Library at all, in place of the table:

> You cannot grant access to any Libraries.

**Errors** (under the field they concern):

- Name: Use at least 2 characters · Use no more than 80 characters · Remove tabs, line breaks, or other control characters. · Enter a shorter value.
- Username: This field is required · Use 3 to 32 letters, digits, dots, underscores or hyphens · Another account has this username
- Email: This field is required · Use no more than 80 characters · Use at least 3 characters · Enter a valid email address · Another account has this email address
- Password: Use 8 to 50 characters
- Confirm password: Passwords do not match
- Account type: Choose an account type
- Libraries: Choose at least one Library

**Snackbar:** "{name} added"

### Edit account

From an account's Edit on the Users page. **Title:** Edit {name}. **Buttons:** Cancel · Save.

The same as Add User, without the two password fields, with the account's current values filled in.

**Errors:** those of Add User but the password's, and:

- Account type, where an Admin edits their own account: You cannot deactivate, delete or demote your own account
- Under the whole form, where the account changed after the form was opened: Account updated. Reopen the form.

**Snackbar:** "{name} saved"

### Set password

An Admin, from an account's Set password on the Users page. **Title:** Set password for {name}. **Buttons:** Cancel · Set
password.

- Field: New password (screen-reader label only), with Generate · Show (Hide while shown) beside it
- Error: Use 8 to 50 characters
- Snackbar: "Password set for {name}"

### Delete account

An Admin, from an account's Delete on the Users page. **Title:** Delete {name}. **Buttons:** Cancel · Delete.

> Permanently delete the account for {name} (@{username})? {what happens to their assets}

- No assets: "This account owns no assets."
- 1 asset: "You will become the owner of their asset."
- Several: "You will become the owner of their {n} assets across all Libraries."

**Snackbar:** "{name} deleted"

### Your account

From the account button in the nav. **Buttons:** Change password… · Log out. At the top: {name}, then @{username} under it.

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

How each value reads:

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

From Change password… in Your account. **Buttons:** Cancel · Change password.

**Fields:** Current password, New password, Confirm new password

**Errors:**

- Current password: The current password is incorrect
- New password: Use 8 to 50 characters
- Confirm new password: Passwords do not match

**Snackbar:** "Your password has been changed."

### Change shortcut

From a shortcut's keys on User Preferences, or from a changed shortcut's Reset when another shortcut has its default, or
the default's second keys, by then: it opens on the default as pressed. **Buttons:** Cancel · Save (Swap, as a warning,
where the keys are taken).

> {what it does}

**Field:** Press the new keys (a placeholder; the field shows the keys pressed)

**Under the field:**

- Before a press: "Ctrl/Cmd, Alt, and Shift are optional."
- Its keys now: "Shortcut unchanged."
- Keys another shortcut uses that can be swapped, as a warning: "“{shortcut label}” already uses {keys} in {screen}.
  Swap assigns {current keys} to the other shortcut." For a default whose second keys alone are taken, {keys} are those:
  = for the Loupe's +, Ctrl/Cmd+Y for Redo.
- Keys a fixed shortcut uses, as the field's error: "“{shortcut label}” already uses {keys} in {screen}. Fixed shortcut.
  Try different keys."
- Keys whose swap would cause another conflict, as the field's error: "“{shortcut label}” already uses {keys} in
  {screen}. Try different keys."
- Keys that cannot be a shortcut, as the field's error, after Save: "Try a different key or combination."

**Link, for a changed shortcut:** Reset to {default keys}

**Snackbars:** "Shortcut changed to {keys}." · "Shortcuts swapped." · "Shortcut reset to {keys}."

### Reset all shortcuts

From Reset all on User Preferences. **Title:** Reset all shortcuts? **Buttons:** Cancel · Reset (a warning).

> Every shortcut will go back to its default.

**Snackbar:** "All shortcuts reset."

### New library

From "New library…" in the nav's Library menu. **Buttons:** Cancel · Create.

**Fields:**

- Library name, with the same words as its placeholder
- Storage, only on a server with an Object store: a drop-down that opens on "Choose…", then "This server" and each Object store by its name. Under it: "You can’t change this later."
- Features: a checkbox for each of Triage, Folders, Albums, Locations and People. Under Triage: "Holds new photos until you
  sort them out. Keep the best and trash the rest." Under them all: "An Admin can change these later under Settings →
  Library Features."

**Errors:**

- Library name: Enter a name for the library · Remove tabs, line breaks, or other control characters. · Use at least 2
  characters · Use at most 80 characters · Enter a shorter value. · A library named “{name}” already exists
- Storage: **Storage errors**

**Snackbar, where the dialog was closed before the Library was created:** "Library created", with Open.

### Rename library

An Admin, from a Library's Rename on System Libraries. **Buttons:** Cancel · Rename. Its one field and that field's errors
are the Library name of **New library**.

**Snackbar, where the dialog was closed before the Library was renamed:** "Library renamed", with Open.

### Delete library

An Admin, from a Library's Delete on System Libraries. **Buttons:** Cancel · Delete.

> Permanently delete **{name}**, including its **{assets}** ({size}), albums and settings?
>
> You can’t undo this. All photos and videos that Altitude stores for this Library will be deleted.
>
> Files in this Library’s External folders and Watch folders will not be deleted. Existing Backups will also be kept.

**Field:** Type the Library’s name to confirm. **Error:** Type the Library’s name exactly as shown

**Snackbar:** "You can’t delete the only Library", also the tooltip of the only Library's Delete, which is disabled. Where the
dialog was closed before the Library was deleted: "Library deleted", with Open.

### Add Watch folder

An Admin, from Add Watch folder on the Import page. **Buttons:** Cancel · Save.

**Source:** Name; Path on the server, with help text under it:

> Altitude will scan this folder and its subfolders at startup and every {interval} thereafter.

**Destination:** a switch, Keep folder structure. Under it:

- Off: "Imported assets will appear in Triage.", or "Imported assets will appear in the root folder." in a Library with
  Triage off.
- On, in place of that: a folder field **Destination folder**, placeholder "Choose a folder", and "Altitude will preserve
  the original subfolder structure in the destination folder."
- With Folders off there is no switch: "Imported assets will appear in Triage." It ends in "Browse." with Triage off too,
  and for a Watch folder that has a destination from before.

**After import:** a switch, Delete imported files.

> You will own all assets imported from this folder.

With "Delete imported files" on, a red notice shows under the switch, and the main button reads "Save and delete imported
files". Where the files are counted, the notice starts with one of **This folder is currently empty.** · **This folder
contains 1 file.** · **This folder contains {n} files.**, then:

> Altitude will delete files from the server after importing them. It will also delete duplicates of files already in the
> Library.
>
> Altitude will keep unsupported files, files that fail to import, and files that may belong to an External folder.

A path that cannot be a Watch folder's shows this instead:

> **Altitude will delete files from this folder after importing them.**
>
> It will also delete duplicates of files already in the Library.
>
> Altitude will keep unsupported files, files that fail to import, and files that may belong to an External folder.

Where the files cannot be counted, in the snackbar: "Could not count the files in this folder: {error}"

**Errors:**

- Name: This field is required · Remove tabs, line breaks, or other control characters. · Use no more than 80 characters · Enter a shorter value.
- Path on the server: **Path errors**, and The server cannot write to this directory, so it cannot delete imported files
- Destination:
  - With "Keep folder structure" on and no folder chosen: Choose a destination folder
  - A folder that is in the Trash: The destination folder is in the Trash
  - A folder of an External folder: External folders are read-only and cannot be used as import destinations.

**Snackbar:** "Watch folder {name} added"

### Edit Watch folder

An Admin, from a Watch folder's Edit on the Import page. **Title:** Edit {name}. The same as Add Watch folder in every
permutation and its errors, with the Watch folder's values filled in. **Buttons:** Cancel · Save, or Cancel · Save and
delete imported files while "Delete imported files" is on. **Snackbar:** "Watch folder {name} saved"

### Remove Watch folder

An Admin, from a Watch folder's Remove on the Import page. **Title:** Remove {name}. **Buttons:** Cancel · Remove.

> Stop scanning {path}?

**Snackbar:** "Watch folder {name} removed"

### Add field

A holder of Manage metadata, from Add field on the Custom fields page. **Buttons:** Cancel · Add field.

- **Name**
- **Type**, one of six cards:
  - Keyword: "A word or a short phrase"
  - Text: "Notes, with line breaks"
  - Date: "A day, with no time"
  - Number: "Whole or with a fraction"
  - Boolean: "Yes or no"
  - URL: "A web address"
- **Color**, not for Text
- A switch, not for Text, Date and Boolean: An asset can have several values
- A switch, not for Text, Date and Boolean: Choose values from a list of Presets

With Presets on and none in the list:

> Assets can’t have a value in this field until you add a Preset.

Beside a Preset: "new" · "unused" · "1 asset" · "{n} assets" · "in use", for a value that assets have and that the save makes a
Preset. After a move with the arrow keys, a screen reader hears the Preset and its place: "{Preset}, 2 of 5".

**Errors:**

- Name: This field is required · Use no more than 80 characters · Remove tabs, line breaks, or other control characters. · Enter a shorter value. · A Custom field with this name already exists
- A Preset, under its row:
  - This field is required · This Preset is already in the list
  - Keyword: Use no more than 250 characters · Remove tabs, line breaks, or other control characters. · Enter a shorter value.
  - Number: Enter a number in decimal notation, such as 0.001 · Use no more than 15 digits
  - URL: Use an HTTP or HTTPS URL. · Use no more than 2048 characters · Remove tabs, line breaks, or other control characters.

**Snackbar:** "Custom field {name} added"

### Edit field

A holder of Manage metadata, from a field's row or its Edit on the Custom fields page. **Title:** Edit {name}.
**Buttons:** Cancel · Save. The same as Add field, with the field's values filled in, except that the type is shown as text:

> A field’s type can’t be changed.

**Presets turned on**, where assets have values in the field:

> Values already in use will become Presets. Different spellings of the same value will be merged.

With more than 1,000 of them, in place of their rows: "{n} values are in use, too many to list here." If they cannot be
read, in the snackbar: "Could not load the values in use: {error}"

**Presets turned off:**

> Assets will keep their values. Unused Presets will be deleted, and the order of the Presets will be lost.

**A save that would lose something** shows a red notice at the end of the form, and the buttons Cancel · Delete and save. It
has a line for each deleted Preset that assets have, or one for the unused Presets as Presets are turned off, then the last
line once:

> **{Preset}** will be removed from **{n} assets**. *(or)* **{n} unused Presets** will be deleted.
>
> This can’t be undone. Nothing has been saved.

For one: "1 asset" or "1 unused Preset". If the dialog was closed before the answer came, the snackbar says "Nothing has
been saved."

**Errors:** those of Add field, and

- Under the first switch: "This Custom field can’t be limited to one value because {n} assets have more than one.", or "1 asset has"
- At the end of the form:
  - "This Custom field has changed. Nothing was saved. Reopen the form." *(the field or its Presets were changed since the form was opened)*
  - "The affected assets have changed. Nothing was done. Assets affected now: {n}." *(while the save was under way)*

**Snackbar:** "Custom field {name} saved"

### Delete field

A holder of Manage metadata, from a field's Delete on the Custom fields page. **Title:** Delete field? **Buttons:** Cancel
· Delete.

> Permanently delete **{name}** and its **{n} Presets**? **{n} assets** will lose their values in this field.

- With no Presets, " and its **{n} Presets**" is left out. For one: "1 Preset".
- For one asset: "**1 asset** will lose its values in this field." For none: "No assets have a value in this field."

If the number of assets has changed by the time Delete is pressed, the dialog stays open with the new number, and a notice
above it: "The number of assets has changed. Nothing was deleted."

**Snackbar:** "Custom field {name} deleted"

### View settings

The ⚙ View button over the results opens a panel with no title and no buttons.

- Switches in the left column: Triage To-dos (in Triage only) · File Name · Folder Path · Location · Date/Time Taken ·
  Date/Time Imported · Media Dimensions · Duration · File Size
- In the right column, for anybody but a Guest, where the view offers it: Show triaged items

## 4. External folders

### Add External folder and Edit External folder

An Admin opens Add from the explorer's Add External folder button, and Edit from an External folder's ⋯ menu or the Edit…
button in its dialog. **Title:** Add External folder · Edit External folder. **Fields:** Path on the server, Name.
**Buttons:** Cancel · Save.

An info notice opens the form:

- Add: "Indexes files in place at startup and every {interval}."
- Edit: "If you moved the directory, enter its new path. Asset metadata will be preserved."

**Errors:** under Path on the server, **Path errors**; under Name, **Folder name errors**.

**Snackbar after Save:** "External folder {name} added" (Add) · "External folder {name} saved" (Edit)

### External folder

An Admin opens it from an External folder's ⋯ menu.

Under the title is the External folder's name, with a status chip: **Available**, **Scanning now**, **Paused**, **Unavailable** or **On hold**.

**Buttons:** Scan now · Pause · Retry reading · History · Edit… *(Retry reading only where files failed or are
unsupported)*

**Snackbars of the band:** "Scanning {name}" · "{name} paused" · "{name} resumed" · "Retrying 1 file in {name}" · "Retrying
{n} files in {name}". While paused: "Altitude will retry 1 file in {name} when scanning resumes." · "Altitude will retry
{n} files in {name} when scanning resumes." All show as information except "{name} paused" and "{name} resumed", which are
successes. On Scan now while the Library’s files cannot be reached, the **Files out of reach** sentence, an error.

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

> Owner deactivated. Resume to take ownership of the folder and its assets.

The other reason starts with "The owner is no longer an Admin." Paused by an Admin, with no reason stored: "Scanning is
paused."

On a server with Import off (`import.enabled`), in place of all of these, where a Removal hold says nothing under its
lists:

> Import is turned off on this server, so this folder isn’t scanned.

Its buttons are those of its own state, with Scan now disabled. The form that adds one says "Import is turned off on this
server, so this folder won’t be scanned." in place of its first notice.

Then the details. Scanned shows {time} alone, with no "then every …".

**Buttons:** Scan now (disabled) · Resume · Retry reading · History · Edit…

#### Unavailable

> **The path does not exist.**

The bold reason is one of these:
- The path does not exist.
- The path is not a directory.
- The path is not readable.
- This path overlaps a directory used by Altitude.
- This path contains a directory used by Altitude ({path}).
- The path overlaps a Watch folder.
- The path overlaps another External folder.
- This directory used to contain files but is now empty. Check that the drive is mounted.

Then the details.

#### The path was edited, and no Removal hold is on

Shown after any status sentence:

> Confirm removals or replacements until a scan verifies the new path.

#### On a Removal hold, files gone and files with another picture

A warning notice, after any status sentence and before the details, here at its fullest:

> **Original files are missing for {n} assets.** **{c} files now show different images.**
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
- "**1 file now shows a different image.**"

`{why}` is one paragraph for each reason. `{so}` is "remove", "replace" or "remove or replace", by what is on hold. `{counted}` is ", including {r} files removed in the previous 24 hours" ("{r} assets" in the third), or nothing:
- Altitude requires confirmation before it can {so} {limit} or more files at once{counted}.
- More than half of the files are affected{counted}. Altitude requires your confirmation before proceeding.
- Over half of the originals are affected{counted}. Review the changes to continue.
- The new path is missing some indexed files. Check that the path is correct.
- The files in {directory} were on a different drive that may be disconnected.
- Another drive is now mounted at {directory}.
- This file may have been renamed or moved to a folder that Altitude cannot read. / These files may have been renamed or moved to folders that Altitude cannot read.
- 1 unverified file could bring the total to the confirmation limit. / {x} unverified files could bring the total to the confirmation limit.
- Below the confirmation limit. Review the file to end the hold. / Below the confirmation limit. Review the files to end the hold.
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
>   Matching file at {other path}. Couldn’t link it to this asset.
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

An Admin opens it from an External folder's ⋯ menu. **Title:** Delete {name}. **Buttons:** Cancel · Delete.

The first paragraph:

- Several assets: "Delete **{name}**? You can restore this folder and its assets from the External folder history until
  **{date}**. After that, the assets will be permanently deleted."
- 1 asset: "Delete **{name}**? You can restore this folder and its asset from the External folder history until **{date}**.
  After that, the asset will be permanently deleted."
- No assets: "Delete **{name}**? You can restore it from the External folder history until **{date}**."

Then, the last sentence left out where there are no assets:

> With the drive disconnected, Watch folders keep imported files while this folder can be restored. **Purge now** in
> External folder history ends that protection.
>
> **The original files at {path} will remain untouched.** Adding the directory again instead of restoring it will create
> new assets.

**Snackbar:** "{name} deleted" · "{name} deleted, with its 1 asset" · "{name} deleted, with its {n} assets"

### Remove the assets on a Removal hold

Remove … or Forget … in the External folder dialog. **Title:** Remove {n} assets · Remove 1 asset · Forget {n} files ·
Forget 1 file. **Buttons:** Cancel · Remove assets, or Cancel · Forget files where only files that are no asset's are gone.

- Several assets, and more files that are no asset's: "Remove **{n} assets** from the Library?" then "These assets can be
  restored if their original files become available by **{date}**."
- 1 asset: "Remove **1 asset** from the Library?" then "This asset can be restored if its original file becomes available by
  **{date}**."
- Only files that are no asset's: "Stop tracking **{n} missing files**?" · "Stop tracking **1 missing file**?"

**Snackbar:** "1 asset removed from {name}" · "{n} assets removed from {name}" · "Stopped tracking missing files in
{name}". Where files stay on hold, the External folder dialog opens instead (see **After a removal that left files on
hold**).

**Refused, in the snackbar:** "The External folder is paused" · "The External folder is being scanned: try again when the
scan is over" · "The External folder is unavailable, so nothing was done: {reason}"

### Accept the changed files on a Removal hold

Accept … changed files… in the External folder dialog. **Title:** Accept {n} changed files · Accept 1 changed file.
**Buttons:** Cancel · Accept changed files.

With several assets, named people, copies and gone files:

> Replace the originals for **{n} assets**? The old images will be lost. Albums and Locations will carry over.
>
> Face detection will run again. These assets tag {x} named people, and manual face corrections will be lost.
>
> Skipping {c} files that match existing assets.
>
> Missing files will remain on hold.

1 asset:

> Replace the original for **1 asset**? The old image will be lost. Albums and Locations will carry over.
>
> Face detection will run again. This asset tags 1 named person, and manual face corrections will be lost.

With multiple named people, use "{x} named people". With no named people, the second paragraph reads "Face detection will run again. Manual face corrections will be lost."
With People off, it reads "Manual face corrections will be lost once People is turned on again."
- Every changed file is a copy: "Skipping 1 file that matches an existing asset." · "Skipping {c} files that match existing
  assets."

**Snackbar:** "Accepted 1 changed file in {name}" · "Accepted {n} changed files in {name}".

### Purge now

"Purge now…" on an entry of the External folder history, for all of the entry's assets that can still come back or for one
file's. It opens in place of the History dialog. **Buttons:** Cancel · Purge now.

- Several assets, windows still running: "Permanently delete **{n} assets** now?" then "Cancel to leave their Recovery
  windows open. The last ends on **{date}**."
- 1 asset, window still running: "Permanently delete **1 asset** now? Cancel to keep the chance to recover it by
  **{date}**."
- Windows ended, in place of the sentences after the question: "Its Recovery window ended on **{date}**." for 1 asset, "Last
  Recovery window ended **{date}**." for several.

With several assets, `{date}` is the last of their windows to end. Where no window end is known, nothing follows the
question.

**Snackbar:** "Permanently deleted 1 asset from {name}" · "Permanently deleted {n} assets from {name}".

**Refused, in the snackbar as it opens:**
- These assets have already been recovered or permanently deleted.
- This External folder has already been permanently deleted.

**Refused after Purge, over the entry in the History dialog that comes back:**
- These assets have already been recovered or permanently deleted.
- The assets have changed since they were counted. Nothing was purged.
- This External folder has already been permanently deleted.

### Purge now of a deleted External folder

"Purge now…" on the entry of the deletion in the External folder history, under "All", while the folder can still be
restored. **Title:** Purge now. **Buttons:** Cancel · Purge {name} now.

- Permanently delete **“{name}”** (removed **{date}**) and its **{n} Recoverable assets**?
- Permanently delete **“{name}”** (removed **{date}**) and its **1 Recoverable asset**?
- Permanently delete **“{name}”** (removed **{date}**)? It has no Recoverable assets.

**Snackbar:** "Permanently deleted “{name}”" · "Permanently deleted “{name}” and 1 asset" · "Permanently deleted “{name}” and {n} assets"

**Refused, over the History dialog that comes back, or in the snackbar as it opens:**
- The External folder was restored after this deletion, so nothing was purged
- This External folder has already been permanently deleted.

### Restore External folder

"Restore…" on the entry of the deletion in the External folder history, under "All". It opens in place of the History
dialog. **Title:** Restore {name}. **Buttons:** Cancel · Restore.

- Several assets: "Restore **{name}**, deleted on **{date}**, with its **{n} assets** and their albums, Locations and
  Faces?"
- 1 asset: "Restore **{name}**, deleted on **{date}**, with its **1 asset** and its albums, Locations and Faces?"
- No assets: "Restore **{name}**, deleted on **{date}**?"
- Paused by an Admin, added: "Scanning will stay paused. Select Resume to scan again."

**Refused, under Restore**, in red at the end of the body. Each sentence ends with a period:

- Another External folder or Watch folder holds the path: "{path error}. Change or remove the conflicting path, then retry Restore." `{path error}` is one of the **Path errors** that say what the path overlaps.
- Another holds the name: "{name error}. Rename or delete the other one first, then restore this one." `{name error}` is, for example, "An External folder with this name already exists here" or "A folder with this name already exists here".
- Both: "{path error}. {name error}. Resolve both conflicts, then retry Restore."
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
> {x} assets will return if their matching copies are removed before their Recovery windows end.
>
> - {path}
>   This asset remains recoverable because another asset has identical content.
> - …
> - View {x} more in the restoration history entry.

With **no assets**, the first sentence is "**{name}** has been restored."; with **1 asset**, adjust the count. While paused, the second sentence is "Scanning remains paused. Resume scanning to check for changes." For one duplicate: "1 asset will return if its matching copy is removed before its Recovery window ends." Omit the second paragraph and list when there are no duplicates.

**Snackbar:** "{name} restored, with no assets" · "… with 1 asset" · "… with {n} assets". When assets stay Recoverable, it adds ": 1 additional asset remains recoverable" or ": {x} additional assets remain recoverable".

### External folder history

An Admin opens it from an External folder's ⋯ menu or with History in its dialog, on that External folder's side. "External
folder history" in the root folder's ⋯ menu opens it for the whole Library, with no toggle. "Show in External folder history"
on an entry of Library History or User History opens it at that entry, on the side "All", or with no toggle once the External
folder is purged. **Buttons:** Show more (under the list, when more entries follow).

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
  - Files may have been renamed or moved to unreadable folders.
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
- This file matches {n} Recoverable assets. Altitude couldn’t choose one.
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

**While the Library’s files cannot be reached**, a warning notice under the nav: "This Library’s files can’t be reached
right now. Nothing has been lost." To an Admin it adds a line, "Reason: {cause}.", then "This may pass by itself." or
"This won’t pass by itself: check the Object store and the config file." `{cause}` is one of those of the **Storage
errors**, or "the config file has no Object store with the name that this Library was created with" · "the bucket is not
the one with this Library’s files" · "another server uses this Library’s files". The last is followed instead by "This
is expected after a Server restore." and the button "Use files on this server…".

**The Use files on this server dialog:**

> Use the files of **{Library}** on this server?
>
> First stop the other server for good. If both use the files, each can permanently delete photos that the other still shows.
> The other server will lose access to these files.

- Main action: **Use files**. It opens the Library. If the dialog was closed meanwhile, the snackbar says "This server now uses
  the Library’s files", with an "Open".
- Where the Object store fails: "The files can’t be used yet: {cause}."

**A Preview still to be made after a Server restore**, to screen readers: "The Preview is not ready yet". The
cell shows an hourglass over the image's grey tile.

**Empty results**, over the grid:
- Browse: "No assets here"
- Browse of a Library with no assets, not even in Triage or the Trash: a picture that reads "What’s up, poop face!", with
  the headline "Nobody reads anymore", in capitals, and two paragraphs for an account that can import, then the
  **First-use guide**:
  - We have the attention span of a concussed goldfish - I know - but you are going to save yourself a lot
    of time and agita by at least skimming the guide below. Altitude has many ways of taking away the clicking and the
    toil of maintaining a large media library, but you need to at least be aware of them. The first thing to do is to
    add some media on the Import screen. *("add some media" is a link)*
  - Click the question mark in the top bar to open Help and find step-by-step guides. Almost everything can be
    accessed via shortcuts, and they are fully customizable to vibe with your flow. *("question mark" is a link to Help
    in a new tab, "shortcuts" to Preferences)*
- Triage: "No triaged assets here"
- The Trash: "Trash is empty", or "No matching assets in the Trash." where the results are narrowed

Under it, where the same search finds something with the triaged items in, a link: "Show triaged items" in Browse, "Show
all results (in new tab)" in Triage.

**First-use guide**, under the picture of an empty Library. A section or step shows only where the account's Permissions and
the Library's Features allow what it tells. Except for a Guest, each ends with a link to its Help page, "Read more", whose
accessible name ends with " about {section} (opens in a new tab)":
- **Triage**: "New files wait here until you have checked them. Nothing gets lost in the big pile."
  - Each item shows what it still lacks: a folder, a location, a name for a face or a date. *(without those of a Feature
    that is off)*
  - Quickly find media that needs more tagging and bagging.
  - Find long-neglected duplicates - did you even check the prices on hard drives these days?
  - Select the best shots out of a burst with Curation (see below).
  - When they are ready, move them out of Triage.
- **Curation**: "Took ten shots of the same moment? Compare them side by side and keep the best."
  - In Triage, press **Curate all sequences**. Altitude has already grouped the lookalikes.
  - Press {Keep Left} to keep the left photo or {Keep Right} to keep the right one. *(the account's own keys)*
  - Press {Resolve}. The rest go to the Trash, where you can still get them back.
  - You can keep multiple good shots from a set, or you can stack 'em into one (see below).
  - Curate any selection, in case the Magic of sequence auto-detection is taking a lunch break.
- **Dragon Drop**: "Drag'n'drop items onto a folder, an album or a location to organize or to tag." *(without those of a
  Feature that is off)*
  - Drag any one item in a selection, and they all come along.
  - Drag a person into another person to merge, if they are the same person - unless you are being weird.
  - You can even drag a selection into the trash nav link to make quick work of it. Drakaris.
  - Not supported in Netscape 4 or Internet Explorer 6.
- **Selecting**: "Pick the items first, then choose what to do with all of them at once."
  - Click an empty spot and drag a box over the items you want.
  - Shift+click an item to add it, or to take it out again.
  - No empty spot nearby? Hold Shift and start the box on an item.
  - "Select -> All" will grab all of the items in a search, even if you can't see them all. Careful, Marie Kondo.
- **Stacks**: "Keep items that belong together as one. The results show one of them and tuck the rest behind it."
  - Select two or more items, then pick **Stack together** in the Actions menu.
  - What you do to a stack in the results happens to every item in it.
  - Open the stack to see them all in the Detail panel. **Make primary** puts another item on top.
- **Fields**: "Add your own metadata - notes, keywords, true/false fields. Altitude does not assume what you need."
  - Add a field and its ready-made values on the Custom fields page.
  - Drag items onto a value in the Fields tab to give it to them.
  - Click a value to search - drill down until you find what you are looking for.

**Describe search with no results**, under the results title:
- Where another filter has a chip: "No matches with these filters."
- In Triage: "Nothing in Triage looks like that."
- Otherwise: "Nothing in this Library looks like that."

**Triage, results narrowed**, in the results title, or under the toolbar where there is none: "Triage results only", then the
button "Show all matches", titled "Show all matches in a new tab".

**Triage summary**, a notice over the whole of Triage:
- With no items: "There are no items in triage."
- Otherwise "There is 1 item in triage." or "There are {n} items in triage.", then one sentence per to-do:
  - No folder: "All assets have folders." · "1 has no folder." · "{n} have no folder."
  - No Location: "All have a Location." · "1 has no Location." · "{n} have no Locations."
  - Unknown people: "No unnamed people in Triage." · "1 asset with unnamed people." · "{n} assets with unnamed people."
  - No Date Taken: "All have a Date Taken." · "1 has no Date Taken." · "{n} have no Date Taken."

  Each count is a link, read aloud as "Show the {1 item / n items} in triage with no folder" (with no Location, with
  unknown people, with no Date Taken).
- With Duplicate sets, last, also with no items: "There is 1 set of possible duplicates." · "There are {n} sets of possible duplicates."

**Duplicate sets, over the whole of Browse**, a notice: "There may be {1 set / n sets} of duplicates in your Library." Here and
in the Triage summary the number is a link, read aloud as "Show {1 set / n sets} of possible duplicates".

**A person's results**, under the name in the title, for every account: "Hidden" where the person is hidden,
"Discarded" where they are a bad match.

**Merge suggestions**, under that title, for an account that holds Organize:
- The question (`{person}` is the viewed person, `{other}` the suggested one):
  - "Is this {other}?" where only the suggested person has a name
  - Otherwise: "Is this also {person}?"
- Under each side's faces: "{name} · 1 photo" or "{name} · {n} photos"
- With several suggestions: "{x} of {n}"
- **Buttons:** Merge… · Not the same person
- Read aloud: "Merge suggestions" for the panel, "Previous suggestion" and "Next suggestion" for its arrows
- After "Not the same person", in the snackbar: "{other} won’t be suggested here again", with Undo. Screen readers are
  told ". Undo is available" after it.
- "One of these people is no longer available", a warning, where either was merged away or deleted before "Not the same
  person". The panel is read again.

**Select buttons**, after "Select:":

| Button | Tooltip |
|---|---|
| All, but in a Describe search | Select all results ({keys}) |
| Strong matches only, or "Strong" in a narrow pane. Only in a Describe search | Select strong matches only |
| Visible | Select visible results |

**Snackbars:**
- "This folder is no longer in the Library" · "This album is no longer in the Library" · "This Location is no longer in the
  Library", a warning, where the one searched was deleted for good. The search runs again without it.
- "The search took too long", where a read of the results or the map passes the time limit.
- "Could not select the results: {error}", where the matches of a Describe search cannot be listed for Strong matches
  only. The Selection stays as it was. Among the `{error}`s: "The search took too long".
- "Cannot select all on a Describe search", a warning, on the Select all shortcut there.
- "Triage to-dos took too long to load.", where Triage's TODO rows pass it.
- "Locations took too long to load.", where the cells' Location rows pass it.
- "The results changed, so the dialog closed", a warning, where what an open dialog was for changed under it.

**Selection count**: "Selected: {n}", and with Stacks picked "Selected: {n} +{x} stacked", in short "{n} +{x}". After Select all: "All {total} selected" or "All {total} selected except {x}", `{total}` being
"{n}+" where the count is capped.

### List of snackbar messages

The snackbar's More button opens a list titled "Messages". Where {n} other messages wait, the button reads "+{n}", and for
screen readers "Show all {total} messages", `{total}` being {n} + 1. Where only the text is cut, it reads "More", and for
screen readers "Show the whole message".

**Undo tooltip**, on the button of the message on show alone: "Undo ({keys})"

### Background tasks

| Where | Text |
|---|---|
| Task, by phase | "Importing {name}", "Scanning {name}", "Checking {name}", "Refreshing {name}", "Purging assets", "Finding faces in assets", "Finding duplicates in assets", "Restoring Previews for {library}" or "Backing up the server" |
| Upload with no name | "Importing files" |
| Progress in the footer | "{n}%" with a total, "{n} found" for a scan, "Copying the database" for a backup or "{n} processed" for another task without a total |
| Progress in the panel | "{n} of {total}" with a total. The footer's wording applies without a total. |
| Stalled task in the footer | "No recent updates" |
| Stalled task in the panel | "No recent updates · {n} of {total}", "No recent updates · {n} found", "No recent updates · Copying the database" or "No recent updates · {n} processed" |
| Failed task in the panel | "Failed · {n} of {total}", "Failed · {n} found", "Failed" for a backup without a total or "Failed · {n} processed" |
| Other tasks in the footer | "+{n} more" |
| Failed tasks in the footer, beside a task under way | An error icon and "{n}", with the tooltip "1 task failed" or "{n} tasks failed" |
| Outcome in the footer | "All done", "Scanned {name}", "1 task failed" or "{n} tasks failed" |
| Footer with the panel open and nothing to show | "Background tasks" |
| Panel | "Background tasks" as the title and "No background tasks" when empty |

### Advanced search panel

**In a People or Locations field:** "No matches" where nothing matches what was typed, "No options available." where there is
nothing to pick, and, once the field holds 10 chips, "At most 10 people in one search" or "At most 10 Locations in one
search". Screen readers are told "1 option" or "{n} options" as the list changes, and "{label} added" or "{label} removed"
for a chip.

**The Fields row**, shown only while the search has Field values: "{field}: {value}" on each chip. Screen readers are told
"{field}: {value} removed".

**Snackbars:** "Could not load the search panel" · "Could not load the calendar" · "Could not load the options"

### Explorer: folders, albums and Locations

**A tab, for an account without Organize**, a warning notice at its top: "Creating {folders / albums / Locations} requires Organize."

**A folder dropped on another folder:**
- "Folder "{name}" moved from "{former parent}" into "{parent}"", with Undo. The root folder, at either end, is "the root
  folder", with no quotes.
- "Folder "{name}" is already in "{parent}"" · "Folder "{name}" is already in the root folder", a warning, where it was
  dropped on the folder it is in
- Refused, a warning: "Choose a destination outside this folder." · "Cannot move a folder into a folder in the Trash" ·
  "Cannot move a folder in the Trash"
- Error: "Error moving folder "{name}": {error}"

**Rename folder, on a folder deleted while the dialog was open**, a warning: "Cannot rename a folder in the Trash"

**Snackbars, when a read fails:** "Failed to load folder tree" · "Failed to refresh folder counts" · "Failed to load
albums" · "Failed to refresh album counts" · "Failed to load locations" · "Failed to refresh location counts". A count
refresh the app starts on its own fails without one.

**Screen readers** are told, on an External folder's row: ", External folder", then ", scanning now", ", paused", ",
unavailable" or ", on hold" where it is.

### People tab

**Empty pane:**
- "Turn on Show triaged items to see people who appear only in Triage.", for anybody but a Guest
- "No people match these filters."

### Map

**Count, in the map panel:** "{n} item here" or "{n} items here", `{n}` being "{n}+" where the count is capped.

**Snackbar:** "Could not load the map: {error}"

### Duplicates page

**The bar over the sets:** with none selected, the buttons "Take all {n} largest" and "Mark all {n} as not duplicates", or
"Take the largest" and "Mark as not duplicates" for one set. Else "1 set selected" · "{n} sets selected", before its buttons.

**Dialog "Take all largest":** "Keep the largest copy of **{1 set / n sets}** and move **{1 other copy / n other copies}** to
Trash?" **Buttons:** Cancel · Move to Trash.

**Dialog "Mark all as not duplicates":** "Mark **{1 set / n sets}** as not duplicates? No photos will be moved." **Buttons:**
Cancel · Mark as not duplicates.

Either one, where the last set has gone meanwhile: "There are no duplicates left."

**On a copy:** "Keep" on the one to keep. "Stays", with the tooltip "It does not match the copy to keep", on one that does
not go to Trash with the others. Where it is: "Triage", its folder's path, or "Top level". With Folders off, only "Triage"
shows. The picture's tooltip: "View larger".

**A copy shown large**, in the bar below it: "{size} · {width} x {height} px", the keys with "Previous", "Next" and "Close",
and the link "See detail".

**Snackbars:**
- With Undo: "Kept {1 photo / n photos} and moved {1 copy / n copies} to Trash" · "{1 set / n sets} marked as not duplicates"
- "Already marked as not duplicates", a warning, where that changed nothing
- "These duplicates have changed. Nothing was done.", a warning, where a set is no longer as the page showed it. The page
  reads the sets again after any refusal or failure.
- "Error keeping the copies: {error}" · "Error marking sets as not duplicates: {error}". A refusal shows the server's words
  alone: those of **Permission refusals**, without "Forbidden: ", and **Gone meanwhile** as an error, those of **A Feature
  that is off** as a warning.

**To a screen reader**, after Show more: "1 more set shown" · "{n} more sets shown"

**With nothing to show:** "Nothing here - you are golden", "We’ll call you again when we are good and ready". Where the sets
cannot be read again after a refusal or a failure, or with none left on the page: "Couldn’t load the duplicates.", with Try
again.

## 6. Asset detail

### Asset detail

**An External asset whose original is away**, a warning notice on the stage: "Original unavailable. Showing the Library’s
copy, which may be smaller."

**An asset's page opened by its URL** for an asset that is gone, or one in Triage or the Trash for a Guest: the whole page
reads "Asset not found".

**Snackbars:** "Could not load the asset" · "Could not load the image" · "Could not load the video" · "Could not load version
{n}", for an older one and for Show original · "Could not play the video"

**The number of the version on show**, after the file name, where there is more than one: "Version {n}", or "Version {n},
not the latest". While Show original is on: "Version 1, the original". A Guest does not see it.

**Show original**, a toolbar button with the tooltip "Show original, version 1 (hold \\)", is offered where the latest version
of a still image is not the original file, and never to a Guest.

**Download**, a toolbar button that is not shown in the Trash, asks nothing and is refused as **Export** is. It takes the
version on show, and the file of an older one has its number in its name: "{name}-v{n}.jpg".

**While an older version is on show**, the tooltip of the Edit toggle and of the Face highlights toggle, and a warning on
their keys: "Only the latest version can be edited" · "Face highlights are shown on the latest version only".

**The key legend**, each after its keys: "Next" · "Prev" · "Next in stack" and "Prev in stack" for an asset in a Stack ·
"Fullscreen" · "Detail" · "Edit" where the Edit panel is offered · "Faces" · "Play/Pause" when the video player is shown
· "Original (hold)" where Show original is offered.

### Detail panel

**People:** "No one in this image" or "No one in this video" where nobody was found.

**Stack**, for an asset in one: "{n} of {total}", the place of the asset, over a thumbnail of each member with its file name
as the tooltip, and "{file name} (primary)" on the primary. **Buttons:** Make primary · Remove from stack · Unstack All.

**Fields:** "Add" where the asset has no value. **The link beside the heading**, where the asset has a field with no value:
"Show" where no field has one, "Show all" where some do · "Hide" once they are shown.

**Unstack All** asks first. **Title:** Unstack all

> Unstack all assets in this stack? Each will be shown on its own in the results. This can’t be undone.

**Buttons:** Cancel · Unstack All

**Curation set**, for an asset in one: "In a curation set with {n} other items", where "curation set" opens Curation on it.

**Details:** "No date" where the asset has none. "All details" opens the other rows.

**Date Taken**, for an account with Edit metadata: "Change date taken", the tooltip of the pencil beside the date, or "Set
date taken" in place of "No date". Either opens a form in the line. **Fields:** Date · Time, with "Leave the time blank if you
don’t know it." **Buttons:** Cancel · Save. The browser says what is wrong with a missing or half-typed value. Saving the same
values closes the form and says nothing. After a failed save the form opens again with what was typed.

**Its snackbars:** "Date Taken set", with Undo · "No assets changed. The Date Taken is already set to this.", a warning, where
somebody else set the same date meanwhile · "Error setting the Date Taken: {error}", as which "The Date Taken of an asset in
the trash cannot be changed" comes too.

**Set location**, on an asset with no Location, asks first where the asset is in a Stack, unless every other asset of the
Stack is already in the Location picked. **Title:** Set location

> Set the Location to “{name}” for this asset only, or for all {n} in the stack?

Where others would leave their Location, a warning line follows:

> Setting the whole stack takes {assets} out of another Location.

**Buttons**, in a column: This asset only · Whole stack · Cancel

Its snackbars are those of **Set location** (part 1), but for the ones of a new Location and of None.

**The × on the Location** asks first where others of the Stack are in it too. **Title:** Remove from location

> Remove this asset only from “{name}”, or all {n} in the stack that are there?

**Buttons** as above. Its snackbars are those of **Remove from location** (part 1).

**Albums** asks nothing. Where no album has the name typed, the list's last option is "Create “{name}”". Its snackbars are
those of **Add to album** and **Remove from album** (part 1).

**Snackbars:** "Could not load the asset's details". Of the Stack's actions: "Made the primary of the stack" · "Removed from
the stack", with Undo · "Unstacked" · "Error changing the stack: {error}", as which "This asset is no longer in a stack."
comes too.

### Face corrections

Changes made from a face's row in the Detail panel's People section.

**The Change list:**
- "No one matches" where nobody matches what was typed.
- For a nameless person, each option says what a pick does: "· merge {name} ({n} assets)" or "· this face". "1 asset"
  where it is one.
- The new name option: "Rename to “{new name}” ({n} assets)" where the pick names the whole person, "Use “{new name}” for this
  face only" where it moves this face alone.
- A merge's first pick turns its option into a confirmation prompt, which screen readers are told too: "Select again to
  merge {name} into {other}."

**Remove face match**, which moves the face to a new unknown person. Shown for a named person only.
It asks first. **Title:** Remove face match

> This face match will be removed from **{name}**. If you know who this is, use the Change option to fix the match or
> create a new person record.

**Buttons:** Cancel · Remove face match anyway

**Snackbar, on success:**
- "Moved to {name}"
- "{old name} is now {new name}"
- "{name} merged into {other}"

Where the face was its person's last, "{name} had no other faces and was removed" follows as a second sentence.

**Refused, in the snackbar; nothing changes:**
- Face already assigned to this person.
- A person with this name already exists
- The **Name errors** of Rename person, for a typed name: Use at least 2 characters · Use no more than 80 characters ·
  Remove tabs, line breaks, or other control characters. · Enter a shorter value. · Names such as "Unknown 42" are reserved.
- The **Permission refusals**, without "Forbidden: "

**Stale, in the snackbar; the section reloads:**
- This face was reassigned or removed
- The person linked to this face is no longer available
- The person you chose is no longer available
- This person has a name now
- The faces of an asset in the trash cannot be changed
- Selected person unavailable. *(where the person picked was merged away or discarded since the list loaded)*
- The **Not found** words of Shared errors, such as "Face no longer available."
- Could not change the face *(where the account lost the Library meanwhile)*

**Errors, in the snackbar:** "Could not change the face" · "Could not load the people"

### Custom fields in the Detail panel

**Refused, under the field; nothing changes, and what was typed stays:**
- Keyword: Use no more than 250 characters · Remove tabs, line breaks, or other control characters. · Enter a shorter
  value.
- Text: Use no more than 10000 characters · Remove control characters.
- Date: Enter a date, such as 2024-06-01
- Number: Enter a number in decimal notation, such as 0.001 · Use no more than 15 digits
- URL: Use an HTTP or HTTPS URL. · Use no more than 2048 characters · Remove tabs, line breaks, or other control
  characters.
- A field with Presets, for a value that is none of them: Choose one of the options

**The options of a field with Presets:** "No matches" where none matches what was typed, "No options available." where all
are chosen or there are none.

**Status**, for screen readers alone: "Saved “{field}”"

**Snackbar:** "Could not save “{field}”: {error}", or "Could not save “{text}” in “{field}”: {error}" where another text has
been typed by then or the asset is no longer on show. A long text is cut to 60 characters and "…". A refusal above comes this
way too where the field cannot show it. Where the asset went to the Trash or the field was deleted since the panel
was read, the panel is read again, and the reason is one of these:
- The fields of an asset in the trash cannot be changed
- Custom field no longer available.
- Asset no longer available.

### Edit panel

**Why an asset cannot be edited**, in the panel, in the Edit toggle's tooltip, and as a warning on E:
- Only a still image can be edited
- An asset in the trash cannot be edited
- An External asset cannot be edited
- The original of this asset is unavailable
- Editing requires WebGL2.
- The browser could not decode this image
- This browser displays the photo at a different orientation. Editing is unavailable.

**The Before/After button's tooltip:** "Compare your changes with the latest version"

**Status:**
- In the Edit bar: "No edits pending" · "1 edit pending" · "{n} edits pending" · "Saving…". While another
  change of the asset runs: "Deleting version {n}…" · "Making version {n} the latest…" · "Uploading a new version…"
- In the panel, once nothing is pending: "Saved as version {n}" · "The photo has a newer version, which is on show now."

**Snackbars:**
- "{file} was changed elsewhere, so your changes to it were dropped", a warning, where a newer version exists. If a save got
  no answer before: "{file} has a newer version, which may be your last save. The changes in the Edit panel were dropped"
- Errors, after which the changes stay: "Could not save the Edit: {error}" · "Your changes to {file} are kept in its Edit
  panel, but could not be saved: {error}", once that asset has been left

### Versions

**In the Detail panel**, for an asset that is not External. A Guest does not see it. For each version, newest first:
"Version {n}", with "Latest" on the latest where there is more than one. Below it "{how} · {who}" and "{time} · {size}",
then its comment. All but the comment is a button that shows the version, "Show Version {n}" for screen readers. `{how}`
is "Imported" · "Edited" · "Uploaded" · "Version {n} made latest again". `{who}` is the account's name, or "Deleted
account". With one version there is no list and no heading. **Buttons**, outside the Trash: a download icon on each version,
"Download version {n}" · a delete icon on the latest but for version 1, "Delete version {n}", with Edit images and Import on.

**Over the list**, for every asset outside the Trash and for a Guest too: Download, or "Download Latest Version" where the
account sees more than one version · Add a new version, with Edit images and Import on, but not for an External asset.

**Comment**, with Edit images and outside the Trash, with Import off too: the comment, or "Add comment" where there is none,
is a button that opens it for typing, "Comment on version {n}" for screen readers. **Buttons**, once something is typed:
Cancel · Save. A reason under **Refused, for a comment** shows under it, and what was typed stays. Its status, its snackbar
and the warning before leaving are those of a Custom field, with "Comment on version {n}" as `{field}`.

**In the version bar**, while an older version is on show: "Version {n} of {latest}", and beside Make latest the other change
of the asset that runs, as in the Edit bar. **Buttons**, unless the version has the latest one's file: Compare, with the
tooltip "Compare with the latest version", but not for a Video · Make latest, with Edit images, Import on and outside the
Trash. While Compare is on, each side of the picture is labeled "Version {n}".

**Make latest** asks nothing. **Snackbars:** "Version {n} is now the latest, as version {new}" · "Could not make version {n}
the latest: {error}", a warning where the reason is one of the first two under **Refused** · "Version {n} was not made the
latest, so your changes to this photo are kept", a warning, as for Delete. Once the asset has been left, the first two say
"version {n} of {file}".

**Delete** asks first, in the version's row.

> Delete version {n}? Version {n} will be the latest again. This can’t be undone.

**Buttons:** Cancel · Delete

**Snackbars:** "Version {n} deleted" · "Could not delete version {n}: {error}", a warning where the reason is one of the
first two below · "Version {n} was not deleted, so your changes to this photo are kept", a warning, while an Edit is
being saved or after its save has failed.

**Add a new version** opens a dialog. **Title:** Add a new version

> Your file becomes the latest version. The older versions are kept.

**Fields:** File · Comment (optional). With no file, the browser asks for one in its own words. **Buttons:** Cancel · Upload

- While the file is sent: "Uploading…", with "{x} of {y} MB"
- Once it is sent, with Close in place of Cancel: "Adding the new version. It can no longer be cancelled, but you can close
  this dialog."

**Under the file:** a reason under **Refused**, or another `{error}` · "Drop one file", for a drop of several files or a
folder. After "Another asset already has this file." comes the link "Open that asset". After "The latest version has changed
since you opened this asset." comes "Upload again to add your file on top of it." **Under the comment**, before anything is
sent: "Use no more than 500 characters".

**Snackbars:** "Version {n} uploaded" · "Could not upload a new version: {error}", only where the dialog was closed, a warning
where the reason is one of the first two below · "Nothing was uploaded, so your changes to this photo are kept", a warning, as
for Delete. Once the asset has been left, the first two say "Version {n} of {file}" and "a new version of {file}".

**While another change of the asset runs**, a warning: "Version {n} was not deleted" · "Nothing was uploaded", then ": This
asset is being changed. Try again shortly."

**Refused**, for an Edit, an upload, Make latest and Delete; nothing changes:
- The latest version has changed since you opened this asset.
- This asset is being changed. Try again shortly.
- An External asset has no versions.
- The versions of an asset in the Trash can’t be changed. *(for a comment too)*
- This asset is still being imported.
- The latest version already has this file. *(an upload or Make latest)*
- Version 1 can’t be deleted.
- Version no longer available. *(Make latest, or a comment)*

**Refused, for an Edit:**
- Only a still image can be edited
- The original file of this asset is missing
- This photo can’t be rendered with the Edit.
- Another asset already has this file. *(the edited photo is byte for byte that asset's file)*

**Refused, for the file of an upload:**
- Another asset already has this file.
- Choose a file of the same kind as this asset: a still image, an animated image or a video.
- Unsupported media type · Cannot decode image · Animated WebP is not supported · No usable picture in the raw file ·
  Cannot decode video

**Refused, for a comment:** Use no more than 500 characters · Remove control characters.

## 7. Curation

**Opening it on a selection too large**, a warning snackbar: "Select up to {n} images to compare."

**Opening it where External assets leave fewer than two**, a warning snackbar: "Select at least two images outside External
folders to compare."

**Header, except over picked photos:** "No sequences left" · "1 sequence left" · "{n} sequences left"

**The Keys button** opens a panel of Curation's shortcuts, each with its description from the Shortcuts tab.

**A set:**
- "Fewer than two images are left to compare"
- "Comparing the first {n} of {total} frames. This Sequence stays queued."
- "Too close to call"
- "Press {keep left} or {keep right} to keep a frame", beside Resolve while no frame is kept: the account's
  keys, 1 and 2 by default. "No frame kept yet" where either has more than two keys
- The button that ends the set: "Keep {Left / Right}, trash {m}" · "Keep this, trash {m}", with one frame on the stage ·
  "Keep {n}, trash {m}", for several frames or one that is not on the stage · "Keep 0, trash 0", disabled, while no frame
  is kept
- The mark on the compared-against frame, under its photo and in the strip: "Comparing against". Under any other frame, the
  button "Compare against this"
- Under the focused frame: "{x} of {n}", its place in the strip, between two arrows read aloud as "Previous frame" and
  "Next frame"
- The mark on a Pick: "Keep" · "Keep and {n} more"
- On a frame: "Not measured" · "Only frame with no detected issues."
- A warning where every frame is in one Bundle: "All frames flagged as “{Bundle}” ({readings}).", or "All frames flagged
  as “{Bundle}.” At least one limit per frame ({readings})." where no one reading holds for all. `{Bundle}` is Too dark · Too bright.
  `{readings}`, joined by "; ": "at least {v} crushed shadows, the limit {l}" · "at least {v} blown highlights, the limit
  {l}" · "luminance at most {v}, under {l}" · "luminance at least {v}, over {l}".
- A warning where a Person's eyes are closed in every frame of a Sequence: "1 person's eyes are closed or lowered in every
  frame of a Sequence." · "{n} people's eyes are closed or lowered in every frame of a Sequence."
- A Bundle's name: Poor faces · Eyes closed · Blurry · Too dark · Too bright
- A frame's reasons, over its photo while its Bundle's Details is on:
  - Face quality {v} (personal best {b}).
  - Missing here. Detected in {x} of {n} frames.
  - Eye openness {v} (personal best {b}). · Eye openness {v} (limit {l})., where no other frame of the Sequence read that
    Person's eyes
  - Face sharpness {v} (personal best {b}).
  - Sharpness {v} (Sequence best {b}).
  - Crushed shadows {v} (limit {l}).
  - Blown highlights {v} (limit {l}).
  - Luminance {v}, under {l}
  - Luminance {v}, over {l}
  - Brightness {v} (closest to target {b}).
- A face crop's label: "Zoom to this person" · "Zoom to this person. Eyes closed", where the crop carries the mark of
  closed eyes

**Footer:** "1 frame marked for Trash belongs to an album or Location." · "{n} frames marked for Trash belong to an album or Location."

**When Curation closes with no set left**, a success snackbar for the last outcome, with Undo: "Kept {1 frame / n frames},
trashed {1 frame / n frames}" · "Trashed {1 frame / n frames}". If the queue had no set to show, an information snackbar:
"No sequences left"

**Where a set cannot be read:** "Couldn’t load frames.", with Try again.

**Errors, in the snackbar:** "Error in Curation: {error}" · "Couldn’t load the Curation queue: {error}" Among the
`{error}`s: "The library is busy: nothing was saved. Try again in a moment" · "Undo is no longer available." · "A frame
marked Keep is no longer available."

## 8. Import

### Uploads

The File upload and Folder upload sections of the Import page.

**While the Library’s files cannot be reached**, a warning notice at the top of the page: "This Library’s files can’t be
reached right now. Nothing has been lost. To upload files, reload this page later." To an Admin with the reason, as over
the **Results**.

**Under the section:**
- "Choose a destination folder", an error, where Skip Triage (To a folder, with Triage off) or Keep folder structure is on and no folder is chosen.
- "Keep this page open until the upload ends.", while it runs. Until it is cancelled, leaving or reloading the page has
  the browser ask first, in its own words.
- Progress: "Reading…" · "Cancelling…" · "{x} of {1 file / n files} · {sent} of {total} {unit}", then " · {f} failed"
  where files failed. `{unit}` is B, KB, MB, GB or TB.
- "No importable files selected.", a warning, where nothing picked can be imported.
- "The upload was cancelled.", a warning, where it was cancelled while the files were read.
- At the end: "Sent {1 file / n files}." or "Sent {x} of {1 file / n files}.", then any of " {f} failed.", " The upload
  was cancelled.", " The upload was stopped.". A warning where not every file was sent.

**Errors, in the snackbar:**

- "Could not start the upload: {error}". Among the `{error}`s: "The destination folder is in the Trash" · "This External
  folder is read-only and can’t be changed or moved." · "Use no more than 255 characters" · "This Library’s files can’t be
  reached right now."
- "The upload was stopped: {error}". Among the `{error}`s: "This import has already ended." · "This Library’s files can’t
  be reached right now."
- "Import status will show In progress until the server restarts."

### Import history

**With no Imports:** "No imports yet. Uploads and scans that find files will appear here."

**An Import:**
- "{who} · {time} · into {destination}", `{who}` being "Watch folder", the account's name or "Deleted account", and
  `{destination}` a folder's path or "Triage", or with Triage off "Top level". With Folders off
  it is "Triage" or "Browse". " · interrupted by a restart" follows where a restart cut it short.
- An upload of files with no name of its own is titled "1 file" or "{n} files".
- Its counts, each where it is not 0: "{n} imported" · "{n} already in the Library" · "{n} unsupported" · "{n} failed",
  and "{n} remaining" while it runs.
- Under its list: "Showing {n} of {total} Imports"

**Its files**, once expanded:
- "No files" where none fits the filter, and "Showing {n} of {total} files" where more follow.
- Each file's outcome: imported (opens in a new tab) · pending · already in the Library · unsupported · failed
- A file already in the Library says where: "Already in the Library: {where}", `{where}` being "Triage", "Top level" or
  the folder's path.
- A failed or unsupported file says why:
  - Duplicate asset
  - Unsupported media type
  - Cannot decode image
  - Animated WebP is not supported
  - No usable picture in the raw file
  - Cannot decode video
  - Storage error
  - Import queue unavailable
  - Interrupted by a restart
  - Upload failed
  - Cannot read the file
  - Cannot read the file's name
  - File path contains a null character.
  - The destination folder is in the Trash
  - Couldn’t create a destination folder ({why}), `{why}` being "An External folder with this name already exists
    here", "its name is taken", "Use no more than 250 characters" or "Enter a shorter value."
  - Matching copy unavailable in the Library.
  - The account that imported this file no longer exists
  - The account that imported this file is deactivated
  - The External folder is paused
  - The External folder was removed
  - The External folder's path was changed
  - The file changed or was removed while it was read
  - Same person detected twice.
  - Unknown error, for any other cause

**Where the status feed gives up reconnecting**, a warning notice: "Reload to resume live import updates."

### Watch folders

The Watch folder cards of the Import page.

**With no Watch folders:** "Add a Watch folder to import supported files automatically." to an
Admin, "No Watch folders. An Admin can add one." to others.

**A card:**
- "into {path}" or "into Triage", or with Folders off "into Browse" for one that has a destination, then "scanning now", "scanned {time}" or "not scanned yet".
- "{n} imported", then ", {n} failed" where files failed.
- " · deletes imported files" where it does, and " · keeps files that an External folder may still need" while
  it keeps them.
- The status: "Watching", "Paused" or "Unavailable", then why, as written here: lower case, with no full stop.
  - Paused: its owner was deactivated · its owner is no longer an Admin · the server was restored from a Backup ·
    destination folder is in the Trash · nothing, where an Admin paused it
  - Unavailable: the path does not exist · the path is not a directory · the path is not readable · this path overlaps
    a directory used by Altitude · this path contains a directory used by Altitude ({path}) · the path is
    not writable, so imported files cannot be deleted · the path overlaps another Watch folder · the path overlaps an
    External folder
  - Unavailable after a scan that left a problem: the Notes of the **External folder** dialog, joined by "; ", with no
    full stop.

**Where a deleted External folder holds up the deletion of imported files**, under the card. To an Admin, one paragraph
per External folder:
- Imported files are kept until {date}. To end the wait, select Purge now for "{name}" in External folder history.
- Where it is of another Library: Imported files are kept until {date}. To end the wait, purge "{name}" in the External
  folder history for "{library}".
- Where it is being purged: Imported files are kept until the External folder purge finishes ("{name}"). For a folder
  from another Library, the parenthesis reads ("{name}" in "{library}").

To others:
- Imported files are kept until {date} unless an Admin purges the deleted External folder sooner.
- Imported files are kept until {date} unless an Admin purges the deleted External folders sooner.
- Where they are being purged: Imported files are kept until the External folder purge finishes. · Imported files are
  kept until the External folder purges finish.

**Snackbars:** "Scanning {name}" · "{name} paused" · "{name} resumed" · "{name} will retry failed files on its next scan."
All show as information except "{name} paused" and "{name} resumed", which are successes. On Scan now from a card shown
before a change, a warning: "The Watch folder is paused" · "The destination folder is in the Trash". While the Library’s
files cannot be reached, the **Files out of reach** sentence, an error.

## 9. Sign-in, accounts and settings

### Login

**Under the form, on a refused login:** "Wrong email, username or password"

### Database upgrade

While the server’s database is behind, and until the app is ready, every address shows this page.

`{x}` is a step's number, `{title}` its title, and `{duration}` a length of time, such as "41 s", "1 min 20 s", "12 min" or
"1 h 5 min".

#### Waiting for an Admin

**Title:** Altitude needs to upgrade its database

> Altitude is unavailable until the upgrade is done. An Admin can start the upgrade here.
>
> {n} assets · {n} steps
>
> Some steps show the time left while they run. Upgrading large Libraries can take hours.

For one, use "1 asset" or "1 step".

**A warning notice:**
- On SQLite: "The upgrade can only be undone by restoring a backup. Step 1 saves a copy of the database. Your photos are
  not included in it."
- On PostgreSQL: "The upgrade can only be undone by restoring a backup. The upgrade does not back up a PostgreSQL
  database, so make a backup before you start."

**In the form, on PostgreSQL only:**
- "For example, with this command:", then `pg_dump --format=custom --file=altitude.dump altitude`
- On the Copy button, for 2 seconds after a click: "Copied" or "Copy failed". Either way the command stays selected
- The box to check: "I have a backup of the database"

**In the form, on a refused start:**
- The login is not an active Admin’s, or the password is wrong, also on Try again: "The upgrade did not start. Check your
  email or username and your password. Only an Admin can start it."
- On PostgreSQL, "I have a backup of the database" is not checked: "The upgrade did not start. Confirm that you have a
  backup of the database."

#### Upgrading

**Title:** Upgrading the database

> You can close this page. The upgrade continues on the server.
>
> Step {x} of {n}
>
> Started at {time}

- For a moment after the last step, in place of its number: "{n} steps finished", or "1 step finished".
- Where it started on an earlier day: "Started on {date and time}". Nothing is said of the start until a step has begun.

#### The upgrade failed

**Title:** The upgrade stopped

**An error notice:**
- A step failed: "Step {x}, “{title}”, failed. Finished work is saved. See the server log for the reason."
- The first step failed, and had saved nothing: "Step 1, “{title}”, failed. See the server log for the reason." On SQLite
  that step is the copy: "Step 1, “Save a copy of the database”, failed. See the server log for the reason."
- It stopped between two steps or after the last: "Finished work is saved. See the server log for the reason."
- It stopped before the first step, or the steps are not known: "See the server log for the reason."

**Under it:** "Step {x} of {n}", the step that failed or was next. After the last step: "{n} steps finished", or "1 step
finished".

**Under Try again:** "The upgrade will continue from where it stopped."

**Under Or go back:**
- On SQLite: "Restore the copy of the database saved in step 1, {file name}, then start the previous version of Altitude."
  Where the steps are not known, or the copy is no longer beside the database: "Restore the copy of the database, if step 1
  saved one, then start the previous version of Altitude."
- On PostgreSQL: "Restore your backup of the database, then start the previous version of Altitude."

**On SQLite, where step 1 failed or never started**, so there is no copy of the database:
- Under Try again: "The upgrade will start again from the first step."
- Under Or go back: "Nothing was changed. You can start the previous version of Altitude without restoring anything."

#### Starting the app

**Title:** Starting Altitude

> The upgrade is done. The login page will open automatically.
>
> {n} steps finished
>
> Started at {time} · Took {duration}

- For one, use "1 step finished".
- Where it started on an earlier day: "Started on {date and time} · Took {duration}".
- " · Took {duration}" is left out where the page missed the end of the last step.

#### The connection is lost

In any state, a warning notice after 5 seconds without a connection: "Connection lost. Reconnecting… This page may be out
of date." During the upgrade it replaces "You can close this page. The upgrade continues on the server."

#### The steps

- Over the copy of the database, on SQLite only: "Preparation". Over the steps of each version: "Database version {n}".
- The copy: "Save a copy of the database". The other titles, and the line that some have under them, come from the
  [registry of versions](../../altitude/src/altitude/core/service/migration/Migrations.scala).
- Beside a title: "{duration}" for a finished step, or so far for a step under way that counts no items; "Failed".
- Under a step that counts items, while it is under way or failed: "{done} of {total}".
- Beside the count, while the step is under way and once its speed is known: "Less than a minute left in this step" ·
  "About {n} minutes left in this step" · "About {n} hours left in this step" · "About {n} hours {m} minutes left in this
  step". For one, use "1 minute" or "1 hour".

#### The browser tab

| When | Title |
|---|---|
| Until the page has loaded, and during the upgrade while the steps are not known | "Database upgrade · Altitude" |
| Waiting for an Admin | "Upgrade needed · Altitude" |
| Upgrading | "Step {x} of {n} · Altitude", or "{p}% · Step {x} of {n} · Altitude" for a step that counts items |
| Upgrading, for a moment after the last step | "{n} steps finished · Altitude" or "1 step finished · Altitude" |
| Failed | "Upgrade stopped · Altitude" |
| Starting the app | "Starting · Altitude" |
| Connection lost, in any state | "Reconnecting · Altitude" |

#### What a screen reader is told of the upgrade

- As a step starts: "Step {x} of {n}: {title}"
- On a failure: "The upgrade stopped. ", then the text of the error notice
- At the end: "The upgrade is done. Altitude is starting."
- As the connection is lost: "Connection lost. Reconnecting…"
- After Copy: "Command copied" · "Copy failed. Copy the selected command manually."
- A step's icon is read aloud as "Finished", "In progress", "Failed" or "Connection lost".

### Setup

**Above the form, when a submission fails:**
- Altitude was set up already, in another tab or by another person: "Altitude is already set up. Log in instead."
- A request the route refused, in the route's words: any other plain-text 400
- Any other failure: "Setup failed. The server log says why."
- No answer: "The server did not respond. Please try again."

**The Storage field**, only on a server with an Object store: as in the **New library** dialog, with the **Storage
errors**.

### Opening a Library

The whole page reads, where a page is opened:
- With no Library the account sees: "No Libraries available to your account."
- For a Library that does not exist or that the account cannot see: "Library not found"

### Users page

**A card:** "Status: Active" or "Status: Deactivated". Under New Libraries: "All" for an Admin, "Off" where the flag is
off, then "On" for a Guest, "On · Access only" for a User with no Permission, "On · {permissions}" for a User with some.

**An empty tab:** "No Admins" · "No Users" · "No Guests"

**Snackbars:** "{name} deactivated" · "{name} reactivated"

### Custom fields

A page for holders of Manage metadata, opened from the nav's Settings menu.

- Under the heading: "Guests can see every value on assets in Browse, including notes."
- With no field: "No Custom fields yet", then "Add a field to record something about your assets, such as the client or the
  mood."
- With a filter that no name matches: "No fields match the filter."
- In the Presets column: "Any value", for a field without Presets · "—", for a type that cannot have any · "No Presets yet, so
  assets can’t have a value", a warning · "+{n} more", after the first 12

### Settings

The same on System Defaults, Library Features and Library Overrides, except where an entry names its page.

**Snackbar:** "Settings saved"

**Marks:**
- On Defaults, after the label of a system-wide Setting, or on the heading of a group whose every Setting is: "System-wide"
- On Library Overrides, after the label of an overridden Setting: "Overridden", and beside its reset button:
  "Default: {value}"
- On Library Overrides, under the heading: "Storage: This server" · "Storage: {name} · bucket {bucket}", for an Object
  store · "Storage: {name} · no longer in the config file", for one that is not there any more · "Storage: unknown", where
  the Library's row names none
- On Library Overrides, the filter: "Show only overridden ({n})"; ticked, with nothing overridden: "No overrides."

**Under a setting:**
- Field labels and help are defined in the [Settings registry](../../altitude/src/altitude/core/models/Settings.scala).
- Under Triage, while it is unchecked and there is something in Triage: "Saving moves {n} assets out of Triage. Those with
  no folder go to the root folder. This cannot be undone." For one: "Saving moves 1 asset out of Triage. If it has no
  folder, it goes to the root folder. This cannot be undone." On Defaults the first sentence ends with ", in every
  Library that uses this Default."
- Saved but not yet running: "{saved} after restart · {running} now"
- Import parallelism, what runs: "Running {n} threads: {why}" ("1 thread" where it is one), `{why}` being "the Setting",
  "capped by import.parallelism.max", or "chosen automatically from half the CPU cores or half the memory, whichever
  allows fewer", then ", with a minimum of 2" where the floor applies.
- Errors, after Save:
  - Must be a number · Use decimal notation, such as 0.001. · Must be a whole number
  - Must be at least {min} · Must be above {min} · Must be at most {max} · Must be below {max}
  - Must contain {z}, {x} and {y} · Use an HTTP or HTTPS URL.
  - Must be at least the Smallest face value. · Must be at least four times the Match count value. · Must be at least the
    Keep threshold value. · Must be at least the Minimum cluster frames value. · Must be below the Curation bright limit
    value. · Must be above the Curation dark limit value. · Must be at least the External folder recovery window, or 0 to
    keep the history forever. · Must not be longer than the External folder history.
  - On Defaults, under the Setting just changed, where its new value breaks such a rule against a Library's
    override of the other Setting: “{library}” overrides {setting} with {value}. Use {bound} here, or change that
    override. `{bound}` is "{n} or higher", "{n} or lower", "under {n}" or "over {n}". Where several Libraries break
    it, the one named is the one whose bound is tightest.
  - On Library Overrides, under Match count, where the system-wide Vector index search width is under four times it:
    Vector index search width is {width} for every Library. Use {max} or lower. `{max}` is the width divided by 4,
    rounded down.

### Library statistics

A member's page, "Library Statistics" in the nav's Settings menu.

- While the breakdowns are counted: "Counting assets…"
- In their place, when there is nothing to count: "No assets in Browse or Triage." With Triage off:
  "No assets in Browse."
- Under the chart of Years taken, for assets with no capture date: "No Date Taken: {count} assets, {size}". The tooltip of
  a year's column: "{year}: {count} assets, {size}"

### Library History and User History

"Library History" is an Admin's page, "User History" a member's own, both opened from the nav's Settings menu.

**The filters:**

- With nothing picked: "Anyone" *(Library History only)* · "Any change" · "Any time". With one thing, its chip's words. With
  more: "{n} selected" · "{n} kinds of change"
- Beside a person: "@{username}", or "Deleted" once the account is gone. An account in the address that no entry names:
  "Unknown account"
- The time, on its button and its chip, in the reader's zone and format, never as "Today", since the address keeps that day:
  "Dec 30, 2026" · "Dec 24 – 30, 2026" · "Dec 30, 2026, 2:55 – 3:56 PM" · "From {time}" · "Until {time}"
- Under the two times: "“From” must be before “To”."
- The placeholder for names: "Folder, album, Location or Person"

**At the top:** "Who changed what in {library}." · on User History "What you changed in {library}." Then how long entries are
kept, `{time}` being "for 1 day", "for {n} days" or "forever":

- "Entries are kept {time}."
- Where the External folder history has another limit, and the reader can see an entry of it: "Entries are kept {time}, and
  those about External folders {time}."

**The day headings**, in the reader's zone and format: "Today · Wednesday, December 30, 2026" · "Yesterday · {day}" · "{day}"

**An entry:** its sentence, then "{who} · {time}". `{who}` is the person's name as the account was then, "A scan", "The daily
job", or "Deleted account" for an upload whose account and assets are gone. `{assets}` is "1 asset" or "{n} assets". Names are
bold. Of more than three, the first three show: "{a}, {b}, {c} and {n} more". An older entry without a name says "a folder",
"an album" and so on.

- Assets: Moved {assets} to folder {name} · Moved {assets} to Trash · Restored {assets} from Trash · Purged {assets} · Emptied
  the Trash: purged {assets} · Moved {assets} out of Triage · Curated {n} frames: kept {x}, trashed {y} · Stacked {assets} ·
  Unstacked {assets} · Removed {file} from its stack · Made {file} the primary of its stack · Resolved {n} sets of duplicates:
  kept {x}, trashed {y} · Marked {assets} in {n} sets as not duplicates. One set is "1 set"
- Details: Shifted the Date Taken of {assets} by {change} · Set the Date Taken of {assets} to {date}, with the time only
  where it is known · Edited field {name} on {assets} · Edited fields {names} on {assets} · Set field {name} to {value} on {file} · Added {value} to field {name} on {file} · Removed {value} from field
  {name} on {file} · Cleared field {name} on {file} · Edited {file}, as version {n} · Edited {file} · Reverted {file} to the original · Uploaded version {n} of
  {file} · Made version {n} of {file} the latest, as version {n} · Deleted version {n} of {file} · Changed the comment of
  version {n} of {file}
- Albums and Locations: Added {assets} to album {name} · Removed {assets} from album {name} · Set the Location of {assets} to
  {name} · Cleared the Location of {assets} · Removed {assets} from Location {name} · Moved Location {name} to Category {name} · Moved Location {name} out of its
  Category. For an album, a Location and a Category: Added album {name} · Renamed album {name} to {name} · Deleted album
  {name}, with ", which had {assets}" where it had any
- Folders: Added folder {name} · Added folders {names} · Renamed folder {name} to {name} · Moved folder {name} to {name} ·
  Deleted folder {name}, with " and moved its {assets} to Trash" where it had any
- People: Moved a Face from {name} to {name} · Removed a Face from Person {name} · Renamed Person {name} to {name} · Merged
  {name} into {name} · Hid Person {name} · Showed Person {name} again · Changed the cover image of Person {name} · Marked
  Person {name} as a bad match · Marked {name} and {name} as different people · Removed the “different people” mark from {name}
  and {name}
- Library setup: Added Custom field {name} · Edited Custom field {name} · Renamed Custom field {name} to {name} · Edited Custom
  field {name} and renamed it to {name} · Deleted Custom field {name}, with ", which had values on {assets}" · Turned on the
  Feature {name} · Turned off the Feature {name} · Changed the Override {name} · Changed the Features {names} · Changed the
  Overrides {names} · Renamed the Library from {name} to {name} · Took over the Library’s files · Added, Paused, Resumed or
  Removed Watch folder {name}, and its edits and renames as those of a Custom field
- Imports: Uploaded {assets} · Uploaded {assets} from {name} · Imported {assets} from Watch folder {name} · Imported {assets}
  from External folder {name}
- External folders: "External folder {name}: ", then **What an entry says changed** of the External folder history, and on
  a pause its reason, as in **Why, on an entry**
- Undo: Undid “{the sentence of the change}” · Undid a change by {name}: “{the sentence of the change}” · Undid a change. The
  change that it took back is marked "Undone"

**An opened entry** has "When", "Who", then what it holds of these:

- Each changed value: "from {value} to {value}", or "to {value}" alone for a set Date Taken, or a line for each with
  its assets, "from {value}: {assets}". Values left out: "{n} more". A Library that follows a Default: "{value} (the Default)". Nothing there: "not set" · "no folder" · "no Location"
  · "no Category" · "no color" · "no Presets" · "no comment" · "none" · "automatic" · "empty". A change that no value tells: "changed" · "cleared"
- Result:
  - "1 asset stayed in Trash because an identical asset already exists." · "{n} assets stayed in Trash because identical assets
    already exist."
  - "Undone for {assets}." · "{x} skipped because of later changes."
  - "Not imported: {n} already in the Library, {n} unsupported, {n} failed"
- The file names, up to 20, then "and {n} more"
- Undo:
  - On a purge: "The files were deleted, so this can’t be undone." Of an External folder: "The assets were permanently
    deleted, so this can’t be undone."
  - On a change that was undone: "Undone by {name}, {time}"

**To a screen reader**, once the list has changed: "1 entry shown" · "{n} entries shown" · "No entries match". After Show more:
"1 more entry shown" · "{n} more entries shown" · "No more entries"

**With nothing to show:** "No entries match these filters." with the button Clear filters. Without a filter: "No entries yet."

### Backup

An Admin's page, opened from the nav's Settings menu.

**The mark** on the nav's Settings entry and on the menu's System Backup, a warning icon, says why on hover and to a
screen reader:

- Backup stalled *(it has read and written nothing for an hour)*
- Backup settings need to be saved *(after a Server restore)*
- The last backup failed
- Last backup found missing originals

**Snackbar:** "Settings saved" · "Backup started" (information) · "Command copied" · "Copy failed. Copy the selected command manually." (warning)

**Status**, before the page is saved for the first time, a notice:

> Choose a backup destination below and select Save.

After a Server restore, until the page is saved, a warning notice:

> Save these settings to allow backups. If the original server is still in use, choose a different directory first.

Else:

| Where | Text |
|---|---|
| In progress, while a backup runs | "Copying the database", then "{x} of {y} files" |
| In progress, a warning notice once it has read and written nothing for an hour | "This backup has made no progress for an hour. Check that its drive is connected. No other backup can start until this one ends or the server restarts." |
| Last backup | "None yet" · "{date and time} Succeeded" · "{date and time} Failed", then the reason (below) |
| Last backup, a success that missed originals | "{n} original files were missing or damaged. See the server log for details." For one, use "1 original file was missing …" |
| Next backup | "{date and time}" · "Within a minute" · "Not scheduled" |

**Why Back up now starts no backup**, in the snackbar, a warning:

- A backup is already under way.
- Choose and save a backup destination first.
- This server was restored from a Backup. Save this page before you start a backup.
- The server is stopping. No backup can start.

**The form:**

- Under Directory: "Use the full path to an existing directory, ideally on a separate disk. In Docker, use the container path."
- A warning notice there: "Backups contain media, account password hashes, and the link-signing key. Limit who can read this directory."
- Under it: "Back up your config file and External folder originals separately."
- With a Library on an Object store, a warning notice: "Backups leave out the files of Libraries on Object stores: {names}. Copy
  their buckets separately."
- Incremental: "Shares unchanged files to save time and space."
- Archive: "Creates a single, self-contained archive."
- Leave out Previews: "Backups contain far fewer files but take up nearly as much space. After a restore, Altitude makes the
  Previews again in the background. Previews of External assets are always included."
- Include a JSON copy of the database: "Lets you restore a Backup into a server that uses {other engine}, and lets scripts
  read your data. The copy contains account password hashes and the link-signing key." `{other engine}`, here and in the
  list of Backups, is SQLite or PostgreSQL: the one that the server, or the Backup listed, does not use.
- Under Backups to keep: "Keep this many recent Backups, plus one older Backup if it’s missing fewer originals."
- Under Time: "Server time ({time zone})"

**Errors**, after Save:

- Directory: the **Path errors**, and
  - Choose a directory the server can write to
  - Backup directory access timed out. Check the drive and try again.
  - Another Altitude server owns {path}. Choose a different directory. If that server has been retired, you can delete
    altitude-backups.json and save again.
  - altitude-backups.json in {path} could not be read. If the file is damaged and no other server uses the directory, delete it
    and save the System Backup settings again.
  - altitude-backups.json could not be written to {path}{: reason}.
- Format, Automatic backups and Day: Choose one of the options
- Backups to keep: Must be a whole number · Must be at least 1 · Must be at most 365
- Time: Enter a time, such as 03:00

**The Backups:**

- While they are read: "Reading the directory…"
- None: "No Backups found."
- A warning notice: "The backup destination shares a disk with the Data directory. Choose a separate disk."
- Over the list: "Run the command on the empty target server before its first start. Use that server’s JAR filename, or mount
  the directory at the command’s container path in Docker."
- After a Backup’s size: "1 missing original" or "{n} missing originals", then "Without Previews" where any were left out,
  then "JSON copy" where it has one. Open the commands with "Restore commands". In place of the size and the commands, "Damaged
  or unreadable".
- Under the restore commands of a Backup with a JSON copy: "You can also restore this Backup into a server that uses {other
  engine}."
- In place of the list, an error notice: "Couldn’t list Backups. Check the drive and reload the page." or the Directory error
  of a drive that did not respond.

**Why the last backup failed:**

- altitude-backups.json is not in {path}. The backup drive may not be connected. If this is the right directory, save the
  System Backup settings again.
- The marker’s two refusals under **Errors** above, where the file names another server or cannot be read
- The Data directory is missing its repositories folder. Check the Data disk.
- No intact original files were found in the Data directory. Check the Data disk.
- A folder in the Data directory could not be read. See the server's log for its path.
- The database could not be copied.
- The JSON copy can’t include {table}.{column}: columns of type {type} are not supported.
- The JSON copy can’t include a value in {table}.{column}: {reason}. (`{reason}` is "expected true or false", "expected a
  number", "expected a whole number", "expected a finite number", "expected a time such as 2026-12-24 03:00:00.1234", "expected
  a day such as 2026-12-24" or what the value’s conversion says.)
- Couldn’t access temporary backup files in the Data directory{: reason}.
- The backup could not be written to {path}{: reason}.
- Available space in {path} is {available}. The backup needs {required} of free space, including a {reserve} reserve.
  (`{path}` is "the Data directory" when that disk is too full.)
- The server stopped before the backup was complete.
- The backup failed for an unexpected reason. See the server's log.

`{: reason}` is ": access is denied", ": a file or folder is gone, or its drive is no longer connected" or what the system says,
and is left out where it says nothing.

#### Server restore command

- Invalid arguments ({args}). Start with no arguments, or use `--restore <path> [--skip-damaged]` on an empty server.
  `--skip-damaged` skips and lists damaged files.
- When the Data directory already contains files, the error adds "If these files are from an interrupted restore, move the
  folder out of the Data directory and retry."
- Choose one Backup from {path}. Options include {list}.
- This Backup has no JSON copy, so it requires {engine}. Set `ALTITUDE_DB_ENGINE` or `db.engine` to {value} and retry, or make a
  new Backup that includes a JSON copy of the database. (`{engine}` is SQLite or PostgreSQL, `{value}` is `sqlite` or `postgres`.)
- The pgvector extension cannot be created in this server's database. The server is still empty. Make sure that pgvector is
  installed on the PostgreSQL server, have a superuser run `CREATE EXTENSION vector` in this database, and run the command again.
  PostgreSQL says: {error}
- When the server uses the other database engine and the JSON copy does not fit its tables: "Couldn’t load {file} from the JSON
  copy: {reason}. The server is still empty." `{file}` is `{table}.jsonl` or `counters.json`. `{reason}` is "this server has no
  such table", "the file is missing", "the columns don’t match this server’s table: {columns}", "the value of {column} can’t be
  read ({why})" or what the database says.
- When rows of the JSON copy refer to missing ones, on SQLite: "The Backup {path} is damaged: database-json.zip has rows that
  refer to missing rows: {table} to {table}. The server is still empty." It then says that `--skip-damaged` cannot help, and lists
  other Backups to try.
- When the restore can skip damaged files, the error adds "Rerun with `--skip-damaged` to restore the remaining files and list
  what was skipped."
- {n} originals were missing or damaged on the source server. Their Library entries were restored without the files.
  For one, use "1 original was missing …".
- In `server-restore-left-out.txt`: "Before starting Altitude, copy any unchanged originals to their listed paths under the
  Data directory to retain their albums and people." · "Their assets are in the Libraries, but cannot be opened. Where a
  version is named, only that version cannot be opened." · "After it starts, Altitude makes missing Previews again from their
  originals. Missing face images and Previews of External assets stay missing." An older version is listed as "{file name}
  (version {n}, not the latest)".

### Help

- Feature label: "Requires {Feature} to be enabled".
- With a filter that no page title or section heading matches: "No pages match the filter."

### User Preferences

**The Keyboard shortcuts tab:**

- A lock's title and accessible label: "Fixed shortcut"
- The Reset tooltip for a customized shortcut: "Reset to {keys}". Its snackbar is "Shortcut reset to {keys}." If another
  shortcut already uses the default or its second keys, Reset opens Change shortcut. If the conflict happens after the list
  loads, the snackbar says "“{shortcut label}” already uses {keys} in {screen}."
- Above the table for focused controls: "Fixed shortcuts for the controls below."
- The table for focused controls lists Home, End and Enter for "Explorer, Detail, or Edit divider". The Move to folder
  filter box: "First match / Most recent destination". The video player's P key: "Toggles picture-in-picture and may toggle
  Face highlights"; its ? key: "Opens the player's own list of shortcuts, where ← →, F, M, and C do not apply". The map's
  `+` or `=` / `-`: "Zooms in / out by one level, or three with Shift. Shift++ zooms by three levels."

**Shortcut descriptions** by screen, as far as they read as sentences. All are in `Shortcuts.rows`
([Shortcuts.scala](../../altitude/src/altitude/core/models/Shortcuts.scala)), the focused controls' in `onControl`
([shortcut_list.scala.html](../../altitude/views/htmx/shortcut_list.scala.html)). The list shows a description's first
sentence as the label; Change shortcut shows all of it.

- Everywhere: "Dismisses the active menu, dialog, or panel"
- Results grid: "Select all. Press again to include excluded assets." · "Undoes the last change while its message shows" ·
  "Toggles asset selection" · "Deselects or selects an asset" · "Selects assets inside the box" ·
  "Deselects assets inside the box" · "Cancels box selection"
- Asset detail: "Hold to show the original" · "Toggles the Edit panel. Requires Edit images." · "Exits fullscreen, clears the
  selected face, ends Compare, or closes Asset detail, one step per press."
- Edit panel: "Saves edits when no button or link has focus" · "Turns off the Level tool, prompts about unsaved edits, or
  closes the Crop tool, one step per press."
- Curation: "Moves focus between frames" · "Toggles Keep for the left frame" · "Toggles Keep for the right frame" · "Keeps
  the marked frames and moves the rest to the Trash" · "Moves the focused Bundle to the Trash, except marked frames" ·
  "Zooms the Loupe in" · "Zooms the Loupe out" · "Moves focus in the Sequence rail"
