---
name: design-guide-scene
description: Design or change a scene for the user guide's animated figures. Writes the scene's prose, then its script on the shared helpers, and builds the figure.
argument-hint: "<what the figure should show>"
---

# Design a guide scene

A scene is a prose file and the script written from it, in `scripts/guide-figures/scenes/`. Read
`scripts/guide-figures/README.md` first. `select-drag` is the model for both files. `makeFigure` in `build.mjs` shows what a
script can export, and the `Stage` class in `stage.mjs` what `play` can use.

## 1. Settle what the figure shows

From the request, work out the gesture, the part of the page, and any shortcut that replaces or complements the gesture. Then
check that the app does it: read `SHORTCUTS.md`, the guide in `docs/ui/` for that part of the page, and the code. Ask the user
only what the request and the app leave open.

## 2. Write the prose

Write `scenes/<name>.md` with the sections of `select-drag.md`; `Hint` is optional.

- Call the assets photos, as the guide's reader does. For everything else, use the terms of `CONTEXT.md`.
- Use only the folders, Locations and albums in `scripts/guide-figures/example-library.mjs`.
- Give exact positions and durations, so that the script can be rewritten from the prose alone.
- Explain any step whose reason is not obvious, such as where the pointer has to start.
- Write one check for each thing the figure or its hint claims about the app.
- If there is a hint, keep what matters clear of the figure's bottom 80 pixels.
- In `Hint`, name a shortcut that an account can change by what it does ("the Select all shortcut"), never by its keys.
  Write fixed keys, such as Shift + Click, as keys.
- Keep app text that names a key out of the figure: the reader may have changed the key.

Show the user the prose and get their go-ahead before you write the script.

## 3. Write the script

Write `scenes/<name>.mjs` from the prose. It does what the prose says and nothing else. In the hint, name a shortcut that an
account can change by its ID in braces, such as `{select-all}` (`Shortcuts.scala`), never by its keys.

`scripts/guide-figures/helpers.mjs` holds what scenes share. Maintain it:

- Read it before you write a function, and use what is there.
- Put the app's selectors in helpers, never in a scene, so that a rename in the app is fixed in one place.
- When a second scene needs something, move it into `helpers.mjs` and change the first scene to use it. What only one scene
  needs stays in that scene: the geometry of its gesture, its checks.
- Change what a helper does only if every scene that uses it needs the change. Then rebuild those scenes: `git status` must
  show no changed figure unless its prose changed too.
- A helper takes the `stage` if it moves the pointer, the clock or the clip, and the `page` otherwise. It has a one-line doc
  comment.

Then run `make test-js`: it gives the hash to set as `proseHash`.

## 4. Build and review

Run `make guide-figures SCENE=<name>`. Then look at the pictures in `out/guide-figures/review/`, in both themes: the figure at
eight moments of its loop, and each captured state as shown by the page and by the figure. If the figure is not as intended,
change the prose first. The pictures do not show the hint: look at it in `preview.html`.

Send the user the pictures of both themes.

## Changing a scene

Change the prose, then the script to match; update `proseHash` and rebuild.
