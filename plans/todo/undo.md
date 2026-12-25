# Undo for changes to the Library

## In plain words

You drop 40 photos on the wrong folder. The message in the corner says "40 assets moved to folder “Pets”", now with an
**Undo** button. Press it, or Ctrl/Cmd+Z, and the photos go back where they came from. Once the message is gone, so is the
chance.

It works like a coat check. As the server moves the photos, it notes where each one was and hands the page a ticket. Undo
gives the ticket back.

```
You make a change ──► Server does it, and notes how things were
                             │
                             ▼
             Message: "40 assets moved…"  [Undo]
                │                           │
         message goes away            you press Undo
                │                           │
                ▼                           ▼
        the change stays        Is each photo still where
                                 the change left it?
                                  │                │
                                 yes               no
                                  │                │
                                  ▼                ▼
                             it goes back     it stays, and the
                                              message says so
```

| If, before you press Undo… | Then |
|---|---|
| Someone moved 5 of the photos on | The other 35 go back |
| The old folder was deleted | It comes back too |
| Your move created the new folder | It goes away, if it is empty |
| You made two more changes | The button is for the last one. The others are in the "+2" list |
| The server restarted | Undo is no longer available |

## Goals

- Let a user take back a change they just made by accident, from the message that reports it.
- Cover the operations that are easy to trigger and hard to repair by hand: a drop on the wrong folder is the first.
- The chance to undo lasts as long as the message. There is no history to browse.

The word **Undo** is in the glossary (`CONTEXT.md`). It is not the Edit panel's Undo or Curation's.

## What can be undone

| Operation | What Undo does |
|---|---|
| Move to folder, by a drop or the dialog | Each asset goes back to the folder it was in, or to none. Those moved out of the Trash go back to the Trash |
| Move to Trash | The assets this recycle took are restored |
| Add to album, add to Location | Removes only the assets that this add put there |
| Remove from album, remove from Location | Adds them back |
| Delete album, Location or Category | Comes back with its assets, a Location with its pin and Category, a Category with its Locations |
| Move a folder | Goes back under its former parent |
| Delete folder | Comes back with its subfolders, the empty ones too, and the assets that the delete recycled |
| Sort out of Triage | The assets go back to Triage, to their Sequences and to their folder or none |
| Shift Created Date | Each asset gets its former date back |

All of them work on picked assets and after Select all.

**Out of scope:** a list of recent changes; Merge people; Purge and Empty Trash; renames, Stack, Unstack and Restore; the
sort of all of Triage as its Setting is turned off; Redo. Confirmation dialogs stay as they are.

## Decisions

1. **Your own changes only.** The server takes an Undo from the account that made the change, in the same Library, and
   only while that account still holds the Permission the change took.
2. **Only what is still as the change left it goes back.** The rest stays, and the message says how many. So changes can be
   undone in any order.
3. **A former folder that is gone comes back**, as restoring an asset brings its folder back. Where its name has been
   taken, it returns as "Trip (2)". The same goes for a deleted album or Location.
4. **A folder or album that the change created goes too, if it is empty.** A deleted folder that the move brought back is
   deleted again on the same condition.
5. **The snackbar shows the newest message first**, as its list already does. An error still goes ahead of the others.
6. **Undo works once**, and a second press finds it no longer available. After it, the page stays on the same view.
7. **Ctrl/Cmd+Z presses the Undo on show**, and the shortcut is in the User Preferences list, where it can be changed.
8. **A folder or Location goes back to Triage only when it may** (next section).
9. **The record is in the server's memory, not in the database.** Altitude is one process, and a table would add a row for
   every asset of a large move, useless seconds later. The server keeps an account's last three changes in a Library, as
   many as the snackbar holds, for an hour at most, since a message's time stops in a hidden tab. A restart forgets them.

### When a folder or Location goes back to Triage

A sort takes the folders and the Locations of its assets into Browse, and a move of something sorted into a Triaged folder
takes that folder. Undo makes one triaged again only if all of these hold:

- This change is what took it into Browse.
- It holds nothing sorted, live or in the Trash. For a Location, that includes the memberships kept aside
  (`recoverable_membership`). Otherwise a later restore would put a sorted asset in it.
