# Confirmation messages

Every confirmation message in the app, with room for new wording. Fill in **New wording** to change a message; a blank cell keeps it as it is.

- **Bold** in a message is bold in the app.
- `{…}` is filled in at runtime. Keep the ones a new wording still needs.
- "Adds" marks a sentence that follows the main one.

## 1. Batch op confirmation

Opens after Select all. Purge and Restore also open it for picked assets, and Move out of Triage with nothing selected.

Source: `altitude/views/htmx/batch_confirm_dialog.scala.html`; titles in `altitude/src/altitude/core/Const.scala`.

### Move to folder (a drop on a folder)

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Move to folder | |
| Body | 1 asset | **1 asset** moves to folder **"{name}"**. | Move **1 asset** to folder **"{name}"**. |
| Body | Several | **{n} assets** move to folder **"{name}"**. | Move **{n} assets** to folder **"{name}"**. |
| Body | 1 asset, to the root folder | **1 asset** moves to the root folder. | Move **1 asset** to the root folder. |
| Body | Several, to the root folder | **{n} assets** move to the root folder. | Move **{n} assets** to the root folder. |
| Body | None (shared with the dialog in section 2) | There is nothing to move. | |
| Button | 1 asset | Move 1 | |
| Button | Several | Move all {n} | |

### Recycle assets

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Recycle assets | |
| Body | 1 asset | **1 asset** goes to the Trash. It leaves its albums and Locations, and a restore does not put it back there. | Recyle **1 asset** |
| Body | Several | **{n} assets** go to the Trash. They leave their albums and Locations, and a restore does not put them back there. | Reycle **{n} assets** |
| Body | None | There is nothing to recycle. | |
| Button | 1 asset | Recycle 1 | |
| Button | Several | Recycle all {n} | |

### Restore assets

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Restore assets | |
| Body | 1 asset | Restore **1 asset**? | |
| Body | Several | Restore **{n} assets**? | |
| Body | None | There is nothing to restore. | |
| Button | 1 asset | Restore 1 | |
| Button | Several | Restore all {n} | |

### Purge assets

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Purge assets | |
| Body | 1 asset | **1 asset** is deleted permanently. Nothing brings it back. | Delete **1 asset** permanently |
| Body | Several | **{n} assets** are deleted permanently. Nothing brings them back. | Delete **{n} assets** permanently |
| Adds | 1 of the picked assets has left the Trash | 1 of the {picked} you picked is no longer in the Trash. | |
| Adds | Several of the picked assets have left the Trash | {x} of the {picked} you picked are no longer in the Trash. | |
| Body | None | There is nothing to delete. | |
| Button | 1 asset | Delete 1 permanently | |
| Button | Several | Delete all {n} permanently | |

### Remove from album

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Remove from album | |
| Body | 1 asset | **1 asset** leaves album **"{name}"**. The asset itself stays. | Remove **1 asset** from album **"{name}"** |
| Body | Several | **{n} assets** leave album **"{name}"**. The assets themselves stay. | Remove **{n} assets** from album **"{name}"** |
| Body | None | There is nothing to remove. | |
| Button | 1 asset | Remove 1 | |
| Button | Several | Remove all {n} | |

### Remove from location

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Remove from location | |
| Body | 1 asset | **1 asset** leaves Location **"{name}"**. The asset itself stays. | Remove **1 asset** from Location **"{name}"** |
| Body | Several | **{n} assets** leave Location **"{name}"**. The assets themselves stay. | Remove **{n} assets** from Location **"{name}"** |
| Body | None | There is nothing to remove. | |
| Button | 1 asset | Remove 1 | |
| Button | Several | Remove all {n} | |

### Move out of Triage

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Move out of Triage | |
| Body | 1 asset | **1 asset** leaves Triage. Nothing puts it back. | Move **1 asset** out of Triage into the Library |
| Body | Several | **{n} assets** leave Triage. Nothing puts them back. | Move **{n} assets** out of Triage into the Library |
| Body | None | There is nothing to move out of Triage. | |
| Button | 1 asset | Move 1 out of Triage | |
| Button | Several | Move all {n} out of Triage | |

### Shared by several Batch ops

The two exclusion sentences are in `altitude/views/includes/batch_assets.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Adds | 1 asset excluded (every op but Restore, and section 2) | The 1 you excluded stays as it is. | |
| Adds | Several excluded (every op but Restore, and section 2) | The {x} you excluded stay as they are. | |
| Body | Purge or Restore, the only picked asset has left the Trash | The asset you picked is not in the Trash any more. | |
| Body | Purge or Restore, all the picked assets have left the Trash | None of the assets you picked is in the Trash any more. | |
| Button | Every op | Cancel | |

## 2. Choose a target and confirm

A count is stated only after Select all. With picked assets these dialogs have no body sentence.

### Move to folder (the Move to menu)

Source: `altitude/views/htmx/move_to_folder_dialog.scala.html`. The title and the message over no asset are those of Move to folder in section 1.

| Part | When | Current | New wording |
|---|---|---|---|
| Body | 1 asset | **1 asset** of these results moves to the folder you choose. | Move **1 asset** to the folder you choose |
| Body | Several | All **{n} assets** of these results move to the folder you choose. | Move **{n} assets** to the folder you choose |
| Button | Picked assets | Move | |
| Button | After Select all, 1 asset | Move 1 | |
| Button | After Select all, several | Move all {n} | |
| Button | | Cancel | |

### Add to album and Add to location

Source: `altitude/views/includes/added_assets.scala.html` (body, shared by the two), `altitude/views/htmx/add_to_album_dialog.scala.html`, `altitude/views/htmx/add_to_location_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | Album | Add to album | |
| Title | Location | Add to location | |
| Body | 1 asset | 1 asset of these results is added. | Add **1 asset** |
| Body | Several | All {n} assets of these results are added. | Add **{n} assets** |
| Body | None | There is nothing to add. | |
| Button | | Add | |

