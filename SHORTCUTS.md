# Keyboard shortcuts

The list that users read is the Keyboard shortcuts tab of User Preferences (`altitude/views/htmx/shortcut_list.scala.html`).
Each account can change the keys of most shortcuts for itself.

## The registry

`altitude/src/altitude/core/models/Shortcuts.scala` holds every shortcut of the "By screen" list: its ID, its screen, its
words and its default keys. A changeable one is a `Shortcut`, a fixed one (Esc, the grid's mouse gestures, the arrows of
the Crop tool and of Curation, the Sequence rail's Home and End, Enter in the Edit panel) a `FixedShortcut`. The list,
the key handlers and every hint of a key read it, so a new shortcut or new words go there. The table "On a focused
control" is the template's own, and none of its keys can change.

- Keys are written as their parts joined by a space, modifiers first in the order `mod` (Ctrl or Cmd), `alt`, `shift`,
  then the key as `KeyboardEvent.key` names it, lowercased: `mod shift z`, `arrowleft`, `space`, `+`. A symbol that
  Shift types is the symbol with no `shift`; a letter or a digit with Shift keeps it.
- Keys are taken where two shortcuts are live at once: on the same screen, or on a screen inside it (the Edit panel is
  inside Asset detail, the Crop tool inside the Edit panel). Everywhere is inside every screen. A change to keys
  another shortcut has swaps the two; one to a fixed shortcut's keys, or a swap that would collide in turn, is refused.
- An alias (Ctrl/Cmd+Y for Redo, = for the Loupe's +) works only while its shortcut has its default. It comes back
  with the default, so while another shortcut has it, the default counts as taken.
- The video player's keys (Space, K, J, L, ↑, ↓, <, >, ?) are its own while it has the focus, so no shortcut takes them;
  P also shows the Face highlights there.

## Where the keys are stored and read

- An account's changes are the `shortcuts` column of `account`, JSON of ID to keys, the defaults left out. Reading drops
  what no longer fits the registry (`ShortcutKeys.parse`). `ShortcutService` writes it.
- A page gets the account's keys as JSON in `#shortcutKeys` (`html_common`), and the server writes the hints
  (`ShortcutHints`). A guide figure's hint names a shortcut by its ID, and the server writes it the same way
  ([scripts/guide-figures/README.md](scripts/guide-figures/README.md)).
- `altitude/static/js/common/shortcut-keys.js` reads a press as keys (`keysOf`), by the letter's place where Alt or a
  layout of another script changes it, and by the digit's where Shift does. `common/shortcuts.js` matches a press to
  the account's shortcuts (`pressedShortcut`).

## Where the keys are handled

- `altitude/static/js/global.js`: `Esc`, Select all, the Undo of a message, Asset detail, the Edit panel and the Crop tool
- `altitude/static/js/alpine/components/curation.js`: Curation. More detail is in
  [docs/curation-batch-detection.md](docs/curation-batch-detection.md)
- `altitude/static/js/search-results/selection.js` and `box-selection.js`: clicks and drags on the results grid
- The control's own component or module: everything that needs focus
- The vendored media-chrome, Flatpickr and Leaflet in `altitude/static/js/lib/`: the video player, the calendar and the maps