- No folder of Browse is below it, and no Location of Browse is in the Category. So the deepest go first.
- No Watch folder and no Import in progress sorts into it.

Otherwise it stays in Browse. The assets go back all the same, since a folder of Browse may hold triaged assets. Albums
have no triage state.

## Tasks

Each group can be reviewed and merged on its own, in this order. A group updates the guides and
`docs/ui/user-facing-messages.md` for what it changes.

### A. The snackbar

1. **Show the newest message first.** `shown` in `js/common/snackbar.js` takes the newest message that is not an error. An
   interrupted one keeps the time it has left, as it does today behind an error. *Why:* with several Undos waiting, the
   button on show has to be the one for the last change.
2. **Keep equal messages that carry an action apart.** Today the second "Asset moved to folder “Trip”" replaces the first,
   with its Undo. *Why:* dropping photos one by one on a folder would leave only the last one to undo.

### B. The server's Undo, with Move to folder and Move to Trash

3. **Add `UndoService` and its record of a change** (a model with a case per operation, its IDs grouped by former folder).
   `remember` answers the ID of an Undo, and `undo` takes it once and runs the reverse. It names what it needs in its
   constructor. *Why:* one home for who may undo, how long, and what is left out. Curation keeps its sealed `UndoSigner`,
   which outlives a restart.
4. **Add the route `POST /api/undo/r/:repoId`.** It takes the ID, and then checks the change's Permission and Feature, as
   `BatchController.confirmDialog` does for an op. It answers the kind of change, how many came back and how many were
   left. It gets its row in `RouteTableTests`.
5. **Record a move.** `MoveResult` says where each asset was, which were in the Trash, their Stacks, and a folder that was
   created or brought back. Undo locks as a move does, keeps the assets still in the destination, and writes each row once.
6. **Record a recycle.** `RecycleResult` has the IDs and the stamp already. Undo restores those that still carry the stamp,
   by the test that `CurationService.reopen` makes, moved to where both can use it.
7. **Answer with the Undo.** The asset API and `BatchController` add its ID (`undo`) to what they answer. An ID fits the
   success detail's header, where a list of assets does not. A change that did nothing has none.

### C. The page's Undo

8. **Add `js/assets/undo.js`.** It makes the message's action from an `undo` ID: one request, then a message of what came
   back or was left, `afterChange({ came: true })`, and a reload of the explorer's lists. A failure is an error message. An
   Undo still out after a second says "Undoing…", since one of a whole search can take a while.
9. **Pass it to the messages.** `reportDone` and `reportWithLeft` in `js/assets/asset-actions.js` hand the action on, for
   picked assets and for a dialog's success detail. A warning can carry one already.
10. **Add the shortcut.** `undo-change`, "Undoes the last change while its message shows", `mod z`, on the Results grid
    screen of `models/Shortcuts.scala`, which puts it in the User Preferences list. With it go its ID in
    `js/common/shortcuts.js`, its key in `js/global.js`, its mention in `docs/guide.draft.md`, and a hint with the live keys on the
    Undo button.
    - It runs an action that is marked as an Undo, never another such as "Open". The Undo of "Not the same person" is
      marked too.
    - It leaves the key alone in a text field, while a dialog, Asset detail or Curation is open, and with no Undo on show.
      A held key counts once.
    - The Edit panel's Undo keeps `mod z`: the two screens are never live at once.

### D. Albums and Locations

11. **Record adds and removals.** `MembershipDao` answers which assets were added or removed, not only how many. An add that
    created its album records that. *Why:* an add skips those already in the album, which its Undo must not take out.
12. **Record the delete of an album, a Location or a Category**: its row, its assets, those kept aside for assets in the
    Trash, and the Locations that a Category's delete moved to the top level. Undo adds it with the same ID.
13. **Offer Undo in the messages of the two deletes** (`js/listeners/albums.js`, `locations.js`).

### E. Folders

