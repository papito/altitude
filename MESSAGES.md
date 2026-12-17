# Confirmation messages

Every confirmation message in the app, with room for new wording. Fill in **New wording** to change a message; a blank cell keeps it as it is. 

Do not update messages unless directed.

- **Bold** in a message is bold in the app.
- `{…}` is filled in at runtime. Keep the ones a new wording still needs.
- "Adds" marks a sentence that follows the main one.
- A dialog's buttons are in one row, Cancel first and its main action last (`altitude/views/includes/dialog_actions.scala.html`), whatever order the rows of a table give them.

## 1. Batch op confirmation

Opens after Select all. Purge and Restore also open it for picked assets, and Move out of Triage with nothing selected.

Source: `altitude/views/htmx/batch_confirm_dialog.scala.html`; titles in `altitude/src/altitude/core/Const.scala`.

### Move to folder (a drop on a folder)

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Move to folder | |
| Body | 1 asset | **1 asset** moves to folder **"{name}"**. | Move **1 asset** to **"{name}"**? |
| Body | Several | **{n} assets** move to folder **"{name}"**. | Move **{n} assets** to **"{name}"**? |
| Body | 1 asset, to the root folder | **1 asset** moves to the root folder. | Move **1 asset** to the root folder? |
| Body | Several, to the root folder | **{n} assets** move to the root folder. | Move **{n} assets** to the root folder? |
| Body | None (shared with the dialog in section 2) | There is nothing to move. | |
| Button | 1 asset | Move 1 | |
| Button | Several | Move all {n} | |
| Button | Several, with some in External folders that stay | Move {n} | |

### Recycle assets

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Recycle assets | |
| Body | 1 asset | **1 asset** goes to the Trash. It leaves its albums and Locations, and a restore does not put it back there. | Recycle **1 asset**? |
| Body | Several | **{n} assets** go to the Trash. They leave their albums and Locations, and a restore does not put them back there. | Recycle **{n} assets**? |
| Body | None | There is nothing to recycle. | |
| Button | 1 asset | Recycle 1 | |
| Button | Several | Recycle all {n} | |
| Button | Several, with some in External folders that stay | Recycle {n} | |

### Restore assets

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Restore assets | |
| Body | 1 asset | Restore **1 asset**? | |
| Body | Several | Restore **{n} assets**? | |
| Body | None | There is nothing to restore. | |
| Button | 1 asset | Restore 1 | |
| Button | Several | Restore all {n} | Restore all {n} assets |

### Purge assets

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Purge assets | |
| Body | 1 asset | **1 asset** is deleted permanently. Nothing brings it back. | Delete **1 asset** permanently? |
| Body | Several | **{n} assets** are deleted permanently. Nothing brings them back. | Delete **{n} assets** permanently? |
| Adds | 1 of the picked assets has left the Trash | 1 of the {picked} you picked is no longer in the Trash. | 1 of the {picked} assets is no longer in the Trash. |
| Adds | Several of the picked assets have left the Trash | {x} of the {picked} you picked are no longer in the Trash. | {x} of the {picked} assets are no longer in the Trash. |
| Body | None | There is nothing to delete. | |
| Button | 1 asset | Delete 1 permanently | |
| Button | Several | Delete all {n} permanently | |

### Remove from album

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Remove from album | |
| Body | 1 asset | **1 asset** leaves album **"{name}"**. The asset itself stays. | Remove **1 asset** from album **"{name}"**? |
| Body | Several | **{n} assets** leave album **"{name}"**. The assets themselves stay. | Remove **{n} assets** from album **"{name}"**? |
| Body | None | There is nothing to remove. | |
| Button | 1 asset | Remove 1 | |
| Button | Several | Remove all {n} | |

### Remove from location

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Remove from location | |
| Body | 1 asset | **1 asset** leaves Location **"{name}"**. The asset itself stays. | Remove **1 asset** from Location **"{name}"**? |
| Body | Several | **{n} assets** leave Location **"{name}"**. The assets themselves stay. | Remove **{n} assets** from Location **"{name}"**? |
| Body | None | There is nothing to remove. | |
| Button | 1 asset | Remove 1 | |
| Button | Several | Remove all {n} | |

### Move out of Triage

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Move out of Triage | |
| Body | 1 asset | **1 asset** leaves Triage. Nothing puts it back. | Move **1 asset** out of Triage into the Library? |
| Body | Several | **{n} assets** leave Triage. Nothing puts them back. | Move **{n} assets** out of Triage into the Library? |
| Body | None | There is nothing to move out of Triage. | |
| Button | 1 asset | Move 1 out of Triage | |
| Button | Several | Move all {n} out of Triage | |

### Shared by several Batch ops

The two exclusion sentences are in `altitude/views/includes/batch_assets.scala.html`, and the two of External folders in `BatchOp.externalStay` (`altitude/src/altitude/core/util/BatchOp.scala`). The two of External folders follow "There is nothing to move." and "There is nothing to recycle." too; the exclusion sentences do not.

| Part | When | Current | New wording |
|---|---|---|---|
| Adds | 1 asset excluded (every op but Restore, and section 2) | The 1 you excluded stays as it is. | Except for one excluded asset. |
| Adds | Several excluded (every op but Restore, and section 2) | The {x} you excluded stay as they are. | Except for {x} excluded assets. |
| Adds | 1 asset in an External folder (Move and Recycle, and Move to folder in section 2) | The 1 in an External folder stays as it is. | One asset in an External folder cannot be moved. |
| Adds | Several in External folders (the same) | The {x} in External folders stay as they are. | {x} assets in External folders cannot be moved. |
| Body | Purge or Restore, the only picked asset has left the Trash | The asset you picked is not in the Trash any more. | The asset is no longer in the Trash. |
| Body | Purge or Restore, all the picked assets have left the Trash | None of the assets you picked is in the Trash any more. | The assets are no longer in the Trash. |
| Button | Every op | Cancel | |

## 2. Choose a target and confirm

A count is stated only after Select all. With picked assets these dialogs have no body sentence.

### Move to folder (the Move to menu)

Source: `altitude/views/htmx/move_to_folder_dialog.scala.html`. The title and the message over no asset are those of Move to folder in section 1.