## 3. Other confirmation dialogs

### Purge recycle bin

Source: `altitude/views/htmx/trashbin_header.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Purge recycle bin | |
| Body | | This will PERMANENTLY delete all items in the recycle bin. | |
| Button | | Delete everything permanently | |

### Delete folder

Source: `altitude/views/htmx/delete_folder_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete folder | |
| Body | No Watch folder sorts into it | *(none)* | |
| Body | 1 Watch folder | The Watch folder **{name}** sorts its files into this folder. It pauses until the folder is restored, or until an Admin gives it another destination. | |
| Body | Several Watch folders | The Watch folders **{a}**, **{b}** sort their files into this folder. They pause until the folder is restored, or until an Admin gives them another destination. | |
| Button | | Delete "**{name}**" and move assets into Recycle Bin | |

### Delete album

Source: `altitude/views/htmx/delete_album_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete album | |
| Body | | *(none)* | |
| Button | | Delete "**{name}**" (its assets are not affected) | |

### Delete location and Delete category

Source: `altitude/views/htmx/delete_location_dialog.scala.html`. Today the two share the button's text.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | Location | Delete location | |
| Title | Category | Delete category | |
| Body | Location | *(none)* | |
| Body | Category | Its Locations move to the top level. | Locations in this Category will become top-level |
| Button | Location | Delete "**{name}**" (its assets are not affected) | Delete "**{name}** (assets stay)|
| Button | Category | Delete "**{name}**" (its assets are not affected) | Delete "**{name}**" (assets stay)|

### Delete account

Source: `altitude/views/htmx/delete_account_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete {name} | |
| Body | | {name} (@{username}) is deleted for good. | Delete {name} (@{username}) permanently |
| Adds | No assets | They own no assets. | Huh?|
| Adds | 1 asset | Their 1 asset moves to you, in every Library. | |
| Adds | Several | Their {n} assets move to you, in every Library. | |
| Button | | Delete | |
| Button | | Cancel | |

### Remove Watch folder

Source: `altitude/views/htmx/remove_watch_folder_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Remove {name} | |
| Body | | {path} is no longer scanned. Its files stay on the server, and what it imported stays in the Library and in the Import history. | |
| Button | | Remove | |
| Button | | Cancel | |

### Merge people

Source: `altitude/views/htmx/merge_people_modal.scala.html`. The dialog has no sentence, only the two people with an arrow between them.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Merge people | |
| Body | | *(none)* | |
| Label | Under each person | {name} ({n} instances) | |
| Button | | Merge | |

### Changes not saved (the Edit panel)

Source: `altitude/views/includes/edit_panel.scala.html`; the body is in `altitude/static/js/edit/edit-panel.js`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Changes not saved | |
| Body | Changes held, not yet saved | The changes to this photo are not saved yet. | |
| Body | A save still on its way after a second | The last change to this photo is not saved yet. | |
| Button | | Keep editing | |
| Button | | Discard | |
| Button | | Save | |

## 4. Confirmations without a dialog of their own

Leaving the page with unsaved edits also asks, in the browser's own words, which the app cannot change.

### Remove a face (Asset detail)

Source: `altitude/views/htmx/detail_panel_people.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Button | Before the first click | Remove (click twice) | |
| Button | After the first click | Remove (last click) | |

### Merge from a face's Change list (Asset detail)

Source: `altitude/static/js/alpine/components/face-combobox.js`.

| Part | When | Current | New wording |
|---|---|---|---|
| Option | After the first pick | Merge {source} into {destination}? Pick again | |

### Delete imported files (the Watch folder form)

Source: `altitude/views/includes/watch_folder_deletion_notice.scala.html`; the button is in `altitude/views/htmx/watch_folder_form.scala.html` and its script.

| Part | When | Current | New wording |
|---|---|---|---|
| Notice | No files | **No files are in this folder now.** A file that arrives is deleted from the server once it is imported, | |
| Notice | 1 file | **1 file is in this folder now.** It is deleted from the server once it is imported, | |
| Notice | Several files | **{n} files are in this folder now.** Each is deleted from the server once it is imported, | |
| Notice | The path cannot be used | **The files in this folder are deleted.** Each is deleted from the server once it is imported, | |
| Ending | After each of the four | and so is one whose content the Library already has. Unsupported and failed files stay. | |
| Button | The switch is on | Save and delete imported files | |