14. **Record a folder's move** and undo it through `FolderService.move`, if it is still where the move put it.
15. **Record a folder's delete**: the folders that this delete put in the Trash, and its recycle. Undo restores the folders
    from the top down, then the assets by their stamp. An empty folder that the daily sweep has deleted meanwhile is left out.
16. **Offer Undo in both messages** (`js/listeners/folders.js`), and have the drag's message say where the folder was.

### F. Sort, and the way back to Triage

17. **Have `enterBrowse` answer which rows it took into Browse**, for folders and for Locations, in place of how many.
18. **Add the way back to Triage** to `FolderService` and `LocationService`, with the check above. Moves (tasks 5 and 14) use
    it too. For Locations it locks the row `FOR UPDATE` before the check. *Why:* `FOR NO KEY UPDATE`, which an entry into
    Browse takes, lets a new membership through.
19. **Read the flag of a Location or a Category after the write that fills it**, not before: `LocationService.addAssets`,
    `moveToCategory` and `addOrAdoptLocation`. *Why:* the code relies on the flag only ever being cleared. An Undo that
    commits between the read and the write would leave something of Browse in a triaged row. Every writer of a folder has
    the tree's turn, so folders need no such change.
20. **Record a sort**: each asset's Sequence, whether it had a folder, and its Stack. Undo takes `lockSequences` before the
    tree's turn. An asset goes back into a Sequence only where it would not be alone, by Curation's rule (`stampsOf`), which
    both then share. With Triage off, Undo is refused. As it writes triage flags, it also calls
    `TriageService.endTriageIfOffAfterCommit`, for a switch that is turned off meanwhile.
21. **Update the guides that say the flag goes one way**: `docs/organizing.md` (**Do**, **Entering Browse**),
    `docs/library-operations.md` (**Sorting out of Triage**) and the comments that repeat it. The glossary is done.

### G. Date shift

22. **Record each asset's former date and whether it was shifted before.** Undo writes both back where the date is still the
    shifted one. *Why:* subtracting the shift would also move a date that somebody has corrected since, and an External
    asset would go on ignoring its file's date.

## Tests

**`UndoServiceTests`** (new, SQLite and PostgreSQL). Each group adds its operations to the tables.

1. Undo restores the Library to how it was, for every operation: folders, albums, Locations, Sequences, Stacks and dates.
2. What has changed since is left alone and counted: moved on, put in the Trash, date edited, removed from the album.
3. A folder or Location goes back to Triage only when it may, with a case for each condition. One case has three Triaged
   folders inside each other: with something sorted in the middle one since, the lowest goes back and the two above stay.
4. What is in the way: a folder deleted since, a name taken since, a created folder or album that is no longer empty.
5. An Undo works once and for its owner alone: a second press, another account, another Library, a fourth newer change and
   an expired one are refused.

**`LocationServiceTests`** (one added, two threads on PostgreSQL)

6. The Undo of a sort that meets another write never leaves something of Browse in a triaged row. The cases: a sorted asset
   is added to the Location, a Location of Browse is moved into the Category, and one is added in the Category.

**`LibraryServiceTests`** (one added)

7. The Undo of a sort is refused with Triage off, and one that is under way as Triage is turned off leaves nothing in Triage.

**`SequenceServiceTests`** (two added)

8. The Undo of a sort and an import's Sequence assignment both commit, whichever comes first (two threads on PostgreSQL).
9. A sorted photo goes back into its Sequence where another frame of it is left or comes back too, and into none where it
   would be alone.

**`UndoControllerTests`** (new)

10. A move, its answer and its Undo over HTTP, for picked assets and after Select all.
11. Refusals: the Permission lost since, a malformed request, an Undo that is no longer available.

**JS**

12. `snackbar.test.mjs`: the newest message shows first, and the one it interrupted then gets the rest of its time. Two equal
   messages with an Undo are both kept. These replace the tests of the order and of the replacement.
13. `undo.test.mjs` (new): one press sends one request, reports what came back or was left, and refreshes the page. A
    failure says so.
14. `undo.test.mjs`: the shortcut presses only an Undo on show. It does nothing in a text field, with a dialog open, with no
    Undo showing, or on an "Open".

Drags, the messages' look and the User Preferences list are checked in the browser.