| Part | When | Current | New wording |
|---|---|---|---|
| Body | 1 asset | **1 asset** of these results moves to the folder you choose. | Move **1 asset** to another folder? |
| Body | Several | All **{n} assets** of these results move to the folder you choose. | Move **{n} assets** to another folder? |
| Body | Several, with some in External folders that stay | **{n} assets** of these results move to the folder you choose. | Move **{n} assets** to another folder? |
| Button | Picked assets | Move | |
| Button | After Select all, 1 asset | Move 1 | |
| Button | After Select all, several | Move all {n} | |
| Button | After Select all, several, with some in External folders that stay | Move {n} | |
| Button | | Cancel | |

### Add to album and Add to location

Source: `altitude/views/includes/added_assets.scala.html` (body, shared by the two), `altitude/views/htmx/add_to_album_dialog.scala.html`, `altitude/views/htmx/add_to_location_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | Album | Add to album | |
| Title | Location | Add to location | |
| Body | 1 asset | 1 asset of these results is added. | Add **1 asset** to album? |
| Body | Several | All {n} assets of these results are added. | Add **{n} assets** to album? |
| Body | None | There is nothing to add. | |
| Button | | Add | |
| Button | Every case but None, which has no buttons | Cancel | |

### Move to category

Source: `altitude/views/htmx/move_location_dialog.scala.html`; the title in `altitude/src/altitude/core/Const.scala` (`MOVE_LOCATION_DIALOG_TITLE`).

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Move to category | |
| Body | | Location **"{name}"** moves into the category chosen below. | Move Location **"{name}"** into the category chosen below? |
| Button | | Move | |
| Button | | Cancel | |

## 3. Other confirmation dialogs

### Purge recycle bin

Source: `altitude/views/htmx/trashbin_header.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Purge recycle bin | |
| Body | | This will PERMANENTLY delete all items in the recycle bin. | Delete all items in the recycle bin permanently? |
| Button | | Delete everything permanently | |
| Button | | Cancel | |

### Delete folder

Source: `altitude/views/htmx/delete_folder_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete folder | |
| Body | | Folder **"{name}"** is deleted with the folders in it, and their assets go to the Trash. | Delete folder **"{name}"** and the folders in it? The assets will go into the Recycle Bin. |
| Adds | 1 Watch folder | The Watch folder **{name}** sorts its files into this folder. It pauses until the folder is restored, or until an Admin gives it another destination. | |
| Adds | Several Watch folders | The Watch folders **{a}**, **{b}** sort their files into this folder. They pause until the folder is restored, or until an Admin gives them another destination. | |
| Button | | Delete | |
| Button | | Cancel | |

### Delete album

Source: `altitude/views/htmx/delete_album_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete album | |
| Body | | Album **"{name}"** is deleted. Its assets are not affected. | Delete album **"{name}"**? Its assets are not affected. |
| Button | | Delete | |
| Button | | Cancel | |

### Delete location and Delete category

Source: `altitude/views/htmx/delete_location_dialog.scala.html`. The two share the button's text.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | Location | Delete location | |
| Title | Category | Delete category | |
| Body | Location | Location **"{name}"** is deleted. Its assets are not affected. | Delete Location **"{name}"**? Its assets are not affected. |
| Body | Category | Category **"{name}"** is deleted. Its Locations move to the top level, and their assets are not affected. | Delete Category **"{name}"**? Locations in this Category will become top-level. |
| Button | Location | Delete | Delete "**{name}**" (assets stay)|
| Button | Category | Delete | Delete "**{name}**" (assets stay)|
| Button | Both | Cancel | |

### Delete account

Source: `altitude/views/htmx/delete_account_dialog.scala.html`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete {name} | |
| Body | | {name} (@{username}) is deleted for good. | Delete {name} (@{username}) permanently? |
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
| Body | | {path} is no longer scanned. Its files stay on the server, and what it imported stays in the Library and in the Import history. | Stop scanning {path}? Its files stay on the server, and what it imported stays in the Library and in the Import history. |
| Button | | Remove | |
| Button | | Cancel | |

### Delete External folder

Source: `altitude/views/htmx/delete_external_folder_dialog.scala.html`. `{date}` is when its Recovery window would end if it were deleted now, in the viewer's date format.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Delete {name} | |
| Body | No assets | It has no assets, so nothing leaves the Library. Until **{date}** you can restore it from the External folder history. | Delete **{name}**? Asset metadata can be restored from history until **{date}**. |
| Body | 1 asset | Its **1 asset** leaves the Library now. | Delete **{name}** from the Library? The actual files are unaffected. |
| Body | Several | Its **{n} assets** leave the Library now. | Delete **{name}** from the Library? The actual files are unaffected. |
| Adds | 1 asset or more | *(what goes with them, below)* | |
| Body | 1 asset | Until **{date}** you can restore it from the External folder history, and its asset comes back with it. After that the asset is purged. | Assets can be restored from history until **{date}**. Asset metadata is purged after that. |
| Body | Several | Until **{date}** you can restore it from the External folder history, and its assets come back with it. After that they are purged. | Assets can be restored from history until **{date}**. Asset metadata is purged after that.|
| Body | | Until then, no Watch folder deletes imported files while its drive is away. Purge it now in the External folder history to end that sooner. | Until then, no Watch folder can delete imported files while its drive is away. Purge it now in the External Folder History to end that sooner.|
| Body | | The files in {path} are not touched. | The files in {path} won't be affected.|
| Adds | 1 asset or more | If you add the directory again instead, they are new assets, without any of that. | |
| Adds | The same, where nothing goes with them | If you add the directory again instead, they are new assets. | |
| Button | | Delete | |
| Button | | Cancel | |
| Snackbar | No assets | {name} deleted | |
| Snackbar | 1 asset | {name} deleted, with its 1 asset | |
| Snackbar | Several | {name} deleted, with its {n} assets | |

### Remove the assets on a Removal hold

