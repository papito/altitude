# Keyboard shortcuts

Single-letter keys work while no text field has focus. "Ctrl/Cmd" means either key on any platform, but on a Mac use Cmd
for clicks and drags, since Ctrl+click opens the browser's context menu.

## By screen

| Shortcut | Screen | What it does |
|---|---|---|
| `Esc` | Everywhere | Closes one open thing per press: a menu, the advanced search panel, a dialog or the map's pin panel. With nothing open, cancels a person's rename |
| `Ctrl/Cmd`+`A` | Results grid | Select all. Pressed again, puts back any excluded assets |
| `Shift`+click | Results grid | Selects or deselects the asset without opening it. After Select all, puts back an excluded asset; on any other, ends Select all and leaves the rest of the loaded assets selected |
| `Shift`+`Ctrl/Cmd`+click | Results grid | After Select all, excludes the asset or puts it back. Otherwise the same as `Shift`+click |
| `Shift`+drag | Results grid | Adds the assets in the box to the selection. After Select all, puts back the excluded ones in it |
| `Shift`+`Ctrl/Cmd`+drag | Results grid | After Select all, excludes the assets in the box. Otherwise the same as `Shift`+drag |
| `Esc` | Results grid, while dragging a box | Cancels the box |
| `←` / `→` | Asset detail | Previous / next asset |
| `Space` | Asset detail | Plays or pauses a video |
| `M` | Asset detail | Opens or closes the Detail panel |
| `P` | Asset detail | Shows or hides the Face highlights |
| `F` | Asset detail | Enters or leaves fullscreen |
| `\` (hold) | Asset detail, edited asset | Shows the original until released |
| `E` | Asset detail | Opens or closes the Edit panel. Needs the Edit images permission |
| `Esc` | Asset detail | One step per press: leaves fullscreen, clears the selected face, closes Asset detail |
| `C` | Edit panel | Opens or closes the Crop tool |
| `Ctrl/Cmd`+`Z` | Edit panel | Undo |
| `Ctrl/Cmd`+`Shift`+`Z`, `Ctrl`+`Y` | Edit panel | Redo |
| `Enter` | Edit panel, with unsaved changes | Done: saves them, unless focus is on a button or a link |
| `Esc` | Edit panel | The first that applies: turns off the Level tool, asks about unsaved changes, closes the Crop tool |
| `O` | Crop tool | Next crop guide |
| `X` | Crop tool | Swaps the aspect's orientation |
| `←` `→` `↑` `↓` | Crop tool, crop focused | Moves the crop by 1 pixel, or 10 with `Shift` |
| `←` `↑` / `→` `↓` | Curation | Focuses the previous / next frame |
| `1` / `2` | Curation | Keeps the left / right frame, or takes that back |
| `Shift`+`1` / `Shift`+`2` | Curation | Recycles the left / right frame |
| `Space` | Curation | Pins the focused frame and moves to the next |
| `Enter` | Curation | Resolves the set: keeps the chosen frames and recycles the rest |
| `A` | Curation | Keep all |
| `R` | Curation | Recycles the focused frame's Bundle, except frames chosen to keep |
| `H` | Curation | Shows or hides the Histogram |
| `L` | Curation | Shows or hides the Loupe |
| `+` or `=` / `-` | Curation, Loupe showing | Raises / lowers the Loupe's level |
| `Z` | Curation | Undoes the last action |
| `N` / `P` | Curation, opened on the queue | Next / previous open Sequence |
| `Q` | Curation, opened on the queue | Shows or hides the Sequence rail |
| `↑` `↓` `Home` `End` | Curation, Sequence rail focused | Moves through its rows |
| `Esc` | Curation | Closes Curation |

## On a focused control

| Shortcut | Where | What it does |
|---|---|---|
| `↑` `↓` `Home` `End` | Any menu | Moves through the options |
| `Enter` or `Space` | Any menu | Picks the option |
| Arrow keys | Divider of the explorer, Detail panel or Edit panel | Resizes the panel by 1%, or 5% with `Shift` |
| `Home` / `End` / `Enter` | The same dividers | Smallest / largest / default size |
| `Enter` / `Shift`+`Enter` | Advanced search, Describe | Searches / starts a new line |
| `↑` `↓`, `Enter`, `Esc` | Advanced search filters, People field in the Detail panel | Moves through the suggestions, picks one, closes the list |
| `Backspace` in an empty field | Advanced search filters | Removes the last chip |
| `Enter` / `Esc` | Advanced search, date field | Opens / closes the calendar |
| Arrow keys | Advanced search, calendar | Moves by a day or a week |
| `Ctrl`+`←` `→` / `Ctrl`+`↑` `↓` | Advanced search, calendar | Changes the month / the year |
| `↓` / `↑` | Move to folder, filter box | Goes to the first match / the latest Recent destination |
| `Enter` or `Space` | Move to folder, on a folder | Chooses it. `Enter` on the chosen folder moves the assets |
| `Enter` | Location editor, place search | Searches for the place |
| `←` `→` `Home` `End` | Edit panel, tabs | Switches the tab |
| `Enter` / `Esc` | Edit panel, a slider's number field | Applies the value / puts the old one back |
| Arrow keys | Edit panel, tone curve | Moves the point by 0.01, or 0.05 with `Shift` |
| `[` / `]` | Edit panel, tone curve | Selects the previous / next point |
| `+` or `Insert` | Edit panel, tone curve | Adds a point |
| `Delete` or `Backspace` | Edit panel, tone curve | Removes the point |
| `←` / `→` | Before/after divider | Moves it by 5% |
| `Space` or `K` | Video player | Plays or pauses |
| `J` / `L` | Video player | Back / forward 10 seconds |
| `↑` / `↓` | Video player | Volume up / down |
| `<` / `>` | Video player | Slower / faster |
| `P` | Video player | Picture-in-picture, and the Face highlights as everywhere in Asset detail |
| `?` | Video player | Opens the player's own list of shortcuts |
| Arrow keys | Map view, Location editor's map | Pans, three times as far with `Shift` |
| `+` / `-` | Map view, Location editor's map | Zooms in / out, three levels with `Shift` |

## Where the keys are handled

- `altitude/static/js/global.js`: `Esc`, Select all, Asset detail and the Edit panel's letter keys
- `altitude/static/js/alpine/components/curation.js` and `curation-input.js`: Curation. More detail is in
  [docs/curation-batch-detection.md](docs/curation-batch-detection.md)
- `altitude/static/js/search-results/selection.js` and `box-selection.js`: clicks and drags on the results grid
- The control's own component or module: everything that needs focus
- The vendored media-chrome, Flatpickr and Leaflet in `altitude/static/js/lib/`: the video player, the calendar and the maps
