# Keyboard shortcuts

The list that users read is the Keyboard shortcuts tab of User Preferences, written in
`altitude/views/preferences.scala.html`: change it there with the key.

## Where the keys are handled

- `altitude/static/js/global.js`: `Esc`, Select all, Asset detail and the Edit panel's letter keys
- `altitude/static/js/alpine/components/curation.js` and `curation-input.js`: Curation. More detail is in
  [docs/curation-batch-detection.md](docs/curation-batch-detection.md)
- `altitude/static/js/search-results/selection.js` and `box-selection.js`: clicks and drags on the results grid
- The control's own component or module: everything that needs focus
- The vendored media-chrome, Flatpickr and Leaflet in `altitude/static/js/lib/`: the video player, the calendar and the maps