Source: `altitude/views/htmx/external_folder_removal_dialog.scala.html`; the snackbar and the notices that take its place in `ExternalFolderController` (`htmxRemoveGone`, `HOLD_IS_OVER`, `PART_IS_OVER`, `CHANGED_SINCE`), the refusals in the snackbar in `altitude/src/altitude/core/Const.scala` (`EXTERNAL_FOLDER_PAUSED`, `EXTERNAL_FOLDER_SCANNING`, `EXTERNAL_FOLDER_UNAVAILABLE`). `{date}` is when the Recovery window of an asset removed now ends, in the viewer's date format. A notice that takes its place opens the External folder dialog as it is now, with the notice over it.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | 1 asset | Remove 1 asset | |
| Title | Several | Remove {n} assets | |
| Title | Only files that are no asset's, 1 or several | Forget 1 file; Forget {n} files | |
| Body | 1 asset | Remove **1 asset** from the Library. Its file is gone from {path}. | Remove **1 asset** from the Library? Its file is gone from {path}. |
| Body | Several | Remove **{n} assets** from the Library. Their files are gone from {path}. | Remove **{n} assets** from the Library? Their files are gone from {path}. |
| Adds | 1 asset or more | *(what goes with them, below)* | |
| Body | 1 asset | It can come back as it was until **{date}**, if its file does. | |
| Body | Several | They can come back as they were until **{date}**, if their files do. | |
| Adds | 1 more file | 1 more file is gone, which is no asset's: it is forgotten. | |
| Adds | Several more files | {x} more files are gone, which are no asset's: they are forgotten. | |
| Body | Only files that are no asset's, 1 file | Forget **1 file** that is gone and is no asset's. Nothing leaves the Library. | Forget **1 file** that is gone and is no asset's? Nothing leaves the Library. |
| Body | Only files that are no asset's, several | Forget **{n} files** that are gone and are no asset's. Nothing leaves the Library. | Forget **{n} files** that are gone and are no asset's? Nothing leaves the Library. |
| Button | | *(the title)* | |
| Button | | Cancel | |
| Snackbar | 1 asset removed | 1 asset removed from {name} | |
| Snackbar | Several | {n} assets removed from {name} | |
| Snackbar, a warning | Some files stay on hold, and assets were removed | {n} assets removed from {name}: {x} files stay on hold *(and "1 asset", "1 file stays on hold")* | |
| Snackbar, a warning | Some files stay on hold, and nothing was removed | Nothing removed from {name}: {x} files stay on hold *(and "1 file stays on hold")* | |
| Snackbar | Only files that are no asset's | The files of {name} that are gone are forgotten | |
| Refused, in its place, as it opens | The hold ended meanwhile | The hold is over: nothing is left to decide on. | |
| Refused, in its place, as it opens | No file of this kind is on hold any more, but others are | This part of the hold is over. What is left to decide on is below. | |
| Refused, in its place | What is on hold changed once the confirmation was open | The files changed since you were shown them, so nothing was done. This is how it is now: look again, then decide. | |
| Refused, in the snackbar | It was paused meanwhile | The External folder is paused | |
| Refused, in the snackbar | A scan runs | The External folder is being scanned: try again when the scan is over | |
| Refused, in the snackbar | Its directory cannot be read now | The External folder is unavailable, so nothing was done: {reason} | |

### Accept the changed files on a Removal hold

Source: `altitude/views/htmx/external_folder_acceptance_dialog.scala.html`; the snackbar in `ExternalFolderController` (`htmxAcceptChanges`). The assets and the people are those that are made anew, without the copies. Its refusals are those of Remove the assets on a Removal hold, above.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | 1 file | Accept 1 changed file | |
| Title | Several | Accept {n} changed files | |
| Body | 1 asset | Make **1 asset** anew from its file, which has another picture now. What it shows today is not kept. It stays in its albums, at its Locations and with its Edit. | Make **1 asset** anew from its file, which has another picture now? What it shows today is not kept. It stays in its albums, at its Locations and with its Edit. |
| Body | Several | Make **{n} assets** anew from their files, which have other pictures now. What they show today is not kept. They stay in their albums, at their Locations and with their Edits. | Make **{n} assets** anew from their files, which have other pictures now? What they show today is not kept. They stay in their albums, at their Locations and with their Edits. |
| Body | 1 asset | Its Faces are found anew. | |
| Body | Several | Their Faces are found anew. | |
| Adds | 1 named person, 1 asset | 1 named person is on it now, and what you corrected of the Faces is lost. | |
| Adds | 1 named person, several assets | 1 named person is on them now, and what you corrected of the Faces is lost. | |
| Adds | Named people, 1 asset | {x} named people are on it now, and what you corrected of the Faces is lost. | |
| Adds | Named people, several assets | {x} named people are on them now, and what you corrected of the Faces is lost. | |
| Adds | 1 file is a copy | 1 file is a copy of another asset's now, so its asset stays as it was. | |
| Adds | Several are | {x} files are copies of other assets' now, so their assets stay as they were. | |
| Adds | Other files are gone | The files that are gone stay on hold. | |
| Button | | *(the title)* | |
| Button | | Cancel | |
| Snackbar | 1 file | 1 changed file of {name} accepted | |
| Snackbar | Several | {n} changed files of {name} accepted | |

### Purge now

