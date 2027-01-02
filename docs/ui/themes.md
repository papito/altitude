# Themes, design tokens and the style guide

Only what the code, its comments and Stylelint do not show. The CSS rules are in **Do** of
[views/AGENTS.md](../../altitude/views/AGENTS.md).

## Do

- `scripts/checks/contrast.test.mjs` checks only the pairs it lists. Measure any other text and surface yourself: at
  least 4.5:1, in every theme.
- Measure the TODO badges again (`css/includes/search_results.css`) after a change to `--theme-secondary`,
  `--theme-neutral-2` or `--cell-background` too: the comments in `core.css` name only the other colors.
- Light and Default dark are the two halves of each `light-dark()` in `core.css`. Every other theme is dark: one
  `:root[data-theme="<name>"]` block in `css/themes/<name>.css`, over Default dark. Write its colors as plain hex
  values: the contrast check skips any other value and measures Default dark's instead.
- Keep `js/theme-boot.js` in step with `js/common/theme.js`, and its `data-key` in `includes/header_common` with
  `Const.localStore.theme`.
- Declare `color-scheme: dark` on an element over a pane that is dark in every theme.
- In a script, read a token's color as a computed `color`: the custom property comes back as the unresolved pair.
- Show motion only where `prefers-reduced-motion` allows it. Color and shadow changes are exempt.

## Color tokens

- `--theme-primary` marks selection and focus. As text, use `--theme-primary-text`.
- `--theme-accent` marks where you are and what to do next, and Triage. `--warning-color` marks the Trash.
- `--theme-neutral-1` is light in every theme: for a sheen or a mark over a picture, never a surface.
- `--theme-magenta` is a spare hue, for where the others are taken.
- Set no accent or semantic color as text on `--theme-secondary`.
- Text on a semantic fill, and small type on any tint, is `--theme-neutral-4`.
- Semantic colors say an outcome, not emphasis. Only a dialog's main action is a solid button.
- A new color pair not named `--theme-*` joins `STANDALONE_COLOR` in `js/common/token-kinds.js` and the `status` section
  of `js/design-tweaks.js`.

## Spacing and sizes

`stylelint-disable` a length only for a distance beyond the scale.

## Type

- The app ships Inter (`--font`) and JetBrains Mono (`--font-nav`) in `static/webfonts/`. Text in a script that they lack
  falls back to the system fonts.
- `--font-weight-semibold` is 400 on purpose.
- `--font-nav` is for the nav, and for identifiers and measures: a username, a number field, a path that stands alone.
- A new font size also joins `typeScale` in `js/design-tweaks.js`.

## Keyboard focus

Give a control that an htmx swap replaces a stable ID: `js/common/focus.js` finds it by that ID to give the focus back.

## Style guide

**What earns a place on the page** (`views/style_guide.scala.html`):

- One specimen for each class or variant that at least two templates or modules share. Change or replace a specimen
  before adding one. A single feature's markup has none.
- At most one short paragraph a section, on when to use what.
- Only the user adds a section or raises the limit of 450 lines. At the limit, remove something first.

A comment that ends on the line above a token is shown as that token's note, so write it for that token alone.

## Design tweaks

A dev-only panel that changes tokens in the running app. To turn it on, uncomment its two script tags in
`includes/header_common`, then press `Ctrl+Alt+T`. Keep `scopedTokens` in `js/design-tweaks.js` in step with the tokens
that the server sets inline.

## Guide figures

- After restyling anything a guide figure shows, tell the user which figures are stale. Nothing else detects it.
- Before you rename a selector, search `scripts/guide-figures/`. Renaming `.account-keys` fails silently: the figures
  then show keys that their reader may have changed.
