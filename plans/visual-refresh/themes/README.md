# Saved themes

Five looks from the visual review, kept to try later: Blueprint (10), Aurora (12), Graphite (1), Darkroom (2) and
Contact sheet (3). The report with their screenshots is `../report.html`.

## Try one

Each file is a stylesheet to lay over the running app. It changes nothing in the app.

```sh
node plans/visual-refresh/themes/try.mjs 12-aurora.css
```

This opens a Chromium window on `http://localhost:8080/` with the theme on every page. Close the window to stop. It
needs `make watch` running and the Playwright that `make guide-figures` installs. Switch the app to its dark theme
first: all five are dark only.

## What a file holds

- The first rule sets the theme colors (`--theme-*`) and, in some, the radii. These are the values to put in the dark
  half of the `light-dark()` pairs in `altitude/static/css/core.css`.
- The rules after it are the theme's own structure: nav, tabs, cells, panels.

The files are written for the app as it is after the Thin air change (borderless cells, grouped nav, captions without
labels). On an older checkout, load `../css/base.css` before the theme.

## To make one the real theme

1. Design a light counterpart: every theme color needs a `light-dark(light, dark)` pair.
2. Move the colors into `core.css` and run `make check`, which tests contrast.
3. Rewrite the structural rules with tokens. They use literal colors and sizes that Stylelint refuses.
4. Measure the Triage TODO badges again (`css/includes/search_results.css` says how) and the nav breakpoints.
5. Run `make guide-figures`.

## Known conflicts with status colors

| Theme | Conflict |
|---|---|
| Blueprint | A saturated blue page shifts how photos look. Test Curation and the Edit panel before committing. |
| Aurora | Mint is near the success green. Blur behind large panels costs scroll performance. |
| Graphite | None found. |
| Darkroom | Amber is near the warning color (Trash). Move the warning hue toward red-orange. |
| Contact sheet | Red selection is near the error color. Mono captions fit fewer letters. |