From an entry of the External folder history, in History, which an External folder's ⋯ menu, the History button in the band of its dialog or "External folder history" in the root folder's ⋯ menu opens: every Recoverable asset of the entry, or one file's. Source: `altitude/views/htmx/purge_now_dialog.scala.html`; the refusals in `altitude/src/altitude/core/Const.scala` (`RECOVERABLE_GONE`, `PURGE_NOW_CHANGED`, `EXTERNAL_FOLDER_PURGED`) and `NOTHING_TO_PURGE`, and the snackbar (`htmxPurgeNow`), in `altitude/src/altitude/core/routes/web/partial/ExternalFolderController.scala`. `{date}` is shown in the viewer's date format; with several assets it is the last of their Recovery windows to end. A refusal "over the history" is said in the entry that it was asked from, over its files, and over the list only where the History no longer shows that entry.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Purge now | |
| Body | 1 asset | Purge **1 asset** now. | Purge **1 asset** now? |
| Body | Several | Purge **{n} assets** now. | Purge **{n} assets** now? |
| Adds | 1 asset, its window runs | It can come back until **{date}**, if its file does. | |
| Adds | Several, their windows run | They can come back until **{date}** at the latest, if their files do. | |
| Adds | 1 asset, its window ended | Its Recovery window ended on **{date}**, but its file could still bring it back. | |
| Adds | Several, their windows ended | Their Recovery windows ended by **{date}**, but their files could still bring them back. | |
| Adds | 1 asset or more | *(what goes with them, below)* | |
| Body | 1 asset | After this, nothing brings it back: its file in {path} is a new asset if it comes back. | |
| Body | Several | After this, nothing brings them back: their files in {path} are new assets if they come back. | |
| Button | 1 asset | Purge 1 asset now | |
| Button | Several | Purge {n} assets now | |
| Button | | Cancel | |
| Snackbar | 1 asset | 1 asset of {name} purged now | |
| Snackbar | Several | {n} assets of {name} purged now | |
| Refused, in the snackbar | Nothing of it can come back by the time the confirmation is asked for | These assets came back or were purged meanwhile, so there is nothing to purge | |
| Refused, over the history | It came back or was purged once the confirmation was open | The assets came back or were purged meanwhile, so nothing was purged: their entry shows what became of each | |
| Refused, over the history | Another asset of the entry can come back now, or one of them no more | The assets changed since they were counted, so nothing was purged: look at them again, then purge them now | |
| Refused, over the history, or in the snackbar as it opens | Its External folder was deleted and purged meanwhile | The External folder was purged already, so there is nothing left to purge or restore | |

### Purge now of a deleted External folder

From the entry of its deletion in History, opened in the root folder's ⋯ menu, or in another External folder's under "All", while it can be restored: the External folder with every Recoverable asset it has. Source: `altitude/views/htmx/purge_now_dialog.scala.html`; the refusals in `altitude/src/altitude/core/Const.scala` (`EXTERNAL_FOLDER_RESTORED`, `EXTERNAL_FOLDER_PURGED`). `{date}` is when it was deleted, in the viewer's date format.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Purge now | |
| Body | No Recoverable asset | Purge **{name}** now, deleted on **{date}**. It has no Recoverable asset. | Purge **{name}** now, deleted on **{date}**? It has no Recoverable asset. |
| Body | 1 asset | Purge **{name}** now, deleted on **{date}**, with its **1 Recoverable asset**. | Purge **{name}** now, deleted on **{date}**, with its **1 Recoverable asset**? |
| Body | Several | Purge **{name}** now, deleted on **{date}**, with its **{n} Recoverable assets**. | Purge **{name}** now, deleted on **{date}**, with its **{n} Recoverable assets**? |
| Adds | 1 asset or more | *(what goes with them, below)* | |
| Body | No Recoverable asset | After this it can no longer be restored. | |
| Body | 1 asset | After this it can no longer be restored, and nothing brings its asset back. | |
| Body | Several | After this it can no longer be restored, and nothing brings its assets back. | |
| Adds | | Once the purge is done, it holds up no Watch folder any more. | |
| Button | | Purge {name} now | |
| Button | | Cancel | |
| Snackbar | No Recoverable asset | {name} purged now, with 0 assets | |
| Snackbar | 1 asset | {name} purged now, with 1 asset | |
| Snackbar | Several | {name} purged now, with {n} assets | |
| Refused, over the history, or in the snackbar as it opens | Restored meanwhile, and maybe deleted anew | The External folder was restored after this deletion, so nothing was purged | |
| Refused, over the history, or in the snackbar as it opens | Purged meanwhile, now or by the daily job | The External folder was purged already, so there is nothing left to purge or restore | |

### Restore External folder

