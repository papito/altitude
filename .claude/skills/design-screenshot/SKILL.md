---
name: design-screenshot
description: Take or change a PNG screenshot of the app from a description of what to show. Writes the scene's prose, then its script on the shared helpers, and builds it in both themes.
argument-hint: "<what to show>"
---

# Design a screenshot

A screenshot's scene is a prose file and the script written from it, in `scripts/guide-figures/screenshots/`. Read
`scripts/guide-figures/README.md` first. `library-overview` is the model for both files.

## 1. Settle what it shows

From the request, work out the page or dialog, its state, the part of the window and the window's size. Check that the app
does it: read the guide in `docs/ui/` for that part of the page, and the code. Ask the user only what the request and the app
leave open.

## 2. Write the prose

Write `screenshots/<name>.md`: the title as a heading, the description as a paragraph, then `Shows`, `Steps` and `Checks`.

- Call the assets photos. For everything else, use the terms of `CONTEXT.md`.
- Use only the folders, Locations and albums in `scripts/guide-figures/example-library.mjs`.
- Say enough that the script can be rewritten from the prose alone.

## 3. Write the script

Write `screenshots/<name>.mjs`. It exports `proseHash`, `play(stage)` and, if needed, `view`, `viewport` and `look`. `play` brings
the page into its state and, for a part of the window, sets `stage.clip`, as helpers such as `showGrid` do. Check what the
picture claims with `expect`. Step 3 of the `design-guide-scene` skill has the rules for `helpers.mjs`.

Then run `make test-js`: it gives the hash to set as `proseHash`.

## 4. Build and review

Run `make screenshots SCENE=<name>`, look at both pictures and send them to the user. If one is not as intended, change the
prose first.

- The app loads a photo only once its middle is in view. The build refuses a picture that shows a photo not yet loaded: change
  the window's height or the clip.
- The browser loads nothing from outside, so a map has no tiles.
- Shortcut keys appear as a new account's defaults.