From the entry of its deletion in History, opened in the root folder's ⋯ menu, or in another External folder's under "All", while it can be restored. Source: `altitude/views/htmx/restore_external_folder_dialog.scala.html`; the refusals in `altitude/src/altitude/core/Const.scala` (`RECOVERY_WINDOW_ENDED`, `EXTERNAL_FOLDER_PURGED`, `EXTERNAL_FOLDER_NOT_DELETED`) and `altitude/src/altitude/core/routes/web/partial/ExternalFolderController.scala` (`FREE_THE_PATH_FIRST`, `FREE_THE_NAME_FIRST`, `RESTORE_IMPORTED_MEANWHILE`). `{date}` is in the viewer's date format: when it was deleted, then the end of its Recovery window. Under Restore each refusal ends with a period; in the snackbar it has none.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Restore {name} | |
| Body | No asset | Restore **{name}**, deleted on **{date}**. It has no assets to bring back. | Restore **{name}**, deleted on **{date}**? It has no assets to bring back. |
| Body | 1 asset | Restore **{name}**, deleted on **{date}**, with its **1 asset** and its albums, Locations, Edit and Faces. | Restore **{name}**, deleted on **{date}**, with its **1 asset** and its albums, Locations, Edit and Faces? |
| Body | Several | Restore **{name}**, deleted on **{date}**, with its **{n} assets** and their albums, Locations, Edits and Faces. | Restore **{name}**, deleted on **{date}**, with its **{n} assets** and their albums, Locations, Edits and Faces? |
| Adds | Not paused | A scan follows, which catches up with what changed in {path} meanwhile. | |
| Adds | Paused by an Admin | It comes back paused, as it was: no scan runs until it is resumed. | |
| Body | | It can be restored until **{date}**. | |
| Button | | Restore | |
| Button | | Cancel | |
| Refused, under Restore | Another holds the path | *(the words of an add's refusal of the path, as This path is the External folder "{other}", or of one inside or around another External folder or a Watch folder)*. Edit or delete the other one first, then restore this one. | |
| Refused, under Restore | Another holds the name | *(the words of an add's refusal of the name, as An External folder already has this name at this level, or Folder name already exists at this level)*. Rename or delete the other one first, then restore this one. | |
| Refused, under Restore | Both | *(the path's words)*. *(the name's words)*. Edit or delete the other one first, then restore this one. | |
| Refused, under Restore, or in the snackbar as it opens | Its window has ended | The External folder's Recovery window has ended, so it can no longer be restored. | |
| Refused, under Restore, or in the snackbar as it opens | Purged now meanwhile, its purge not done yet | The External folder was purged already, so there is nothing left to purge or restore. | |
| Refused, over the history, or in the snackbar as it opens | Purged meanwhile, now or by the daily job, its purge done | The External folder was purged already, so there is nothing left to purge or restore | |
| Refused, under Restore, or in the snackbar as it opens | Restored meanwhile | The External folder was restored already, so there is nothing to restore. | |
| Refused, under Restore | An import of a content it brings back came first | An asset with the content of one of its assets was imported meanwhile, so nothing was restored: try again. | |

Once it is restored, History comes back, read anew, and opens with what came of it (source: `altitude/views/htmx/external_history_dialog.scala.html`), and the snackbar says it too (source: `Restored` in `altitude/src/altitude/core/routes/web/partial/ExternalFolderController.scala`). Each file of an asset that stays a Recoverable asset is listed by its path, with "It stayed a Recoverable asset, as another asset has its content." from its entry in the history.

| Part | When | Current | New wording |
|---|---|---|---|
| Answer | No asset came back | **{name}** is restored, with **no assets**. | |
| Answer | 1 or several came back | **{name}** is restored, with **{n} assets**. | |
| Adds | Not paused | A scan catches up with what changed in its directory meanwhile. | |
| Adds | Paused | It is paused, as it was: no scan runs until it is resumed. | |
| Adds | 1 stays a Recoverable asset | 1 more stays a Recoverable asset, as another asset has its content now. It comes back once no other asset has its content, within its Recovery window: | |
| Adds | Several stay | {x} more stay Recoverable assets, as other assets have their contents now. Each comes back once no other asset has its content, within its Recovery window: | |
| Adds | More than are listed | and {x} more, in the entry of the Restore | |
| Snackbar | No asset came back | {name} restored, with no assets | |
| Snackbar | 1 came back | {name} restored, with 1 asset | |
| Snackbar | Several came back | {name} restored, with {n} assets | |
| Snackbar | 1 stays a Recoverable asset (`{assets}` as in the three rows above: no assets, 1 asset, {n} assets) | {name} restored, with {assets}: 1 more stays a Recoverable asset | |
| Snackbar | Several stay Recoverable assets | {name} restored, with {assets}: {x} more stay Recoverable assets | |

### What goes with the assets of an External folder

Shared by Delete External folder, Remove the assets on a Removal hold, Purge now and Purge now of a deleted External folder. Source: `altitude/views/includes/asset_work.scala.html`. Only the kinds that there are are named, in this order, the last after "and" and the others after commas: "It is edited: all of that goes with it.", "It is in an album and it is edited: all of that goes with it."

| Part | When | Current | New wording |
|---|---|---|---|
| Adds | 1 asset, every kind | It is in an album, it is at a Location, it is edited and {x} named people are on it: all of that goes with it. | |
| Adds | Several, every kind | Of them, {a} are in albums, {b} are at Locations, {c} are edited and {x} named people are on them: all of that goes with them. | |
| Kind | Several, 1 of them in albums | 1 is in an album | |
| Kind | Several, 1 of them at Locations | 1 is at a Location | |
| Kind | Several, 1 of them edited | 1 is edited | |
| Kind | 1 named person, 1 asset | 1 named person is on it | |
| Kind | 1 named person, several assets | 1 named person is on them | |
| Adds | 1 asset, nothing of the kind | It is in no album and at no Location, it is not edited, and no named person is on it. | |
| Adds | Several, nothing of the kind | None of them is in an album, at a Location or edited, and no named person is on them. | |

### Merge people

Source: `altitude/views/htmx/merge_people_modal.scala.html`. The dialog has no sentence, only the two people with an arrow between them.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Merge people | |
| Body | | *(none)* | |
| Label | Under each person | {name} ({n} instances) | |
| Button | | Merge | |
| Button | | Cancel | |

### Changes not saved (the Edit panel)

Source: `altitude/views/includes/edit_panel.scala.html`; the body is in `altitude/static/js/edit/edit-panel.js`.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | Changes not saved | |
| Body | Changes held, not yet saved | The changes to this photo are not saved yet. | Save the changes to this photo? |
| Body | A save still on its way after a second | The last change to this photo is not saved yet. | Save the last change to this photo? |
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
| Ending | After each of the four | and so is one whose content the Library already has. Unsupported and failed files stay, and so does a file that an External folder may have. | |
| Button | The switch is on | Save and delete imported files | |

## 5. What a Move and a Recycle say of External folders

These are no confirmations. They are said once the op is done, or in place of it where External assets are all that is selected. A new wording of the sentences in section 1 goes for these too.

Source: `altitude/static/js/assets/asset-actions.js` (`reportMoved`, `reportRecycled`, `leftExternal`, `reportOnlyExternal`); the refusals in `altitude/src/altitude/core/Const.scala` (`NOTHING_TO_MOVE_BUT_EXTERNAL`, `EXTERNAL_FOLDER_READ_ONLY`).

A message is its parts joined by "; ": what was done, then what was left, each that applies. Where something was left it is a warning, and where nothing was done the first part is left out. `{x}` can be a capped total after Select all, such as 10000+.

| Part | When | Current | New wording |
|---|---|---|---|
| Message | Moved, 1 asset | Asset moved to folder "{name}" | |
| Message | Moved, several | {n} assets moved to folder "{name}" | |
| Message | Moved to the root folder, 1 asset | Asset moved to the root folder | |
| Message | Moved to the root folder, several | {n} assets moved to the root folder | |
| Message | Recycled, 1 asset | Asset moved to the trash bin | |
| Message | Recycled, several | {n} assets moved to the trash bin | |
| Message, a warning | Nothing recycled, and nothing left | No assets moved to the trash bin | |
| Left | Moved, some stay in the trash as their contents are live again | {d} not moved: an asset with the same content exists | |
| Left | 1 left in an External folder | the 1 in an External folder stays as it is | |
| Left | Several left | the {x} in External folders stay as they are | |
| Message | Move, 1 External asset alone | There is nothing to move. The 1 in an External folder stays as it is. | |
| Message | Move, External assets alone | There is nothing to move. The {x} in External folders stay as they are. | |
| Message | Recycle, 1 External asset alone | There is nothing to recycle. The 1 in an External folder stays as it is. | |
| Message | Recycle, External assets alone | There is nothing to recycle. The {x} in External folders stay as they are. | |
| Refused, a warning | Move to folder with a new folder typed, every asset External: nothing moves and no folder is added | There is nothing to move: an asset of an External folder stays where its file is | |
| Refused | A move, a rename, a delete or an added folder in or into an External folder's folders, which the explorer does not offer: a race, or the API | An External folder shows a directory on the server as it is, so it cannot be changed here | |

## 6. The original of an External asset is away

Not a confirmation either: the notice over the picture in Asset detail, and the reason that the Edit panel does not open. Everybody sees the notice, so it says neither where the file is nor why it is away.

Source: `altitude/views/htmx/view_image_detail_modal.scala.html`; the reason in `altitude/src/altitude/core/Const.scala` (`ORIGINAL_UNAVAILABLE`), with a copy in `altitude/static/js/edit/edit-stage.js`.

| Part | When | Current | New wording |
|---|---|---|---|
| Notice | | The original is unavailable. This is the Library's own copy, which can be smaller. | |
| Reason | The Edit panel | The original of this asset is unavailable | |

## 7. Removed External assets beside the confirmations

What the page says of the Recovery window where nothing is confirmed. `{date}` is in the viewer's date format.

### The External folder dialog

Source: `altitude/views/htmx/external_folder_dialog.scala.html` (`holdOf`, `why`, `outcomeOf`); the reasons a file stays on hold in `altitude/src/altitude/core/Const.scala` (`Const.ExternalFolder.KEPT_UNTOLD`, `KEPT_UNREAD`, `KEPT_FOUND`, `KEPT_CLOSED`); the snackbars in `altitude/src/altitude/core/routes/web/partial/ExternalFolderController.scala`. `{date}` is when the Recovery window of an asset removed now ends, and `{days}` how long the window is.

On a Removal hold its notice says what is on hold, each sentence that applies, then why the scans ask, one paragraph for each reason, then what to do instead. `{so}` is "remove", "replace" or "remove or replace", as files are gone, have another picture, or both. `{counted}` is ", counted with {n} files that they removed within the last day" ("assets" for the originals), or nothing where they removed none.

| Part | When | Current | New wording |
|---|---|---|---|
| Notice, on a Removal hold | 1 asset's file is gone | **The file of 1 asset is gone** from the directory. | |
| Notice, on a Removal hold | Several | **The files of {n} assets are gone** from the directory. | |
| Adds | 1 file that is no asset's is gone, alone | 1 file that is no asset's is gone. | |
| Adds | Several, alone | {n} files that are no asset's are gone. | |
| Adds | 1, beside assets' files | 1 more file that is no asset's is gone too. | |
| Adds | Several, beside assets' files | {n} more files that are no asset's are gone too. | |
| Adds | 1 file has another picture | **1 file has another picture** than its asset was made from. | |
| Adds | Several | **{n} files have another picture** than their assets were made from. | |
| Adds | Always | Nothing is removed or replaced until you decide. | |
| Why | Many at once | That is many at once: the scans ask before they {so} {limit} files or more{counted}. | |
| Why | Most of the files | That is more than half of the files there were, and the scans ask before they {so} so much{counted}. | |
| Why | Most of the originals | Of the files that assets were made from, that is more than half, and the scans ask before they {so} so much{counted}. | |
| Why | The path was edited and is not proven | The path was edited, and the directory it leads to does not have all that was there before: it may be the wrong one. | |
| Why | A drive was mounted there | What was in {directory} was on another drive, which was mounted there and may be away. | |
| Why | Another drive is mounted there | Another drive is mounted at {directory} now. What was there before may still be there, hidden below it. | |
| Why | In doubt, 1 file | It cannot be told whether it was deleted: a file that is there may be the same one, or it may be in a directory that cannot be read. | |
| Why | In doubt, several | It cannot be told whether they were deleted: a file that is there may be one of them, or they may be in a directory that cannot be read. | |
| Why | 1 more file not decided yet | 1 more file has changed or is gone, and the scans do not know yet what became of it. With it that may be so much at once that they ask before they {so} any. | |
| Why | Several more | {n} more files have changed or are gone, and the scans do not know yet what became of them. With them that may be so much at once that they ask before they {so} any. | |
| Why | No longer above the limits, 1 file | The scans would not ask about this one file any more, but what is on hold waits for you. | |
| Why | No longer above the limits, several | The scans would not ask about so few files any more, but what is on hold waits for you. | |
| Why | No reason known, 1 file | It waits for your decision. | |
| Why | No reason known, several | They wait for your decision. | |
| Adds | 1 file is gone | If the file is only away, put it back: mount the drive again, or edit the path to where it is now. | |
| Adds | Several are gone | If the files are only away, put them back: mount the drive again, or edit the path to where they are now. | |
| Adds | Only changed files, 1 | To keep the asset as it is, put the old file back, or edit the path if this is the wrong directory. | |
| Adds | Only changed files, several | To keep the assets as they are, put the old files back, or edit the path if this is the wrong directory. | |
| Adds | Always | The hold then ends by itself with the next scan. | |
| Adds, on a Removal hold | 1 asset's file is gone | An asset that you remove can come back until **{date}**, if its file does. | |
| Adds, on a Removal hold | Several | Assets that you remove can come back until **{date}**, if their files do. | |
| Label, over the files | Gone | Gone | |
| Label, over the files | With another picture | Another picture | |
| Body, on a Removal hold | Paused | You can decide once it is resumed. | |
| Body, on a Removal hold | Unavailable | You can decide once its directory can be read again. | |
| Button, on a Removal hold | 1 asset's file gone | Remove 1 asset… | |
| Button, on a Removal hold | Several | Remove {n} assets… | |
| Button, on a Removal hold | Only files that are no asset's, 1 | Forget 1 file… | |
| Button, on a Removal hold | Only files that are no asset's, several | Forget {n} files… | |
| Button, on a Removal hold | 1 file with another picture | Accept 1 changed file… | |
| Button, on a Removal hold | Several | Accept {n} changed files… | |
| Answer, after a removal that left files on hold | Nothing was removed | **Nothing was removed.** | |
| Answer, after a removal that left files on hold | 1 asset was removed | **1 asset was removed.** | |
| Answer, after a removal that left files on hold | Several were | **{n} assets were removed.** | |
| Adds, after a removal that left files on hold | 1 asset was removed | It can come back until **{date}**, if its file does. | |
| Adds, after a removal that left files on hold | Several were | They can come back until **{date}**, if their files do. | |
| Adds, after a removal that left files on hold | 1 file stays | 1 file stays on hold, as it cannot be told that it is gone: | |
| Adds, after a removal that left files on hold | Several stay | {x} files stay on hold, as it cannot be told that they are gone: | |
| Why, under each file that stays | It, or a directory above it, cannot be read | It cannot be told whether it is there: it, or a directory above it, cannot be read, or is a link or an empty file now | |
| Why, under each file that stays | A file that may be it is not read yet | A file that may be it was not read yet: {path} | |
| Why, under each file that stays | Its content is elsewhere in the directory | Its content is in the directory, and its asset cannot go there: {path} | |
| Why, under each file that stays | It may have moved into a directory that cannot be read | It may have been moved into a directory that cannot be read: {path} | |
| More | More files stay than are listed | and {x} more | |
| Files, off a hold | 1 gone | gone: the next scans decide what becomes of it. An asset they remove can come back for {days} days. | |
| Files, off a hold | Several gone | gone: the next scans decide what becomes of them. Assets they remove can come back for {days} days. | |
| Snackbar | Added in the Add External folder form | External folder {name} added: its files show as they are read | |
| Snackbar | Saved in the Edit External folder form | External folder {name} saved | |
| Snackbar | Scan now, in its band or its ⋯ menu | Scanning {name} | |
| Snackbar | Pause | {name} paused | |
| Snackbar | Resume | {name} resumed | |
| Snackbar | Read again, 1 file | 1 file of {name} is read again | |
| Snackbar | Read again, several | {n} files of {name} are read again | |
| Adds, to Read again | Paused | once it is resumed | |
| Refused, in the snackbar | Scan now of one paused meanwhile | The External folder is paused | |

### The External folder history

History, opened in an External folder's ⋯ menu or by the History button in the band of its dialog, on that External folder's side, or by "External folder history" in the root folder's ⋯ menu, on the whole Library's, with no toggle. Its top filters the list as each control changes: the toggle, the Changes chips, all on as it opens, of which the last one on cannot be turned off, and the Dates, empty as it opens. Source: `altitude/views/htmx/external_history_dialog.scala.html`, its title in `altitude/src/altitude/core/Const.scala` (`EXTERNAL_HISTORY_DIALOG_TITLE`) and the chips in `ExternalHistoryGroup` (`altitude/src/altitude/core/models/ExternalHistory.scala`); the Dates field in `altitude/views/includes/date_range_field.scala.html`; the list in `altitude/views/htmx/external_history.scala.html`, an entry's files in `altitude/views/htmx/external_history_files.scala.html` and its Restore and Purge now in `altitude/views/includes/external_history_confirm.scala.html`; what a screen reader is told in `altitude/static/js/alpine/components/external-history.js`; a failed read in `altitude/static/js/common/request-failure.js`, as any failed request of the page, after which a read of the filters puts them back as the list has them.

| Part | When | Current | New wording |
|---|---|---|---|
| Title | | External folder history | |
| Toggle | The whole Library's history, deleted External folders included | All | |
| Toggle | The history of the External folder it was opened from | {name} only | |
| Label | Over the chips | Changes | |
| Chip | Assets removed as their files were gone, on a Removal hold or not | Removals | |
| Chip | A Removal hold begun or ended, changed files accepted | Removal holds | |
| Chip | A path edited, or proved right | Path edits | |
| Chip | Paused or resumed | Pauses | |
| Chip | Unavailable or available again | Availability | |
| Chip | Deleted or restored | Deletions | |
| Chip | Files that came back, with their assets or without | Returns | |
| Chip | Purged now, or at the end of a Recovery window | Purges | |
| Label | Over the date field | Dates | |
| Placeholder | No range of days | any time | |
| Body | No entry matches the filters | No entries match. | |
| Button | More entries follow | Show more | |
| Entry of a deletion | It can be restored | It can be restored until **{date}**. | |
| Entry of a deletion | Its window ended, its purge not done yet | Its Recovery window ended on {date}, so it can no longer be restored. | |
| Button | Entry of a deletion that can be restored | Restore… | |
| Button | The same, and on what can still come back of an entry, or of one file | Purge now… | |
| Said to a screen reader | After Restore or Purge now of a deletion, before the "…" | {name} | |
| Said to a screen reader | After Purge now of an entry's every Recoverable asset | all of its assets that can still come back | |
| Said to a screen reader | After Purge now of one file's | the asset of {path} | |
| Label | Before Purge now of an entry's every Recoverable asset | All of its assets that can still come back: | |
| Body | An entry with no files | No files | |
| File | A Recoverable asset within its window | Can come back until {date} | |
| File | A Recoverable asset past its window, which something holds | Can still come back | |
| Adds, under that file | Its window ended (`{why}` in the rows below) | Its Recovery window ended on {date}, {why}. | |
| Why | Its External folder is paused | but its External folder is paused: a scan after it is resumed decides | |
| Why | Its directory cannot be read | but its directory cannot be read: its drive may be away | |
| Why | On a Removal hold | but its External folder is on a Removal hold, until you decide on it | |
| Why | The edited path is not proven | but the edited path is not proven yet | |
| Why | No scan looked since | but no scan has looked since: the next one decides | |
| Why | The drive is away | but the drive that had its file is away | |
| Why | A directory that may have it cannot be read | but a directory that may have its file cannot be read | |
| Why | A file that may be it is to be read again | but a file there that may be it is to be read again | |
| Why | A new file that may be it is not read yet | but a new file there that may be it is not read yet | |
| Why | Nothing holds it | and nothing holds it any more: the next daily purge takes it | |
| Button | More files of an entry follow | Show more | |
| Said to a screen reader | A filter changed, no entry matches | No entries match | |
| Said to a screen reader | A filter changed, 1 entry shown | 1 entry | |
| Said to a screen reader | A filter changed, several shown | {n} entries | |
| Said to a screen reader | Show more added 1, and more follow | 1 more entry shown | |
| Said to a screen reader | Show more added several, and more follow | {n} more entries shown | |
| Said to a screen reader | Show more of an entry's files added 1 | 1 more file shown | |
| Said to a screen reader | Show more of an entry's files added several | {n} more files shown | |
| Snackbar | A read of the list or of an entry's files failed | Error for request to {path}. HTTP {status} | |
| Snackbar | A read got no answer (the server stopped, the connection was lost) | Error for request to {path}. No answer from the server | |
| Who | An Admin, by the account's name as it was then | by {name} | |
| Who | A scan | by a scan | |
| Who | The end of a Recovery window | by the daily purge | |

### A Watch folder's card

Under its counts, while it keeps imported files that it is to delete because a deleted External folder cannot say whether it has them. Every holder of Import reads the card, so only an Admin is told which External folder it is. Source: `altitude/views/htmx/watch_folders.scala.html`. `{date}` is when the deleted External folder's Recovery window ends.

| Part | When | Current | New wording |
|---|---|---|---|
| Line, an Admin's | It can be restored | The deleted External folder "{name}" holds up their deletion until {date}, unless you purge it now in the External folder history. | |
| Line, an Admin's | It can be restored, of another Library | The deleted External folder "{name}" of the Library "{library}" holds up their deletion until {date}, unless you purge it now in that Library's External folder history. | |
| Line, an Admin's | It was purged now, or its window has ended | The deleted External folder "{name}" holds up their deletion until its purge is done. | |
| Line, an Admin's | The same, of another Library | The deleted External folder "{name}" of the Library "{library}" holds up their deletion until its purge is done. | |
| Line, anybody else's | 1 can be restored | A deleted External folder holds up their deletion until {date}, unless an Admin purges it now. | |
| Line, anybody else's | Several, one of them can be restored (`{date}` is the last) | Deleted External folders hold up their deletion until {date}, unless an Admin purges them now. | |
| Line, anybody else's | 1, purged now or its window ended | A deleted External folder holds up their deletion until its purge is done. | |
| Line, anybody else's | Several, all of them so | Deleted External folders hold up their deletion until their purges are done. | |
| Counts, after "{n} imported" | It deletes imported files | deletes imported files | |
| Counts, after "{n} imported" | It keeps them while deleted External folders hold up their deletion | keeps imported files while an External folder may have them | |

### A Watch folder's path at a deleted External folder's directory

The error under the path in the Watch folder dialog, which only an Admin sees. Source: `altitude/src/altitude/core/Const.scala` (`EXTERNAL_PATH_DELETED_SAME`, `_INSIDE`, `_CONTAINS`, then `EXTERNAL_PATH_RESTORABLE` or `EXTERNAL_PATH_BEING_PURGED`); the server writes `{date}` as the instant the Recovery window ends, which the dialog shows as a day (`altitude/views/includes/error_words.scala.html`). ` of the Library "{library}"` follows the name or the path where the External folder is another Library's.

| Part | When | Current | New wording |
|---|---|---|---|
| Error | The path is its directory | This path is the deleted External folder "{name}" | |
| Error | The path is inside it | This path is inside the deleted External folder "{name}" ({path}) | |
| Error | It is inside the path | The deleted External folder "{name}" ({path}) is inside this path | |
| Adds | It can be restored | . It can be restored until {date}: purge it now in the External folder history to use this path sooner | |
| Adds | It was purged now, or its window has ended | . It is being purged: try again in a while | |

## 8. Names and paths refused, and what an added folder says

Errors under a field of a dialog, and the answer of a folder added. Source: `altitude/src/altitude/core/Const.scala` (`Msg.Err`); the adoption in `altitude/static/js/listeners/folders.js` (`adoptionMessage`).

### A folder's name

Under the name in Add folder, Rename folder, the new folder of Move to folder, and the Add and Edit External folder forms.

| Part | When | Current | New wording |
|---|---|---|---|
| Error | An External folder has the name at that level, which the tree a move's folder is chosen from does not list | An External folder already has this name at this level | |
| Error | Add folder: two of the names typed are the same | This name is already in the list | |
| Snackbar | The folder added, or a move's new folder, took a Triaged folder of that name into Browse | Triaged folder "{name}" already existed and is now in Browse | |
| Snackbar | The same, several | Triaged folders "{a}", "{b}" and "{c}" already existed and are now in Browse | |

### A path on the server

Under the path in the Watch folder dialog and the Add and Edit External folder forms. ` of the Library "{library}"` follows the name or the path where the other is another Library's (`SERVER_PATH_OTHER_LIBRARY`). A deleted External folder's are in section 7.

| Part | When | Current | New wording |
|---|---|---|---|
| Error | The path is an External folder's directory | This path is the External folder "{name}" | |
| Error | The path is inside one | This path is inside the External folder "{name}" ({path}) | |
| Error | One is inside the path | The External folder "{name}" ({path}) is inside this path | |
| Error | The path is a Watch folder's | This path is the Watch folder "{name}" | |
| Error | The path is inside one | This path is inside the Watch folder "{name}" ({path}) | |
| Error | One is inside the path | The Watch folder "{name}" ({path}) is inside this path | |
| Error | The path overlaps the app's own directories | This path overlaps a directory where the app keeps its own files | |

## 9. A request that fails

Any dialog's request, as any of the page's, where the server answers no words of its own: a refusal with words (a 409) is said in them, as a warning. Source: `altitude/static/js/common/request-failure.js` (`reportFailure`).

| Part | When | Current | New wording |
|---|---|---|---|
| Snackbar | The server answered an error | Error for request to {path}. HTTP {status} | |
| Snackbar | No answer came: the server stopped, or the connection was lost | Error for request to {path}. No answer from the server | |
